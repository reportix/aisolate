package com.reportix.aisolate.airlock.infrastructure.gateway;

import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine.Outcome;
import com.reportix.aisolate.airlock.domain.gateway.AnswerRelay;
import com.reportix.aisolate.airlock.domain.gateway.Ending;
import com.reportix.aisolate.airlock.domain.gateway.GatewayCall;
import com.reportix.aisolate.airlock.domain.gateway.ModelRoute;
import com.reportix.aisolate.airlock.infrastructure.config.LlmCatalog;
import com.reportix.aisolate.config.AirlockVersionDocument;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The route to a model on a server that speaks OpenAI's chat completions, OpenAI's own or Ollama's:
 * the caller's request sent on as it was checked, its {@code model} the catalogue's name, and the
 * answer relayed as its server wrote it. Its headers are {@code Content-Type}, {@code Accept} and,
 * for an {@code openai} model with a key, the catalogue's key as the bearer; nothing else, and
 * nothing of the caller's. No retry.
 *
 * <p>A failure is the caller's in OpenAI's error format: a rejection the server wrote in that
 * format, its status and its body, since it can quote only what the caller sent; the catalogue's
 * credentials refused (401) or without access (403), 502 {@code credentials_refused}, the server's
 * words withheld since they may quote the key masked or name the account; any other failure 502
 * {@code upstream_error}; no answer within the model read timeout, or the exchange's maximum
 * duration, 504 {@code timeout}. The log names the model and the status, never what the server
 * said.
 */
@Slf4j
public final class OpenAiForward implements ModelRoute {

  /**
   * How far past {@code maxAnswerBytes} a plain answer is read: the completion around the message,
   * its id, choice and usage. Past it the answer is not read further.
   */
  private static final int AROUND_THE_MESSAGE = 65536;

  /**
   * The answer as its server wrote it: numbers as written and each key once, so that what the line
   * records is what the caller's client reads.
   */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private final LlmCatalog.Entry entry;
  private final URI chatCompletions;
  private final HttpClient http;
  private final ModelObservation spans;
  private final long readLimit;

  /**
   * @param chatCompletionsUrl {@code <url>/chat/completions} for {@code openai}, {@code
   *     <url>/v1/chat/completions} for {@code ollama}
   * @param http the routes' JDK client: a 5-second connect timeout and the JVM's proxy selector
   * @param maxAnswerBytes {@code platform.gateway.maxAnswerBytes}, which bounds how much of a plain
   *     answer is read
   */
  public OpenAiForward(
      LlmCatalog.Entry entry,
      String chatCompletionsUrl,
      HttpClient http,
      ModelObservation spans,
      long maxAnswerBytes) {
    this.entry = entry;
    this.chatCompletions = URI.create(chatCompletionsUrl);
    this.http = http;
    this.spans = spans;
    this.readLimit = maxAnswerBytes + AROUND_THE_MESSAGE;
  }

  @Override
  public Ending call(GatewayCall call, AnswerRelay relay) {
    if (call.request().stream()) {
      relay.reject(
          501,
          AnswerRelay.error(
              "this gateway does not relay a streamed answer yet",
              "server_error",
              null,
              "not_implemented"));
      return new Ending(Outcome.UPSTREAM_ERROR, 501);
    }
    return spans.call(entry, call, () -> plain(call, relay), relay.delivered());
  }

