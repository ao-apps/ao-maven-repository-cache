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

import com.aoapps.lang.io.AoByteArrayOutputStream;
import com.aoapps.lang.io.IoUtils;
import com.aoapps.lang.io.function.IOFunctionE;
import com.aoapps.lang.util.BufferManager;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The result of a resolver lookup.
 *
 * @author  AO Industries, Inc.
 */
record ResolverResult(
    int statusCode,
    Long lastModified,
    String contentType,
    Long contentLength,
    boolean immutable,
    IOFunctionE<ServletOutputStream, Long, ServletException> outputWriter
) {

  static ResolverResult ofRegularFile(Path filePath) throws IOException {
    return new ResolverResult(
        HttpServletResponse.SC_OK,
        FileCache.getLastModified(filePath),
        FileCache.getContentType(filePath),
        FileCache.getContentLength(filePath),
        true,
        out -> FileCache.writeTo(filePath, out)
    );
  }

  static ResolverResult ofByteArray(Path filePath, Optional<FileTime> lastModified, InputStream in) throws IOException {
    // Begin as uncompressed
    AoByteArrayOutputStream uncompressedOut = new AoByteArrayOutputStream(HeapCache.UNCOMPRESSED_MAX_SIZE);
    // Switch to compressed when large enough
    ByteArrayOutputStream gzipOutBytes = null;
    long length = 0;
    GZIPOutputStream gzipOut = null;
    try {
      byte[] buff = BufferManager.Bytes.get();
      try {
        int readBytes;
        while ((readBytes = in.read(buff)) != -1) {
          length += readBytes;
          if (uncompressedOut != null) {
            if (length > HeapCache.UNCOMPRESSED_MAX_SIZE) {
              // Switch to compressedOut
              gzipOutBytes = new ByteArrayOutputStream();
              gzipOut = new GZIPOutputStream(gzipOutBytes);
              gzipOut.write(uncompressedOut.getInternalByteArray(), 0, uncompressedOut.size());
              uncompressedOut = null;
            } else {
              uncompressedOut.write(buff, 0, readBytes);
            }
          }
          if (gzipOut != null) {
            gzipOut.write(buff, 0, readBytes);
          }
        }
      } finally {
        BufferManager.Bytes.release(buff, 0); // public artifacts, no zero-fill
      }
    } finally {
      if (gzipOut != null) {
        gzipOut.close();
      }
    }
    boolean compressed;
    byte[] bytes;
    if (uncompressedOut != null) {
      compressed = false;
      bytes = uncompressedOut.toByteArray();
    } else {
      assert gzipOutBytes != null : "Has switched to GZIP compression";
      compressed = true;
      bytes = gzipOutBytes.toByteArray();
    }
    Long lastModifiedMillis;
    if (lastModified.isPresent()) {
      lastModifiedMillis = lastModified.get().toMillis();
      if (lastModifiedMillis == 0) {
        lastModifiedMillis = -1L;
      }
    } else {
      lastModifiedMillis = null;
    }
    return new ResolverResult(
        HttpServletResponse.SC_OK,
        lastModifiedMillis,
        FileCache.getContentType(filePath),
        length,
        false,
        out -> {
          if (compressed) {
            try (GZIPInputStream gzipIn = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
              return IoUtils.copy(gzipIn, out);
            }
          } else {
            out.write(bytes);
            return (long) bytes.length;
          }
        }
    );
  }

  static ResolverResult ofStatusCode(int statusCode) {
    return new ResolverResult(
        statusCode,
        null,
        null,
        null,
        false,
        null
    );
  }
}
