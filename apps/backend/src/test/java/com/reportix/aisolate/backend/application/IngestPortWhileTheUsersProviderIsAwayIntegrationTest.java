package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.application.ConversationPod.JSON;
import static com.reportix.aisolate.backend.application.ConversationPod.ingestToken;
import static com.reportix.aisolate.backend.application.ConversationPod.openBody;
import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.infrastructure.security.UserTokens;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.identity.testing.Tokens;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The ingest port while the users' identity provider does not answer: the opens of conversations,
 * which check a person's token against it, are each answered 503 within their own wait, and the
 * audit endpoints beside them on the same port are served at once. A pod refuses an asker whose
 * audit key it cannot have, so an ingest port taken by waiting opens would refuse new askers on
 * every airlock of the install, those that keep no conversations included.
 *
 * <p>One backend for each provider, its issuer discovered (the users' JWK set URI empty, the
 * default); the enclosing class starts none.
 */
class IngestPortWhileTheUsersProviderIsAwayIntegrationTest {

  /** More than the 200 threads a Tomcat connector has by default. */
  private static final int OPENS = 250;

  /** A provider that takes each connection and never answers: only a wait ends a fetch. */
  static final SilentProvider SILENT = SilentProvider.start();

  /** A provider whose port refuses each connection. */
  static final int REFUSING = closedPort();

  @AfterAll
  static void stopTheProvider() {
    SILENT.close();
  }

  @Nested
  @SpringBootTest(
      webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
      classes = BackendApplication.class,
      properties = "aisolate.test.database=ingest_port_provider_silent")
  @ContextConfiguration(
      initializers = {
        BackendTestConfig.class,
        OwnDatabase.class,
        WithAProviderThatNeverAnswers.Issuer.class
      })
  @Import(ThreadOfEachRequest.class)
  class WithAProviderThatNeverAnswers {

    static final class Issuer
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {
      @Override
      public void initialize(ConfigurableApplicationContext context) {
        TestPropertyValues.of(
                "aisolate.users.issuer-uri=http://127.0.0.1:" + SILENT.port() + "/realms/acme",
                "aisolate.users.jwk-set-uri=")
            .applyTo(context);
      }
    }

    @LocalServerPort int port;
    @Autowired Connector auditIngestConnector;

    @Test
    void givenTheIngestPort_whenAsked_thenServedOnAVirtualThreadAsTheApiPortIs() {
      // Arrange: each request named, so that the thread it ran on can be told; the key's body is
      // refused, which the thread does not depend on
      String admin = Tokens.forOperator("andrew", "password");

      // Act
      send(
          HttpRequest.newBuilder(ingestUri(auditIngestConnector, "/v1/audit/keys"))
              .header(ThreadOfEachRequest.HEADER, "ingest")
              .POST(HttpRequest.BodyPublishers.ofString("{}")));
      send(
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/spaces"))
              .header(ThreadOfEachRequest.HEADER, "api")
              .header("Authorization", "Bearer " + admin)
              .GET());

      // Assert: a thread blocked on the provider is then no thread the audit endpoints need
      assertThat(ThreadOfEachRequest.VIRTUAL)
          .containsEntry("api", true)
          .containsEntry("ingest", true);
    }

    @Test
    void givenConcurrentOpens_whenTheProviderNeverAnswers_thenEach503WhileTheKeysAreServed()
        throws Exception {
      assertEachOpenAnswered503WhileTheKeysAreServed(port, auditIngestConnector);
    }
  }

  @Nested
  @SpringBootTest(
      webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
      classes = BackendApplication.class,
      properties = "aisolate.test.database=ingest_port_provider_refusing")
  @ContextConfiguration(
      initializers = {
        BackendTestConfig.class,
        OwnDatabase.class,
        WithAProviderThatRefuses.Issuer.class
      })
  class WithAProviderThatRefuses {

    static final class Issuer
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {
      @Override
      public void initialize(ConfigurableApplicationContext context) {
        TestPropertyValues.of(
                "aisolate.users.issuer-uri=http://127.0.0.1:" + REFUSING + "/realms/acme",
                "aisolate.users.jwk-set-uri=")
            .applyTo(context);
      }
    }

    @LocalServerPort int port;
    @Autowired Connector auditIngestConnector;

    @Test
    void givenConcurrentOpens_whenTheProviderRefuses_thenEach503WhileTheKeysAreServed()
        throws Exception {
      assertEachOpenAnswered503WhileTheKeysAreServed(port, auditIngestConnector);
    }
  }

  /**
   * {@link #OPENS} opens at once, each of which must check a person's token, then a person's audit
   * key asked on the same port while they wait: the key is answered at once, and each open 503
   * within about five seconds of its own start.
   */
  private static void assertEachOpenAnswered503WhileTheKeysAreServed(
      int apiPort, Connector auditIngestConnector) throws Exception {
    // Arrange: an airlock that keeps conversations, so that each open reaches the person's token;
    // and a person whose audit key is made already, so that asking for it again is a lookup
    ConversationPod pod = new ConversationPod(apiPort, auditIngestConnector.getLocalPort());
    String airlock = "away-" + UUID.randomUUID().toString().substring(0, 8);
    String space = pod.space(Tokens.forOperator("andrew", "password"), Map.of(airlock, true));
    String person = Tokens.forUser("eric", "password");
    String subject = "asker-" + UUID.randomUUID();
    HttpRequest keys = keysRequest(auditIngestConnector, space, airlock, subject);
    assertThat(send(keys).statusCode()).as("the person's key, made").isEqualTo(200);
    HttpRequest open =
        HttpRequest.newBuilder(ingestUri(auditIngestConnector, "/v1/conversations/open"))
            .timeout(Duration.ofSeconds(20))
            .header("Authorization", "Bearer " + ingestToken(space, airlock, "v1"))
            .header(UserTokens.HEADER, person)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(openBody(space, airlock, "v1", null)))
            .build();

