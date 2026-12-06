/*
 * ao-maven-repository-cache - Lightweight, self-hosted Maven Central cache with upstream request throttling, deployable as a web application (WAR).
 * Copyright (C) 2026  AO Industries, Inc.
 *     support@aoindustries.com
 *     7262 Bull Pen Cir
 *     Mobile, AL 36695
 *
 * This file is part of ao-maven-repository-cache.
 *
 * ao-maven-repository-cache is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * ao-maven-repository-cache is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with ao-maven-repository-cache.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.aoapps.maven.repository.cache;

import com.aoapps.concurrent.Executors;
import com.aoapps.concurrent.KeyedConcurrencyReducer;
import com.aoapps.lang.concurrent.ExecutionExceptions;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * All access to Maven central goes through a single resolver instance.
 *
 * @author  AO Industries, Inc.
 */
class Resolver implements AutoCloseable {

  private static final Logger logger = Logger.getLogger(Resolver.class.getName());

  private static final int SC_TOO_MANY_REQUESTS = 429;

  private final KeyedConcurrencyReducer<Path, ResolverResult> concurrencyReducer = new KeyedConcurrencyReducer<>();

  private final String scheme;
  private final String host;
  private final int port;
  private final String basePath;
  private final ResolverSettings settings;
  private final FileCache fileCache;
  private final HeapCache heapCache;

  private final Executors executors;
  private final HttpClient httpClient;
  private final String userAgent;

  /**
   * The start of the path for /.meta, which is the only allowed dot-prefixed path segment, all others are 404'ed.
   */
  static final String META_PATH_PREFIX = "/.meta/";

