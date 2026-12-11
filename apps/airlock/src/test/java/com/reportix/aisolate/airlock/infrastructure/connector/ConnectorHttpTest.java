package com.reportix.aisolate.airlock.infrastructure.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The connector pod's one client, for the identity provider and the tool server (Decision 8), and
 * the one way it waits for an answer.
 */
class ConnectorHttpTest {

  /** How long the server below takes to answer: far past what a test waits. */
  private static final Duration SLOW = Duration.ofSeconds(5);

  private static final Duration WAIT = Duration.ofMillis(200);

  /** What a loaded CI runner may take past a wait before the test calls it late. */
  private static final Duration MARGIN = Duration.ofSeconds(1);

  private final AtomicInteger received = new AtomicInteger();

  private HttpServer server;

  private ExecutorService executor;

  @BeforeEach
  void start() throws IOException {
    executor = Executors.newVirtualThreadPerTaskExecutor();
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            received.incrementAndGet();
            Thread.sleep(SLOW);
            exchange.sendResponseHeaders(204, -1);
          } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
          }
        });
    server.setExecutor(executor);
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
    executor.shutdownNow();
  }

  @Test
  void
      givenTheConnectorsClient_whenBuilt_thenHttp11TheJvmsProxySelectorNoRedirectAndOneSecondToConnect() {
    // Arrange: the controller points the JVM's selector at the egress proxy, with the hosts that
    // bypass it, as for a gateway; a redirect would take the person's token or the secret elsewhere

    // Act
    HttpClient client = ConnectorHttp.client();

    // Assert
    assertThat(client.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
    assertThat(client.proxy()).isEqualTo(Optional.ofNullable(ProxySelector.getDefault()));
    assertThat(client.followRedirects()).isEqualTo(HttpClient.Redirect.NEVER);
    assertThat(client.connectTimeout()).contains(Duration.ofSeconds(1));
  }

  @Test
  void givenNoTimeLeft_whenAnAnswerIsAwaited_thenNoneAndNothingSent() {
    // Act: a request that could not be waited for is never sent
    HttpResponse<String> response =
        ConnectorHttp.answered(
            ConnectorHttp.client(),
            request(),
            HttpResponse.BodyHandlers.ofString(),
            Duration.ZERO,
            body -> {});

    // Assert
    assertThat(response).isNull();
    assertThat(received.get()).isZero();
  }

  @Test
  void givenAnAnswerLaterThanTheTimeGiven_whenAwaited_thenNoneAtTheDeadline() {
    // Arrange
    long started = System.nanoTime();

    // Act
    HttpResponse<String> response =
        ConnectorHttp.answered(
            ConnectorHttp.client(), request(), HttpResponse.BodyHandlers.ofString(), WAIT, b -> {});

    // Assert: the wait ended at its deadline, not at the answer; the request went
    assertThat(response).isNull();
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(WAIT.plus(MARGIN));
    await().atMost(MARGIN).until(() -> received.get() == 1);
  }

  private HttpRequest request() {
    return HttpRequest.newBuilder(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/slow"))
        .GET()
        .build();
  }
}
