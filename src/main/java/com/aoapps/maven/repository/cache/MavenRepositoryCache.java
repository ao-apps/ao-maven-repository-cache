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

import static com.aoapps.maven.repository.cache.Resolver.META_PATH_PREFIX;

import com.aoapps.lang.Strings;
import com.aoapps.lang.io.function.IOFunctionE;
import com.aoapps.servlet.attribute.ScopeEE;
import com.aoapps.servlet.http.HttpServletUtil;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.file.Path;
import java.util.logging.Logger;

/**
 * Lightweight, self-hosted Maven Central cache with upstream request throttling, deployable as a web application (WAR).
 *
 * @author  AO Industries, Inc.
 */
@WebServlet("/")
public class MavenRepositoryCache extends HttpServlet {

  private static final Logger logger = Logger.getLogger(MavenRepositoryCache.class.getName());

  private static final ScopeEE.Request.Attribute<ResolverResult> RESOLVER_RESULT_REQUEST_ATTRIBUTE =
      ScopeEE.REQUEST.attribute(MavenRepositoryCache.class.getName() + ".resolverResult");

  private static long getInitParamLong(ServletContext context, String name, long defaultValue) {
    String value = context.getInitParameter(name);
    if (Strings.nullIfEmpty(value) == null) {
      return defaultValue;
    }
    return Long.parseLong(value);
  }

  /**
   * The very aggressive, <code>cache-control</code> header value for immutable artifacts.
   */
  // In order documented at https://developer.mozilla.org/en-US/docs/Web/HTTP/Headers/Cache-Control
  private static final String IMMUTABLE_CACHE_CONTROL =
      // Cacheability
      "public"
          // Expiration (1 year = 365.25 days)
          + ",max-age=31557600"
          // + ",s-maxage=31557600" // Use same value for proxies
          // max-stale is client request directive
          // + ",max-stale=31557600"
          // Skip stale on immutable
          // + ",stale-while-revalidate=31557600"
          // + ",stale-if-error=31557600"
          // Revalidation and reloading
          + ",immutable";

  private static final long serialVersionUID = 1L;

  private transient FileCache fileCache;
  private transient HeapCache heapCache;
  private transient Resolver resolver;

  @Override
  public void init(ServletConfig config) throws ServletException {
    super.init(config);
    ServletContext context = config.getServletContext();
    try {
      String path = context.getInitParameter("com.aoapps.maven.repository.fileCache.path");
      if (Strings.nullIfEmpty(path) == null) {
        path = "var/ao-maven-repository-cache";
      }
      Path fileCachePath = Path.of(path);
      if (!fileCachePath.isAbsolute()) {
        fileCachePath = Path.of("").toAbsolutePath().resolve(fileCachePath);
      }
      fileCache = FileCache.create(fileCachePath);
    } catch (IOException e) {
      throw new ServletException(e);
    }
    heapCache = new HeapCache();
    resolver = new Resolver(
        new ResolverSettings(
          getInitParamLong(context, "com.aoapps.maven.repository.heapCache.negativeTtl", 86400000),
          getInitParamLong(context, "com.aoapps.maven.repository.heapCache.metaTtl", 86400000),
          getInitParamLong(context, "com.aoapps.maven.repository.request.timeBetween", 200),
          getInitParamLong(context, "com.aoapps.maven.repository.request.errorTimeBetween", 10000),
          getInitParamLong(context, "com.aoapps.maven.repository.request.rateLimitedTimeBetween", 60000),
          getInitParamLong(context, "com.aoapps.maven.repository.request.timeout", 30000)
        ),
        fileCache,
        heapCache
    );
  }

  @Override
  public void destroy() {
    if (resolver != null) {
      resolver.close();
    }
  }

