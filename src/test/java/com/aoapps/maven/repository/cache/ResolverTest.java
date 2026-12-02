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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.aoapps.concurrent.Executors;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Tests {@link Resolver}.
 *
 * @author  AO Industries, Inc.
 */
public class ResolverTest {

  private record StubResponse(int statusCode, byte[] body) {
    static StubResponse ok(byte[] body) {
      return new StubResponse(HttpServletResponse.SC_OK, body);
    }

    static StubResponse status(int statusCode) {
      return new StubResponse(statusCode, new byte[0]);
    }
  }

  @Rule
  public final TemporaryFolder tempFolder = new TemporaryFolder();

  private ServerSocket serverSocket;
  private String schema;
  private String host;
  private int port;
  private String basePath;
  private Executors executors;
  private volatile Function<String, StubResponse> handler;

  /**
   * Sets up the test http server.
   */
  @Before
  public void setUp() throws Exception {
    serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    schema = "http";
    host = "127.0.0.1";
    port = serverSocket.getLocalPort();
    basePath = "/maven2";
    executors = new Executors();
    CountDownLatch started = new CountDownLatch(1);
    executors.getUnbounded().submit(() -> {
      started.countDown();
      while (!serverSocket.isClosed()) {
        try (
            Socket socket = serverSocket.accept();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream out = socket.getOutputStream()
        ) {
          String requestLine = in.readLine();
          if (requestLine == null) {
            continue;
          }
          String line;
          while ((line = in.readLine()) != null && !line.isEmpty()) {
            // Drain request headers
          }
          String path = requestLine.split(" ")[1];
          StubResponse response = handler.apply(path);
          String header = "HTTP/1.1 " + response.statusCode() + " Status\r\n"
              + "Content-Length: " + response.body().length + "\r\n"
              + "Connection: close\r\n\r\n";
          out.write(header.getBytes(StandardCharsets.US_ASCII));
          out.write(response.body());
          out.flush();
        } catch (IOException e) {
          if (!serverSocket.isClosed()) {
            throw e;
          }
        }
      }
      return null;
    });
    started.await();
  }

  /**
   * Stops the test HTTP server and executor service.
   */
  @After
  public void tearDown() throws IOException {
    if (serverSocket != null) {
      serverSocket.close();
    }
    if (executors != null) {
      executors.close();
    }
  }

  @Test
  public void testRequestCoalescingAndDiskCaching() throws Exception {
    Path root = tempFolder.getRoot().toPath();
    byte[] jarBytes = "fake-jar-content".getBytes(StandardCharsets.UTF_8);
    AtomicInteger upstreamHits = new AtomicInteger();

    handler = path -> {
      assertEquals("/maven2/com/example/demo/1.0/demo-1.0.jar", path);
      upstreamHits.incrementAndGet();
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return StubResponse.ok(jarBytes);
    };

    try (Resolver resolver = new Resolver(
        schema, host, port, basePath,
        new ResolverSettings(60_000, 60_000, 0, 1_000, 5_000, 5_000),
        FileCache.create(root),
        new HeapCache()
    )) {
      String pathInfo = "/com/example/demo/1.0/demo-1.0.jar";
      List<Callable<ResolverResult>> tasks = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        tasks.add(() -> resolver.resolveArtifact(pathInfo));
      }

      for (ResolverResult result : executors.getUnbounded().callAll(tasks)) {
        assertEquals(HttpServletResponse.SC_OK, result.statusCode());
        assertEquals(Long.valueOf(jarBytes.length), result.contentLength());
      }
    }

    assertEquals(1, upstreamHits.get());
    Path cachedFile = root.resolve("com/example/demo/1.0/demo-1.0.jar");
    assertTrue(Files.isRegularFile(cachedFile));
    assertArrayEquals(jarBytes, Files.readAllBytes(cachedFile));
  }

  @Test
  public void testNegativeCacheAndDiskOverride() throws Exception {
    Path root = tempFolder.getRoot().toPath();
    AtomicInteger upstreamHits = new AtomicInteger();

    handler = path -> {
      upstreamHits.incrementAndGet();
      return StubResponse.status(HttpServletResponse.SC_NOT_FOUND);
    };

    try (Resolver resolver = new Resolver(
        schema, host, port, basePath,
        new ResolverSettings(60_000, 60_000, 0, 1_000, 5_000, 5_000),
        FileCache.create(root),
        new HeapCache()
    )) {
      String pathInfo = "/com/example/missing/1.0/missing-1.0.jar";
      assertEquals(HttpServletResponse.SC_NOT_FOUND, resolver.resolveArtifact(pathInfo).statusCode());
      assertEquals(HttpServletResponse.SC_NOT_FOUND, resolver.resolveArtifact(pathInfo).statusCode());
      assertEquals(1, upstreamHits.get());

      // Manually placing the file on disk immediately overrides the cached 404
      byte[] manualBytes = "manually-seeded-jar".getBytes(StandardCharsets.UTF_8);
      Path target = root.resolve("com/example/missing/1.0/missing-1.0.jar");
      Files.createDirectories(target.getParent());
      Files.write(target, manualBytes);

      ResolverResult overrideResult = resolver.resolveArtifact(pathInfo);
      assertEquals(HttpServletResponse.SC_OK, overrideResult.statusCode());
      assertArrayEquals(manualBytes, Files.readAllBytes(target));
      assertEquals(1, upstreamHits.get());
    }
  }

  @Test
  public void testMetadataTtlAndRateLimitCache() throws Exception {
    Path root = tempFolder.getRoot().toPath();
    AtomicInteger metaHits = new AtomicInteger();
    AtomicInteger rateLimitHits = new AtomicInteger();

    handler = path -> {
      if (path.endsWith("/maven-metadata.xml")) {
        int count = metaHits.incrementAndGet();
        return StubResponse.ok(("<metadata><version>" + count + "</version></metadata>").getBytes(StandardCharsets.UTF_8));
      } else {
        rateLimitHits.incrementAndGet();
        return StubResponse.status(429);
      }
    };

    try (Resolver resolver = new Resolver(
        schema, host, port, basePath,
        new ResolverSettings(60_000, 50, 0, 1_000, 60_000, 5_000),
        FileCache.create(root),
        new HeapCache()
    )) {
      String metaPath = "/com/example/demo/maven-metadata.xml";
      assertEquals(HttpServletResponse.SC_OK, resolver.resolveArtifact(metaPath).statusCode());
      assertEquals(HttpServletResponse.SC_OK, resolver.resolveArtifact(metaPath).statusCode());
      assertEquals(1, metaHits.get());

      // Wait past 50ms metaTtl and verify fresh fetch
      Thread.sleep(75);
      assertEquals(HttpServletResponse.SC_OK, resolver.resolveArtifact(metaPath).statusCode());
      assertEquals(2, metaHits.get());

      // Verify 429 is cached for rateLimitedTimeBetween
      String throttledPath = "/com/example/throttled/1.0/throttled-1.0.pom";
      assertEquals(429, resolver.resolveArtifact(throttledPath).statusCode());
      assertEquals(429, resolver.resolveArtifact(throttledPath).statusCode());
      assertEquals(1, rateLimitHits.get());
    }
  }
}