    try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      // Act: the opens, then, while they wait on the provider, the key
      List<CompletableFuture<Timed>> opens = new ArrayList<>();
      for (int i = 0; i < OPENS; i++) {
        long sent = System.nanoTime();
        opens.add(
            client
                .sendAsync(open, HttpResponse.BodyHandlers.ofString())
                .thenApply(answer -> new Timed(answer, since(sent))));
      }
      // the opens are in, each waiting on the provider
      Thread.sleep(Duration.ofSeconds(1));
      long asked = System.nanoTime();
      HttpResponse<String> key = client.send(keys, HttpResponse.BodyHandlers.ofString());
      Duration keyWaited = since(asked);
      List<Timed> answered = new ArrayList<>();
      for (CompletableFuture<Timed> answer : opens) {
        answered.add(answer.get(60, TimeUnit.SECONDS));
      }

      // Assert: the key well within the opens' own wait of three seconds, which it did not queue
      // behind; each open its 503, none queued behind another
      assertThat(key.statusCode()).as(key.body()).isEqualTo(200);
      assertThat(keyWaited).isLessThan(Duration.ofSeconds(2));
      assertThat(answered)
          .hasSize(OPENS)
          .allSatisfy(timed -> {
            assertThat(timed.answer().statusCode()).as(timed.answer().body()).isEqualTo(503);
            assertThat(JSON.readTree(timed.answer().body()).path("detail").asString())
                .isEqualTo("identity provider unavailable");
            assertThat(timed.waited()).isLessThan(Duration.ofSeconds(5));
          });
    }
  }

  /** An answer, and how long it took from the moment its request was sent. */
  private record Timed(HttpResponse<String> answer, Duration waited) {}

  private static Duration since(long nanos) {
    return Duration.ofNanos(System.nanoTime() - nanos);
  }

  /** {@code POST /v1/audit/keys} for the subject, with the version's ingest token. */
  private static HttpRequest keysRequest(
      Connector auditIngestConnector, String space, String airlock, String subject) {
    return HttpRequest.newBuilder(ingestUri(auditIngestConnector, "/v1/audit/keys"))
        .timeout(Duration.ofSeconds(20))
        .header("Authorization", "Bearer " + ingestToken(space, airlock, "v1"))
        .header("Content-Type", "application/json")
        .POST(
            HttpRequest.BodyPublishers.ofString(
                JSON.createObjectNode()
                    .put("space", space)
                    .put("airlock", airlock)
                    .put("version", "v1")
                    .put("subject", subject)
                    .toString()))
        .build();
  }

  private static URI ingestUri(Connector auditIngestConnector, String path) {
    return URI.create("http://localhost:" + auditIngestConnector.getLocalPort() + path);
  }

  private static HttpResponse<String> send(HttpRequest.Builder request) {
    return send(request.build());
  }

  private static HttpResponse<String> send(HttpRequest request) {
    try (HttpClient client = HttpClient.newHttpClient()) {
      return client.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static int closedPort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Whether each request that names itself in {@link #HEADER} ran on a virtual thread, by its name.
   */
  @TestConfiguration
  static class ThreadOfEachRequest {

    static final String HEADER = "X-Test-Request";
    static final Map<String, Boolean> VIRTUAL = new ConcurrentHashMap<>();

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> threadOfEachRequest() {
      FilterRegistrationBean<OncePerRequestFilter> registration =
          new FilterRegistrationBean<>(
              new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(
                    HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                  String name = request.getHeader(HEADER);
                  if (name != null) {
                    VIRTUAL.put(name, Thread.currentThread().isVirtual());
                  }
                  chain.doFilter(request, response);
                }
              });
      registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
      return registration;
    }
  }

  /** Accepts every connection and keeps it, never reading or writing a byte. */
  static final class SilentProvider implements AutoCloseable {

    private final ServerSocket server;
    private final List<Socket> held = new CopyOnWriteArrayList<>();

    private SilentProvider(ServerSocket server) {
      this.server = server;
      Thread.ofVirtual().name("silent-provider").start(this::acceptForEver);
    }

    static SilentProvider start() {
      try {
        return new SilentProvider(new ServerSocket(0, 500, InetAddress.getByName("127.0.0.1")));
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    int port() {
      return server.getLocalPort();
    }

    private void acceptForEver() {
      while (!server.isClosed()) {
        try {
          held.add(server.accept());
        } catch (IOException closed) {
          return;
        }
      }
    }

    @Override
    public void close() {
      try {
        server.close();
        for (Socket socket : held) {
          socket.close();
        }
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }
}
