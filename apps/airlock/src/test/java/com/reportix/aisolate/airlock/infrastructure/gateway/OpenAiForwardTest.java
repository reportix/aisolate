package com.reportix.aisolate.airlock.infrastructure.gateway;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine.Outcome;
import com.reportix.aisolate.airlock.domain.gateway.AnswerAssembly;
import com.reportix.aisolate.airlock.domain.gateway.AnswerRelay;
import com.reportix.aisolate.airlock.domain.gateway.Ending;
import com.reportix.aisolate.airlock.domain.gateway.GatewayCall;
import com.reportix.aisolate.airlock.domain.gateway.GatewayRequest;
import com.reportix.aisolate.airlock.infrastructure.config.LlmCatalog;
import com.reportix.aisolate.config.AirlockVersionDocument;
import io.micrometer.observation.ObservationRegistry;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a live server cannot be made to do on cue: answer its headers in the instant the wait for
 * them ends. The client here does exactly that, so the race is the same on every run.
 */
class OpenAiForwardTest {

  private static final LlmCatalog.Entry QWEN =
      new LlmCatalog.Entry(
          "qwen", AirlockVersionDocument.OLLAMA, "http://127.0.0.1:11434", "qwen3:8b");

  /**
   * The headers come as the wait for them times out: cancelling does nothing to a future already
   * done, so the stream the response opened must be closed by the gateway, else its connection
   * stays open and the model's server writes on to nobody.
   */
  @Test
  void givenTheHeadersComingAsTheWaitForThemEnds_whenStreamed_then504AndTheStreamClosed() {
    // Arrange
    AtomicBoolean closed = new AtomicBoolean();
    InputStream stream =
        new ByteArrayInputStream("data: {}\n\n".getBytes(UTF_8)) {
          @Override
          public void close() {
            closed.set(true);
          }
        };
    OpenAiForward route =
        new OpenAiForward(
            QWEN,
            "http://127.0.0.1:11434/v1/chat/completions",
            new AnsweringAsTheWaitEnds(stream),
            new ModelObservation(ObservationRegistry.NOOP),
            4096);
    Rejected relay = new Rejected();

    // Act
    Ending ending = route.call(streamedCall(), relay);

    // Assert
    assertThat(ending).isEqualTo(new Ending(Outcome.TIMEOUT, 504));
    assertThat(relay.status).isEqualTo(504);
    assertThat(closed).isTrue();
  }

  private static GatewayCall streamedCall() {
    GatewayRequest request =
        GatewayRequest.parse(
            "{\"model\":\"qwen\",\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}],\"stream\":true}"
                .getBytes(UTF_8),
            1_048_576,
            List.of("qwen"),
            id -> AirlockVersionDocument.OLLAMA);
    return new GatewayCall(
        request, QWEN.model(), Instant.now().plusSeconds(30), Duration.ofSeconds(5), null);
  }

  /** What the route answered the caller: a rejection is all that is expected. */
  private static final class Rejected implements AnswerRelay {

    private final AnswerAssembly delivered = new AnswerAssembly();
    private Integer status;

    @Override
    public void answer(ObjectNode completion, byte[] body) {
      throw new AssertionError("no answer was expected");
    }

    @Override
    public boolean open() {
      throw new AssertionError("no stream was expected");
    }

    @Override
    public boolean chunk(ObjectNode chunk, String data) {
      throw new AssertionError("no chunk was expected");
    }

    @Override
    public void done() {
      throw new AssertionError("no end was expected");
    }

    @Override
    public void reject(int status, ObjectNode error) {
      this.status = status;
    }

    @Override
    public AnswerAssembly delivered() {
      return delivered;
    }
  }

  /**
   * A client whose response completes the moment the wait for it times out: its future is done when
   * the timeout is thrown.
   */
  private static final class AnsweringAsTheWaitEnds extends HttpClient {

    private final InputStream body;

    AnsweringAsTheWaitEnds(InputStream body) {
      this.body = body;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
        HttpRequest request, HttpResponse.BodyHandler<T> handler) {
      HttpResponse<T> response = (HttpResponse<T>) new Response(request, body);
      return new CompletableFuture<>() {
        @Override
        public HttpResponse<T> get(long timeout, TimeUnit unit) throws TimeoutException {
          complete(response);
          throw new TimeoutException();
        }
      };
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
        HttpRequest request,
        HttpResponse.BodyHandler<T> handler,
        HttpResponse.PushPromiseHandler<T> push) {
      return sendAsync(request, handler);
    }

    @Override
    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<CookieHandler> cookieHandler() {
      return Optional.empty();
    }

    @Override
    public Optional<Duration> connectTimeout() {
      return Optional.empty();
    }

    @Override
    public Redirect followRedirects() {
      return Redirect.NEVER;
    }

    @Override
    public Optional<ProxySelector> proxy() {
      return Optional.empty();
    }

    @Override
    public SSLContext sslContext() {
      return null;
    }

    @Override
    public SSLParameters sslParameters() {
      return null;
    }

    @Override
    public Optional<Authenticator> authenticator() {
      return Optional.empty();
    }

    @Override
    public Version version() {
      return Version.HTTP_1_1;
    }

    @Override
    public Optional<Executor> executor() {
      return Optional.empty();
    }
  }

  /** A 200 with its stream. */
  private record Response(HttpRequest request, InputStream body)
      implements HttpResponse<InputStream> {

    @Override
    public int statusCode() {
      return 200;
    }

    @Override
    public Optional<HttpResponse<InputStream>> previousResponse() {
      return Optional.empty();
    }

    @Override
    public HttpHeaders headers() {
      return HttpHeaders.of(Map.of(), (name, value) -> true);
    }

    @Override
    public Optional<SSLSession> sslSession() {
      return Optional.empty();
    }

    @Override
    public URI uri() {
      return request.uri();
    }

    @Override
    public HttpClient.Version version() {
      return HttpClient.Version.HTTP_1_1;
    }
  }
}
