// SPDX-License-Identifier: Apache-2.0
// Copyright (C) 2026 Brian Lantz
package net.blantz.launchdmcp;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Something that fetches a service's health address. */
@FunctionalInterface
interface Probe {

  /**
   * Fetches an address once.
   *
   * @return the HTTP status it answered with
   * @throws IOException when nothing answered in time
   */
  int status(String url) throws IOException;

  /** The real one: one GET, redirects not followed, a few seconds at most. */
  static Probe http(final Duration timeout) {
    final HttpClient client =
        HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    return url -> {
      try {
        final HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(timeout).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted", e);
      } catch (IllegalArgumentException e) {
        throw new IOException("not an address: " + url, e);
      }
    };
  }
}
