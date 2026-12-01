# [<img src="ao-logo.png" alt="AO Logo" width="35" height="40">](https://github.com/ao-apps) [AO OSS](https://github.com/ao-apps/ao-oss) / [Maven Repository Cache](https://github.com/ao-apps/ao-maven-repository-cache)

[![project: alpha](https://oss.aoapps.com/ao-badges/project-alpha.svg)](https://aoindustries.com/life-cycle#project-alpha)
[![management: preview](https://oss.aoapps.com/ao-badges/management-preview.svg)](https://aoindustries.com/life-cycle#management-preview)
[![packaging: developmental](https://oss.aoapps.com/ao-badges/packaging-developmental.svg)](https://aoindustries.com/life-cycle#packaging-developmental)  
[![java: &gt;= 17](https://oss.aoapps.com/ao-badges/java-17.svg)](https://docs.oracle.com/en/java/javase/17/)
[![jakarta ee: &gt;= 10](https://oss.aoapps.com/ao-badges/jakartaee-10.svg)](https://jakarta.ee/release/10/)
[![semantic versioning: 2.0.0](https://oss.aoapps.com/ao-badges/semver-2.0.0.svg)](https://semver.org/spec/v2.0.0.html)
[![license: LGPL v3](https://oss.aoapps.com/ao-badges/license-lgpl-3.0.svg)](https://www.gnu.org/licenses/lgpl-3.0)

[![Build](https://github.com/ao-apps/ao-maven-repository-cache/actions/workflows/build.yml/badge.svg?branch=master)](https://github.com/ao-apps/ao-maven-repository-cache/actions?query=workflow%3ABuild)
[![Maven Central](https://maven-badges.herokuapp.com/maven-central/com.aoapps/ao-maven-repository-cache/badge.svg)](https://maven-badges.herokuapp.com/maven-central/com.aoapps/ao-maven-repository-cache)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?branch=master&project=com.aoapps%3Aao-maven-repository-cache&metric=alert_status)](https://sonarcloud.io/dashboard?branch=master&id=com.aoapps%3Aao-maven-repository-cache)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?branch=master&project=com.aoapps%3Aao-maven-repository-cache&metric=ncloc)](https://sonarcloud.io/component_measures?branch=master&id=com.aoapps%3Aao-maven-repository-cache&metric=ncloc)  
[![Reliability Rating](https://sonarcloud.io/api/project_badges/measure?branch=master&project=com.aoapps%3Aao-maven-repository-cache&metric=reliability_rating)](https://sonarcloud.io/component_measures?branch=master&id=com.aoapps%3Aao-maven-repository-cache&metric=Reliability)
[![Security Rating](https://sonarcloud.io/api/project_badges/measure?branch=master&project=com.aoapps%3Aao-maven-repository-cache&metric=security_rating)](https://sonarcloud.io/component_measures?branch=master&id=com.aoapps%3Aao-maven-repository-cache&metric=Security)
[![Maintainability Rating](https://sonarcloud.io/api/project_badges/measure?branch=master&project=com.aoapps%3Aao-maven-repository-cache&metric=sqale_rating)](https://sonarcloud.io/component_measures?branch=master&id=com.aoapps%3Aao-maven-repository-cache&metric=Maintainability)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?branch=master&project=com.aoapps%3Aao-maven-repository-cache&metric=coverage)](https://sonarcloud.io/component_measures?branch=master&id=com.aoapps%3Aao-maven-repository-cache&metric=Coverage)

Lightweight, self-hosted Maven Central cache with upstream request throttling, deployable as a web application (WAR).

## Project Links
* [Project Home](https://oss.aoapps.com/maven-repository-cache/)
* [Changelog](https://oss.aoapps.com/maven-repository-cache/changelog)
* [API Docs](https://oss.aoapps.com/maven-repository-cache/apidocs/)
* [Central Repository](https://central.sonatype.com/artifact/com.aoapps/ao-maven-repository-cache)
* [GitHub](https://github.com/ao-apps/ao-maven-repository-cache)

## Features
* Self-contained WAR deployment.
* Minimal 3rd-party dependencies.
* Very low maintenance.
* Serializes and rate-limits access to Maven Central to avoid HTTP 429 (Too Many Requests) responses.
* Trivially horizontally scalable even on ephemeral storage.
* The biggest feature: lack of features.

## Non-Goals
* Publishing/deployment.
* Web interface.
* Authentication.
* Artifact modification.
* Cache eviction / clean-up of old artifacts.
* Snapshot artifact resolution.
* Checksum or signature validation: this is done within the [Maven](https://maven.apache.org/) builds.
* Search, indexing, or directory listings.
* Alternate or multiple repositories.
* General-purpose reverse proxy.
* BLOB stores, databases, or persistence mechanisms more sophisticated than immutable files.
* Statistics, metrics, health checks.

## Motivation
Our [Jenkins](https://www.jenkins.io/) builds use per-workspace and per-JDK <code>.m2/repository-jdk-<var>version</var></code>
repositories.  This results in frequent requests to [Maven Central](https://central.sonatype.com/).  Without a shared artifact
cache, our build agents quickly achieve "429 Too Many Requests".

## Evaluated Alternatives
* [Sonatype Nexus Repository](https://www.sonatype.com/products/sonatype-nexus-repository):  
  Provides considerably more functionality than our builds require; we were only using it as a caching proxy.
  We want a much simpler, lower-maintenance solution.
* Conventional proxies such as [Squid](https://www.squid-cache.org/) and [nginx](https://nginx.org/):  
  We believe implementing this as a servlet will be simpler and more precise than configuring a full-featured proxy system.
* [Tiny Maven Proxy](https://github.com/timboudreau/tiny-maven-proxy):  
  This is very close to our vision.  We want an even simpler implementation with fewer 3rd-party dependencies that can be
  deployed as a standard WAR file.
* [git-pkgs proxy](https://github.com/git-pkgs/proxy):  
  This project is alive and flourishing and was a strong consideration.  We are looking for a hyper-targeted
  solution: Maven Central caching only.
* [Reposilite](https://github.com/dzikoysk/reposilite):  
  This is closer in functionality to [Sonatype Nexus Repository](https://www.sonatype.com/products/sonatype-nexus-repository).
  We are looking for a near-zero-maintenance solution.

## Contact Us
For questions or support, please [contact us](https://aoindustries.com/contact):

Email: [support@aoindustries.com](mailto:support@aoindustries.com)  
Phone: [1-800-519-9541](tel:1-800-519-9541)  
Phone: [+1-251-607-9556](tel:+1-251-607-9556)  
Web: https://aoindustries.com/contact
