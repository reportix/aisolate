package com.reportix.aisolate.airlock.infrastructure.connector;

import com.reportix.aisolate.airlock.infrastructure.http.CappedBody;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The connector pod's one HTTP client, for the identity provider and the tool server (Decision 8),
 * and the one way it waits for an answer: sent at once, waited for until the deadline and no
 * longer, as {@code HttpLenders} waits.
 */
public final class ConnectorHttp {

  /**
   * The longest a connection may take to open, the exchange's whole second: a request given less
   * still ends at its own deadline.
   */
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(1);

  /**
   * The most an answer of the identity provider may hold, a token's or a discovery document's:
   * either is a few KiB, and a body past it is no answer the connector reads.
   */
  static final int MAX_IDENTITY_PROVIDER_ANSWER = 64 * 1024;

  /**
   * HTTP/1.1, so no upgrade is asked; the JVM's proxy selector when one is set, which the
   * controller points at the egress proxy with the hosts that bypass it, as for a gateway; no
   * redirect followed, since a {@code Location} would take the person's token or the secret
   * elsewhere; a connect timeout of one second.
   */
  public static HttpClient client() {
    HttpClient.Builder client =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(CONNECT_TIMEOUT);
    ProxySelector proxy = ProxySelector.getDefault();
    if (proxy != null) {
      client.proxy(proxy);
    }
    return client.build();
  }

  /**
   * The identity provider's answer to that request, its body read as UTF-8 to {@link
   * #MAX_IDENTITY_PROVIDER_ANSWER} and no further: a null body past it, the connection closed so an
   * answer without end costs no more. Null when there is none within that time: none in time (the
   * request is cancelled, so it ends now and not when its own timeout does), no connection, or any
   * failure of the client's. What failed is not kept: the JDK's client quotes what it was given.
   */
  static HttpResponse<String> answered(HttpClient http, HttpRequest request, Duration within) {
    if (!within.isPositive()) {
      return null;
    }
    CompletableFuture<HttpResponse<String>> response;
    try {
      response =
          http.sendAsync(
              request,
              info ->
                  BodySubscribers.mapping(
                      new CappedBody(MAX_IDENTITY_PROVIDER_ANSWER),
                      bytes -> bytes == null ? null : new String(bytes, StandardCharsets.UTF_8)));
    } catch (IllegalArgumentException | IllegalStateException unsent) {
      // A request the client will not send, or a client already shut down with the pod
      return null;
    }
    try {
      return response.get(within.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException late) {
      response.cancel(true);
      return null;
    } catch (ExecutionException failed) {
      return null;
    } catch (InterruptedException interrupted) {
      response.cancel(true);
      Thread.currentThread().interrupt();
      return null;
    }
  }

  private ConnectorHttp() {}
}
