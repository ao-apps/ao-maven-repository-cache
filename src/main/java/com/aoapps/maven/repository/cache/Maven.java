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

import com.aoapps.lang.util.PropertiesUtils;
import java.io.IOException;
import java.util.Objects;
import java.util.Properties;

/**
 * Access to <code>Maven.properties</code>.
 *
 * @author  AO Industries, Inc.
 */
final class Maven {

  /** Make no instances. */
  private Maven() {
    throw new AssertionError();
  }

  static final String USER_AGENT;

  static {
    Properties properties;
    try {
      properties = PropertiesUtils.loadFromResource(Maven.class, "Maven.properties");
    } catch (IOException e) {
      throw new ExceptionInInitializerError(e);
    }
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
    USER_AGENT = Objects.requireNonNull(Maven.properties.getProperty("project.artifactId"))
        + '/' + version
        + " (+" + projectUrl + ')';
  }
}