  private Ending plain(GatewayCall call, AnswerRelay relay) {
    Duration left = Duration.between(Instant.now(), call.deadline());
    Duration timeout = left.compareTo(call.readTimeout()) < 0 ? left : call.readTimeout();
    if (!timeout.isPositive()) {
      return timedOut(relay);
    }
    HttpRequest.Builder request =
        HttpRequest.newBuilder(chatCompletions)
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body(call)));
    if (AirlockVersionDocument.OPENAI.equals(entry.provider()) && entry.apiKey() != null) {
      request.header("Authorization", "Bearer " + entry.apiKey());
    }
    // A plain answer comes whole once the model is done, so one bound covers its waiting and its
    // reading: the request's timeout alone stops at the headers
    CompletableFuture<HttpResponse<byte[]>> pending =
        http.sendAsync(request.build(), info -> new Capped(readLimit));
    HttpResponse<byte[]> response;
    try {
      response = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException slow) {
      pending.cancel(true);
      return timedOut(relay);
    } catch (ExecutionException failed) {
      Throwable cause = failed.getCause();
      if (cause instanceof HttpTimeoutException
          && !(cause instanceof HttpConnectTimeoutException)) {
        return timedOut(relay);
      }
      log.warn(
          "gateway model {}: its server cannot be reached ({})",
          entry.id(),
          cause.getClass().getSimpleName());
      return failed(relay, "the model's server cannot be reached", "upstream_error");
    } catch (InterruptedException stopped) {
      pending.cancel(true);
      Thread.currentThread().interrupt();
      return failed(relay, "the call to the model's server was stopped", "upstream_error");
    }
    return answered(response, relay);
  }

  /**
   * The request as checked, re-serialised with the catalogue's model name: a copy, the request's
   * own body, which its line sealed, is left as it was. Written as text, then encoded, so that a
   * character outside the basic plane goes as its four bytes.
   */
  private static byte[] body(GatewayCall call) {
    return JSON.writeValueAsString(call.request().upstreamBody(call.modelName()))
        .getBytes(StandardCharsets.UTF_8);
  }

  private Ending answered(HttpResponse<byte[]> response, AnswerRelay relay) {
    int status = response.statusCode();
    byte[] body = response.body();
    if (status == 200) {
      if (body == null) {
        log.warn("gateway model {}: its answer is past what is read of one", entry.id());
        relay.reject(
            502,
            AnswerRelay.error(
                "the answer is larger than this gateway relays",
                "server_error",
                null,
                "answer_too_large"));
        return new Ending(Outcome.CUT, 502);
      }
      ObjectNode completion = jsonObject(body);
      if (completion == null) {
        log.warn("gateway model {}: its server answered no JSON object (HTTP 200)", entry.id());
        return failed(relay, "the model's server answered no chat completion", "upstream_error");
      }
      relay.answer(completion, body);
      return new Ending(Outcome.ANSWERED, 200);
    }
    log.warn("gateway model {}: its server answered HTTP {}", entry.id(), status);
    // A 403 is the catalogue's credentials lacking access, not the caller's permission: relayed, it
    // would read as the gateway's own refusal, and its body may name the provider's account
    if (status == 401 || status == 403) {
      return failed(
          relay,
          "the model's server refused the credentials AIsolate holds for it",
          "credentials_refused");
    }
    ObjectNode error = status >= 400 && status < 500 ? openAiError(body) : null;
    if (error != null) {
      relay.reject(status, error);
      return new Ending(Outcome.UPSTREAM_ERROR, status);
    }
    return failed(relay, "the model's server answered HTTP " + status, "upstream_error");
  }

  private Ending timedOut(AnswerRelay relay) {
    log.warn("gateway model {}: no answer in time", entry.id());
    relay.reject(
        504,
        AnswerRelay.error(
            "the model's server did not answer in time", "server_error", null, "timeout"));
    return new Ending(Outcome.TIMEOUT, 504);
  }

  private static Ending failed(AnswerRelay relay, String message, String code) {
    relay.reject(502, AnswerRelay.error(message, "server_error", null, code));
    return new Ending(Outcome.UPSTREAM_ERROR, 502);
  }

  /** OpenAI's error object, {@code {"error": {"message", …}}}, the whole body; null otherwise. */
  private static ObjectNode openAiError(byte[] body) {
    ObjectNode object = body == null ? null : jsonObject(body);
    JsonNode error = object == null ? null : object.get("error");
    return error != null && error.isObject() && error.path("message").isString() ? object : null;
  }

  /** The body as one JSON object; null when it is none. */
  private static ObjectNode jsonObject(byte[] body) {
    try {
      return JSON.readTree(body) instanceof ObjectNode object ? object : null;
    } catch (JacksonException notJson) {
      return null;
    }
  }

  /**
   * A body of at most {@code limit} bytes; past it, null, and the rest is not read: the connection
   * is closed, so a server that answers without end costs the pod no more than the limit.
   */
  private static final class Capped implements HttpResponse.BodySubscriber<byte[]> {

    private final long limit;
    private final CompletableFuture<byte[]> body = new CompletableFuture<>();
    private final ByteArrayOutputStream read = new ByteArrayOutputStream();
    private Flow.Subscription subscription;

    Capped(long limit) {
      this.limit = limit;
    }

    @Override
    public CompletionStage<byte[]> getBody() {
      return body;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
      this.subscription = subscription;
      subscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
      if (body.isDone()) return;
      for (ByteBuffer buffer : buffers) {
        if (read.size() + (long) buffer.remaining() > limit) {
          subscription.cancel();
          body.complete(null);
          return;
        }
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        read.writeBytes(bytes);
      }
    }

    @Override
    public void onError(Throwable failed) {
      body.completeExceptionally(failed);
    }

    @Override
    public void onComplete() {
      body.complete(read.toByteArray());
    }
  }
}
