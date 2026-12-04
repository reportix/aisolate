package com.reportix.aisolate.airlock.infrastructure.gateway;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine.Outcome;
import com.reportix.aisolate.airlock.domain.gateway.AnswerAssembly;
import com.reportix.aisolate.airlock.domain.gateway.AnswerRelay;
import com.reportix.aisolate.airlock.domain.gateway.Ending;
import com.reportix.aisolate.airlock.domain.gateway.GatewayCall;
import com.reportix.aisolate.airlock.domain.gateway.GatewayRequest;
import com.reportix.aisolate.airlock.infrastructure.config.LlmCatalog;
import com.reportix.aisolate.config.AirlockVersionDocument;
import io.micrometer.observation.ObservationRegistry;
import io.netty.handler.timeout.ReadTimeoutException;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.apache.http.conn.ConnectTimeoutException;
import org.apache.http.conn.ConnectionPoolTimeoutException;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamResponseHandler;
import tools.jackson.databind.node.ObjectNode;

/**
 * How a call that got no answer ends, by what the AWS clients throw, plain and streamed: a
 * connection not made, in time or at all, is the endpoint unreachable (502 {@code upstream_error});
 * only an answer not come within the model read timeout, or the call's own bound, is {@code
 * timeout} (504). A live endpoint that drops packets is too unsteady to test against, so the
 * clients here throw as the real ones do.
 */
class BedrockRouteTest {

  private static final LlmCatalog.Entry NOVA =
      new LlmCatalog.Entry(
          "nova",
          AirlockVersionDocument.BEDROCK,
          "https://bedrock-runtime.us-east-1.amazonaws.com",
          "amazon.nova-lite-v1:0",
          null,
          "AKIAGATEWAYEXAMPLE07",
          "wJalrXUtnFEMI/K7MDENG/bPxRfiCYGATEWAYKEY",
          "us-east-1");

  static Stream<Arguments> unanswered() {
    return Stream.of(
        arguments(
            named(
                "Apache's connect timeout, the socket's timeout beneath it",
                wrapped(apacheConnectTimeout())),
            unreachable()),
        arguments(
            named(
                "Netty's connect timeout",
                wrapped(
                    new io.netty.channel.ConnectTimeoutException(
                        "connection timed out after 5000 ms: bedrock-runtime"))),
            unreachable()),
        arguments(
            named("a connection refused", wrapped(new ConnectException("Connection refused"))),
            unreachable()),
        arguments(
            named("Apache's read timeout", wrapped(new SocketTimeoutException("Read timed out"))),
            timedOut()),
        arguments(
            named(
                "Netty's read timeout, as the SDK reports it",
                wrapped(new IOException("Read timed out", ReadTimeoutException.INSTANCE))),
            timedOut()),
        arguments(named("the call's own bound", ApiCallTimeoutException.create(1000)), timedOut()),
        // The pod's own pool full: no connection was had, so the model never heard of the call
        arguments(
            named(
                "Apache's pool timeout",
                wrapped(
                    new ConnectionPoolTimeoutException(
                        "Timeout waiting for connection from pool"))),
            unreachable()),
        arguments(
            named("Netty's pool acquire timeout, as the SDK reports it", nettyAcquireTimeout()),
            unreachable()));
  }

  /**
   * The SDK's Netty client (2.55) when no connection of its pool frees in time: {@code
   * NettyUtils.decorateException} wraps the pool's {@code TimeoutException} in a {@code Throwable}
   * of its own, which the SDK wraps again.
   */
  private static SdkClientException nettyAcquireTimeout() {
    return wrapped(
        new Throwable(
            "Acquire operation took longer than the configured maximum time. This indicates that a"
                + " request cannot get a connection from the pool within the specified maximum"
                + " time.",
            new TimeoutException("Acquire operation took longer than 10000 milliseconds.")));
  }