  @Override
  protected void service(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
    // Request normalization
    if (req.getPathInfo() != null) {
      throw new ServletException("pathInfo is not null: " + req.getPathInfo());
    }
    if (req.getQueryString() != null) {
      logger.fine("Returning 404 for request with query string");
      resp.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }
    String servletPath = req.getServletPath();
    if (!servletPath.startsWith("/")) {
      throw new ServletException("servletPath does not start with slash: " + servletPath);
    }
    // Disallow all "/." except "/.meta/" at start
    // This also catches "/../" and "/.."
    // This also catches "/./" and "/."
    assert META_PATH_PREFIX.endsWith("/") : "Will subtract one from length to keep this slash";
    String checkForNoDotSlash = servletPath.startsWith(META_PATH_PREFIX)
        ? servletPath.substring(META_PATH_PREFIX.length() - 1)
        : servletPath;
    if (checkForNoDotSlash.contains("/.")) {
      logger.fine(() -> "Returning 404 for request with hidden path other than \"" + META_PATH_PREFIX + "\": " + servletPath);
      resp.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }
    if (servletPath.contains("//")) {
      logger.fine(() -> "Returning 404 for request with \"//\": " + servletPath);
      resp.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }
    if (servletPath.indexOf('\\') != -1) {
      logger.fine(() -> "Returning 404 for request with \"\\\": " + servletPath);
      resp.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }
    if (servletPath.indexOf('\u0000') != -1) {
      logger.fine(() -> "Returning 404 for request with \"\\u0000\": " + servletPath);
      resp.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }
    if (servletPath.endsWith("/")) {
      logger.fine(() -> "Returning 404 for request ending with \"/\": " + servletPath);
      resp.sendError(HttpServletResponse.SC_NOT_FOUND);
      return;
    }
    // Only resolve for GET and HEAD methods
    String method = req.getMethod();
    if (HttpServletUtil.METHOD_GET.equals(method) || HttpServletUtil.METHOD_HEAD.equals(method)) {
      // Resolve artifact
      RESOLVER_RESULT_REQUEST_ATTRIBUTE.context(req).set(resolver.resolveArtifact(servletPath));
    }
    super.service(req, resp);
  }

  @Override
  protected long getLastModified(HttpServletRequest req) {
    Long lastModified = RESOLVER_RESULT_REQUEST_ATTRIBUTE.context(req).get().lastModified();
    return (lastModified == null) ? -1 : lastModified;
  }

  private static void setHeaders(ResolverResult result, HttpServletResponse resp) {
    assert result.statusCode() == HttpServletResponse.SC_OK;
    String contentType = result.contentType();
    if (contentType != null) {
      resp.setContentType(contentType);
    }
    Long contentLength = result.contentLength();
    if (contentLength != null) {
      resp.setContentLengthLong(contentLength);
    }
    if (result.immutable()) {
      resp.setHeader("cache-control", IMMUTABLE_CACHE_CONTROL);
    }
  }

  @Override
  protected void doHead(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
    ResolverResult result = RESOLVER_RESULT_REQUEST_ATTRIBUTE.context(req).get();
    int statusCode = result.statusCode();
    if (statusCode != HttpServletResponse.SC_OK) {
      resp.sendError(statusCode);
    } else {
      setHeaders(result, resp);
    }
  }

  @Override
  protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
    ResolverResult result = RESOLVER_RESULT_REQUEST_ATTRIBUTE.context(req).get();
    int statusCode = result.statusCode();
    if (statusCode != HttpServletResponse.SC_OK) {
      resp.sendError(statusCode);
    } else {
      setHeaders(result, resp);
      IOFunctionE<ServletOutputStream, Long, ServletException> outputWriter = result.outputWriter();
      if (outputWriter != null) {
        ServletOutputStream out = resp.getOutputStream();
        long written = outputWriter.apply(out);
        Long contentLength = result.contentLength();
        if (contentLength != null && written != contentLength) {
          throw new ServletException("Mismatched content length: Expected " + contentLength + " but wrote " + written);
        }
        out.flush();
      }
    }
  }
}
