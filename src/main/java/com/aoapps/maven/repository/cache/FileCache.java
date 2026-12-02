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

import com.aoapps.lang.Strings;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Access to the persistent file cache of immutable artifacts.
 *
 * @author  AO Industries, Inc.
 */
class FileCache {

  private static final Logger logger = Logger.getLogger(FileCache.class.getName());

  private static final int MAX_WARNED_EXTENSIONS = 1000;

  static FileCache create(Path root) throws IOException {
    Files.createDirectories(root);
    return new FileCache(root);
  }

  private final Path root;

  private FileCache(Path root) {
    this.root = root.normalize();
  }

  /**
   * Resolves the filesystem path for the given servlet pathInfo.
   */
  Path getFilePath(String pathInfo) {
    if (!pathInfo.startsWith("/")) {
      throw new IllegalArgumentException("Path info must start with slash: " + pathInfo);
    }
    Path path = root;
    for (String segment : Strings.split(pathInfo.substring(1), '/')) {
      if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
        throw new IllegalArgumentException("Invalid path segment: " + segment);
      }
      path = path.resolve(segment);
    }
    path = path.normalize();
    if (!path.startsWith(root)) {
      throw new IllegalArgumentException("Path escapes cache directory: " + pathInfo);
    }
    return path;
  }

  static boolean isRegularFile(Path filePath) {
    return Files.isRegularFile(filePath, LinkOption.NOFOLLOW_LINKS);
  }

  /**
   * Gets the last modified or {@code -1} if unknown.
   */
  static long getLastModified(Path filePath) throws IOException {
    long lastModified = Files.getLastModifiedTime(filePath, LinkOption.NOFOLLOW_LINKS).toMillis();
    if (lastModified == 0) {
      lastModified = -1; // some file APIs return 0 for unknown, servlets return -1 for unknown
    }
    return lastModified;
  }

  private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
      Map.entry("pom", "application/xml"),
      Map.entry("xml", "application/xml"),
      Map.entry("jar", "application/java-archive"),
      Map.entry("war", "application/java-archive"),
      Map.entry("ear", "application/java-archive"),
      Map.entry("aar", "application/java-archive"),
      Map.entry("zip", "application/zip"),
      Map.entry("tar", "application/x-tar"),
      Map.entry("properties", "text/plain; charset=UTF-8"),
      Map.entry("gz", "application/gzip"),
      Map.entry("bz2", "application/x-bzip2"),
      Map.entry("xz", "application/x-xz"),
      Map.entry("zst", "application/zstd"),
      Map.entry("sha1", "text/plain; charset=UTF-8"),
      Map.entry("sha256", "text/plain; charset=UTF-8"),
      Map.entry("sha512", "text/plain; charset=UTF-8"),
      Map.entry("md5", "text/plain; charset=UTF-8"),
      Map.entry("asc", "application/pgp-signature"),
      Map.entry("module", "application/json"),
      Map.entry("json", "application/json"),
      Map.entry("txt", "text/plain"),
      Map.entry("svg", "image/svg+xml")
  );

  private static final Set<String> warnedExtensions = Collections.newSetFromMap(
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
          return size() > MAX_WARNED_EXTENSIONS;
        }
      }
  );

  static String getContentType(Path filePath) {
    Path lastSegment = filePath.getFileName();
    if (lastSegment == null) {
      return "application/octet-stream";
    }
    String filename = lastSegment.toString();
    int dot = filename.lastIndexOf('.');
    String extension = (dot == -1) ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    String contentType = CONTENT_TYPES.get(extension);
    if (contentType == null) {
      if (!extension.isEmpty()) {
        Level level;
        synchronized (warnedExtensions) {
          level = warnedExtensions.add(extension) ? Level.WARNING : Level.FINE;
        }
        logger.log(level, () -> "Extension not in CONTENT_TYPES: " + extension);
      }
      contentType = "application/octet-stream";
    }
    return contentType;
  }

  static long getContentLength(Path filePath) throws IOException {
    return Files.readAttributes(filePath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).size();
  }

  static long writeTo(Path filePath, OutputStream out) throws IOException {
    try (
        SeekableByteChannel channelIn = Files.newByteChannel(filePath, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        InputStream in = Channels.newInputStream(channelIn)
    ) {
      return in.transferTo(out);
    }
  }

  /**
   * Atomically puts an immutable file into the file cache.
   */
  void put(Path filePath, InputStream in, FileTime lastModified) throws IOException {
    Path parent = filePath.getParent();
    if (parent == null) {
      throw new IOException("File does not have a parent: " + filePath);
    }
    Files.createDirectories(parent);
    Path tempFile = Files.createTempFile(parent, ".tmp-", null);
    boolean moved = false;
    try {
      try (OutputStream fileOut = Files.newOutputStream(tempFile, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
        in.transferTo(fileOut);
      }
      if (lastModified != null) {
        // Set before
        Files.getFileAttributeView(tempFile, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
            .setTimes(lastModified, null, null);
      }
      try {
        Files.move(tempFile, filePath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        // Fallback to non-atomic
        Files.move(tempFile, filePath, StandardCopyOption.REPLACE_EXISTING);
      }
      moved = true;
      if (lastModified != null) {
        // Set after, just in case of a filesystem that updates modified time during the move
        Files.getFileAttributeView(filePath, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
            .setTimes(lastModified, null, null);
      }
    } finally {
      if (!moved) {
        Files.deleteIfExists(tempFile);
      }
    }
  }
}