  Resolver(String scheme, String host, int port, String basePath, ResolverSettings settings,
      FileCache fileCache, HeapCache heapCache) {
    this.scheme = scheme;
    this.host = host;
    this.port = port;
    this.basePath = basePath;
    this.settings = settings;
    this.fileCache = fileCache;
    this.heapCache = heapCache;
    executors = new Executors();
    httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(settings.timeout()))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
    String version = Objects.requireNonNull(Maven.properties.getProperty("project.version"));
    // Strip any -POST-SNAPSHOT from version
    String postSnapshot = "-POST-SNAPSHOT";
    if (version.endsWith(postSnapshot)) {
      version = version.substring(0, version.length() - postSnapshot.length());
    }
    String projectUrl = Objects.requireNonNull(Maven.properties.getProperty("project.url"));
    if (projectUrl.indexOf(')') != -1) {
      throw new IllegalStateException("project.url contains ')': " + projectUrl);
    }
    userAgent = Objects.requireNonNull(Maven.properties.getProperty("project.artifactId"))
        + '/' + version
        + " (+" + projectUrl + ')';
  }

  Resolver(ResolverSettings settings, FileCache fileCache, HeapCache heapCache) {
    this("https", "repo.maven.apache.org", -1, "/maven2", settings, fileCache, heapCache);
  }

  @Override
  public void close() {
    try {
      executors.close();
    } finally {
      // Java 21: No instanceof, cast, or catch/wrap/throw
      if (httpClient instanceof AutoCloseable) {
        try {
          ((AutoCloseable) httpClient).close();
        } catch (Exception e) {
          throw new AssertionError("Java 21: HttpClient.close() does not have any checked exceptions", e);
        }
      }
    }
  }

  /**
   * Resolves the artifact.
   */
  ResolverResult resolveArtifact(String pathInfo) throws IOException {
    // File path resolution
    Path filePath = fileCache.getFilePath(pathInfo);
    if (FileCache.isRegularFile(filePath)) {
      // Fast path for already exists
      return ResolverResult.ofRegularFile(filePath);
    }
    // Check heap cache
    Optional<ResolverResult> cachedResult = heapCache.get(filePath);
    if (cachedResult.isPresent()) {
      return cachedResult.get();
    }
    // Reduce concurrency by filePath, when multiple threads request same path, the first thread will do the request and all will get the result (or error)
    try {
      return concurrencyReducer.executeSerialized(filePath,
          () -> resolveArtifactSerialized(pathInfo, filePath));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      InterruptedIOException ioe = new InterruptedIOException("Interrupted while resolving artifact");
      ioe.initCause(e);
      throw ioe;
    } catch (ExecutionException e) {
      ExecutionExceptions.wrapAndThrow(e, IOException.class, IOException::new);
      throw new IOException("Exception while resolving artifact", e);
    }
  }

  /**
   * Only one access to Maven Central will be done at a time.
   */
  private final Object centralAccessLock = new Object();

  private ResolverResult resolveArtifactSerialized(String pathInfo, Path filePath) throws IOException {
    // Reduce down to a single thread accessing central
    synchronized (centralAccessLock) {
      // Check again if artifact exists in file cache
      if (FileCache.isRegularFile(filePath)) {
        return ResolverResult.ofRegularFile(filePath);
      }
      // Check heap cache again
      Optional<ResolverResult> cachedResult = heapCache.get(filePath);
      if (cachedResult.isPresent()) {
        return cachedResult.get();
      }
      // Time-out
      Future<ResolverResult> future = executors.getUnbounded().submit(
          () -> resolveArtifactUnderCentralAccessLock(pathInfo, filePath));
      try {
        // Wait twice the HTTP timeout, this is just a catch in case the HttpClient does not timeout well
        return future.get(Math.multiplyExact(settings.timeout(), 2), TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        InterruptedIOException ioe = new InterruptedIOException("Interrupted while resolving artifact");
        ioe.initCause(e);
        throw ioe;
      } catch (ExecutionException e) {
        ExecutionExceptions.wrapAndThrow(e, IOException.class, IOException::new);
        throw new IOException("Exception while resolving artifact", e);
      } catch (TimeoutException e) {
        future.cancel(true);
        throw new IOException("Timeout while resolving artifact", e);
      }
    }
  }

  private static Optional<FileTime> getLastModified(HttpResponse<?> response) {
    Optional<String> lastModifiedHeader = response.headers().firstValue("Last-Modified");
    if (lastModifiedHeader.isEmpty()) {
      return Optional.empty();
    }
    String lastModifiedHeaderValue = lastModifiedHeader.get();
    try {
      Instant instant = ZonedDateTime.parse(lastModifiedHeaderValue, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
      return Optional.of(FileTime.from(instant));
    } catch (DateTimeParseException e) {
      logger.warning(() -> "Unable to parse Last-Modified: " + lastModifiedHeaderValue);
      return Optional.empty();
    }
  }

  private static boolean isMetadata(String pathInfo) {
    if (
        pathInfo.startsWith(META_PATH_PREFIX)
        || pathInfo.equals("/last_updated.txt")
          || pathInfo.equals("/robots.txt")
    ) {
      return true;
    }
    String filename = pathInfo.substring(pathInfo.lastIndexOf('/') + 1);
    return
        filename.equals("maven-metadata.xml") || filename.startsWith("maven-metadata.xml.")
        || filename.equals("archetype-catalog.xml") || filename.startsWith("archetype-catalog.xml.");
  }

  private final AtomicLong waitUntil = new AtomicLong(Long.MIN_VALUE);

  private ResolverResult resolveArtifactUnderCentralAccessLock(String pathInfo, Path filePath) throws IOException, URISyntaxException {
    // Sleep based on the last time completed
    long waitUntilNanos = waitUntil.get();
    if (waitUntilNanos != Long.MIN_VALUE) {
      long remaining = waitUntilNanos - System.nanoTime();
      if (remaining > 0) {
        try {
          TimeUnit.NANOSECONDS.sleep(remaining);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          InterruptedIOException ioe = new InterruptedIOException("Interrupted while resolving artifact");
          ioe.initCause(e);
          throw ioe;
        }
      }
    }
    long timeBetween = settings.errorTimeBetween();
    try {
      URI artifactUri = new URI(scheme, null, host, port, basePath + pathInfo, null, null);
      HttpRequest request = HttpRequest.newBuilder(artifactUri)
          .header("User-Agent", userAgent)
          .timeout(Duration.ofMillis(settings.timeout()))
          .GET()
          .build();
      HttpResponse<InputStream> response;
      try {
        response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        InterruptedIOException ioe = new InterruptedIOException("Interrupted while accessing Maven Central");
        ioe.initCause(e);
        throw ioe;
      }
      int statusCode = response.statusCode();
      try (InputStream bodyIn = response.body()) {
        if (statusCode == HttpServletResponse.SC_OK) {
          timeBetween = settings.timeBetween();
          Optional<FileTime> lastModified = getLastModified(response);
          if (isMetadata(pathInfo)) {
            // Meta data, keep in memory
            return heapCache.put(
                filePath,
                ResolverResult.ofByteArray(filePath, lastModified, bodyIn),
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(settings.metaTtl())
            );
          } else {
            // Immutable artifact, stream to temp file, atomic move into place
            fileCache.put(filePath, bodyIn, lastModified.orElse(null));
            return ResolverResult.ofRegularFile(filePath);
          }
        } else if (statusCode == SC_TOO_MANY_REQUESTS) {
          timeBetween = settings.rateLimitedTimeBetween();
          // TODO: response.headers().firstValue("Retry-After") and taking Math.max(settings.rateLimitedTimeBetween(), retryAfterMillis)
          //       while clamping to an upper bound in case of misconfigurations
          return heapCache.put(
              filePath,
              ResolverResult.ofStatusCode(statusCode),
              System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(settings.rateLimitedTimeBetween())
          );
        } else if (statusCode == HttpServletResponse.SC_NOT_FOUND) {
          timeBetween = settings.timeBetween();
          return heapCache.put(
              filePath,
              ResolverResult.ofStatusCode(statusCode),
              System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(settings.negativeTtl())
          );
        } else {
          assert timeBetween == settings.errorTimeBetween();
          return heapCache.put(
              filePath,
              ResolverResult.ofStatusCode(statusCode),
              System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(settings.errorTimeBetween())
          );
        }
      }
    } finally {
      long newWaitUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeBetween);
      long current;
      do {
        current = waitUntil.get();
        if (current != Long.MIN_VALUE && (newWaitUntil - current) <= 0) {
          break;
        }
      } while (!waitUntil.compareAndSet(current, newWaitUntil));
    }
  }
}