  static Stream<Arguments> unansweredByPath() {
    return Stream.of(false, true)
        .flatMap(stream ->
            unanswered()
                .map(row -> {
                  Object failure = row.get()[0];
                  String name = ((Named<?>) failure).getName();
                  return arguments(
                      named(name + (stream ? ", streamed" : ", plain"), stream),
                      ((Named<?>) failure).getPayload(),
                      row.get()[1]);
                }));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unansweredByPath")
  void givenAClientThatGotNoAnswer_whenCalled_thenUnreachableOrTimeoutByWhatItThrew(
      boolean stream, RuntimeException failure, Expected expected) {
    // Arrange
    BedrockRoute route =
        new BedrockRoute(
            NOVA,
            failing(BedrockRuntimeClient.class, "converse", failure),
            failing(BedrockRuntimeAsyncClient.class, "converseStream", failure),
            new ModelObservation(ObservationRegistry.NOOP));
    Recorder relay = new Recorder();

    // Act
    Ending ending = route.call(call(stream), relay);

    // Assert: before any answer, so the caller's error is a JSON one with this status
    assertThat(ending).isEqualTo(new Ending(expected.outcome(), expected.status()));
    assertThat(relay.status).isEqualTo(expected.status());
    assertThat(relay.error.at("/error/code").asString()).isEqualTo(expected.code());
    assertThat(relay.opened).isFalse();
  }

  /** How the call ends, and the status and code the caller gets. */
  record Expected(Outcome outcome, int status, String code) {}

  private static Expected unreachable() {
    return new Expected(Outcome.UPSTREAM_ERROR, 502, "upstream_error");
  }

  private static Expected timedOut() {
    return new Expected(Outcome.TIMEOUT, 504, "timeout");
  }

  /**
   * Apache 4.5's connect timeout: {@code DefaultHttpClientConnectionOperator} catches the socket's
   * {@code SocketTimeoutException} and makes it the cause of its own.
   */
  private static ConnectTimeoutException apacheConnectTimeout() {
    ConnectTimeoutException timedOut =
        new ConnectTimeoutException("Connect to bedrock-runtime:443 failed: connect timed out");
    timedOut.initCause(new SocketTimeoutException("connect timed out"));
    return timedOut;
  }

  /** As the SDK reports a failure of its HTTP client. */
  private static SdkClientException wrapped(Throwable cause) {
    return SdkClientException.builder()
        .message("Unable to execute HTTP request: " + cause.getMessage())
        .cause(cause)
        .build();
  }

  private static GatewayCall call(boolean stream) {
    GatewayRequest request =
        GatewayRequest.parse(
            ("{\"model\":\"nova\",\"messages\":[{\"role\":\"user\",\"content\":\"Hello\"}],"
                    + "\"stream\":"
                    + stream
                    + "}")
                .getBytes(UTF_8),
            1_048_576,
            List.of("nova"),
            id -> AirlockVersionDocument.BEDROCK);
    return new GatewayCall(
        request,
        NOVA.model(),
        Instant.now().plusSeconds(30),
        Duration.ofSeconds(5),
        "4bf92f3577b34da6a3ce929d0e0e4736");
  }

  /**
   * A client whose {@code operation} fails with {@code failure}: thrown by the sync client, a
   * failed future of the async one, whose handler hears of it as the SDK's does.
   */
  private static <T> T failing(Class<T> client, String operation, RuntimeException failure) {
    return client.cast(
        Proxy.newProxyInstance(
            client.getClassLoader(),
            new Class<?>[] {client},
            (stub, method, args) -> {
              if (!method.getName().equals(operation)) {
                throw new UnsupportedOperationException(method.getName());
              }
              if (method.getReturnType() == CompletableFuture.class) {
                ((ConverseStreamResponseHandler) args[1]).exceptionOccurred(failure);
                return CompletableFuture.failedFuture(failure);
              }
              throw failure;
            }));
  }

  /** What the route answered the caller. */
  private static final class Recorder implements AnswerRelay {

    private final AnswerAssembly delivered = new AnswerAssembly();
    private Integer status;
    private ObjectNode error;
    private boolean opened;

    @Override
    public void answer(ObjectNode completion, byte[] body) {
      throw new AssertionError("no answer was expected");
    }

    @Override
    public boolean open() {
      opened = true;
      return true;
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
      this.error = error;
    }

    @Override
    public AnswerAssembly delivered() {
      return delivered;
    }
  }
}
