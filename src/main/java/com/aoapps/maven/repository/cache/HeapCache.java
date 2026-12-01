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

import com.aoapps.lang.util.BufferManager;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Access to the in-memory cache of everything that is not immutable artifacts.
 *
 * @author  AO Industries, Inc.
 */
class HeapCache {

  /**
   * The maximum size that will be stored uncompressed on heap.
   */
  static final int UNCOMPRESSED_MAX_SIZE = BufferManager.BUFFER_SIZE;

  private static final int CLEANUP_INTERVAL = 1000;

  private record Entry(
      ResolverResult result,
      long keepUntilNanos
  ) {}

  private final ConcurrentMap<Path, Entry> cache = new ConcurrentHashMap<>();

  private final AtomicInteger putsSinceCleanup = new AtomicInteger();

  /**
   * Puts result into the heap cache, returning the result.
   *
   * @param filePath  The file path that would be used if this were an immutable artifact.
   *                  Using this value instead of pathInfo for consistency with request concurrency reduction.
   */
  ResolverResult put(Path filePath, ResolverResult result, long keepUntilNanos) {
    cache.put(filePath, new Entry(result, keepUntilNanos));
    if (putsSinceCleanup.incrementAndGet() >= CLEANUP_INTERVAL) {
      putsSinceCleanup.set(0);
      long now = System.nanoTime();
      cache.entrySet().removeIf(entry -> (now - entry.getValue().keepUntilNanos()) >= 0);
    }
    return result;
  }

  Optional<ResolverResult> get(Path filePath) {
    Entry entry = cache.get(filePath);
    if (entry == null) {
      return Optional.empty();
    }
    if ((System.nanoTime() - entry.keepUntilNanos()) >= 0) {
      cache.remove(filePath, entry);
      return Optional.empty();
    }
    return Optional.of(entry.result());
  }
}
