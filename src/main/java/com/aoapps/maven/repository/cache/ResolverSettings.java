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

/**
 * The settings for this resolver.
 *
 * @author  AO Industries, Inc.
 */
record ResolverSettings(
    long negativeTtl,
    long metaTtl,
    long timeBetween,
    long errorTimeBetween,
    long rateLimitedTimeBetween,
    long timeout
) {
  ResolverSettings {
    if (negativeTtl < 0) {
      throw new IllegalArgumentException("negativeTtl must be nonnegative");
    }
    if (metaTtl < 0) {
      throw new IllegalArgumentException("metaTtl must be nonnegative");
    }
    if (timeBetween < 0) {
      throw new IllegalArgumentException("timeBetween must be nonnegative");
    }
    if (errorTimeBetween < 0) {
      throw new IllegalArgumentException("errorTimeBetween must be nonnegative");
    }
    if (rateLimitedTimeBetween < 0) {
      throw new IllegalArgumentException("rateLimitedTimeBetween must be nonnegative");
    }
    if (timeout <= 0) {
      throw new IllegalArgumentException("timeout must be positive");
    }
  }
}
