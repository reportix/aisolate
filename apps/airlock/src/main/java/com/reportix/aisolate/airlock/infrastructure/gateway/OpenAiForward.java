package com.reportix.aisolate.airlock.infrastructure.gateway;

import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine.Outcome;
import com.reportix.aisolate.airlock.domain.gateway.AnswerAssembly;
import com.reportix.aisolate.airlock.domain.gateway.AnswerRelay;
import com.reportix.aisolate.airlock.domain.gateway.Ending;
import com.reportix.aisolate.airlock.domain.gateway.GatewayCall;
import com.reportix.aisolate.airlock.domain.gateway.ModelRoute;
import com.reportix.aisolate.airlock.infrastructure.config.LlmCatalog;
import com.reportix.aisolate.config.AirlockVersionDocument;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
 *
 * <p>A streamed answer opens to the caller only once the server answered 200 with its headers: a
 * failure before that is the caller's as above, an error object and no stream. Each event's data is
 * then relayed as the server wrote it, until {@code [DONE]}. A failure after it is the stream's
 * last chunk, an error object: the server silent for the model read timeout, or the exchange's
 * maximum duration reached, {@code timeout}; its stream broken off or ended before {@code [DONE]},
 * or a chunk that is no chat completion chunk, {@code upstream_error}; an error object the server
 * sent, relayed as it wrote it. The caller gone, or the answer cut, the server is not read further:
 * its connection is closed, which stops the model.
 */
@Slf4j
public final class OpenAiForward implements ModelRoute {

  /**
   * How far past {@code maxAnswerBytes} a plain answer is read: the completion around the message,
   * its id, choice and usage. Past it the answer is not read further.
   */
  private static final int AROUND_THE_MESSAGE = 65536;

  private static final String DONE = "[DONE]";

  private static final String BROKEN_OFF = "the model's server broke off its answer";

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
    return spans.call(
        entry,
        call,
        () -> call.request().stream() ? streamed(call, relay) : plain(call, relay),
        relay.delivered());
  }

  private Ending plain(GatewayCall call, AnswerRelay relay) {
    Duration bound = bound(call);
    if (!bound.isPositive()) {
      return timedOut(relay);
    }
    // A plain answer comes whole once the model is done, so one bound covers its waiting and its
    // reading: the request's timeout alone stops at the headers
    Sent<byte[]> sent = send(call, bound, "application/json", info -> new Capped(readLimit), relay);
    return sent.response() == null ? sent.ending() : answered(sent.response(), relay);
  }

  /**
   * The headers within the bound, as for a plain answer; then the watchdog's: each line within the
   * model read timeout, the whole by the deadline.
   */
  private Ending streamed(GatewayCall call, AnswerRelay relay) {
    Duration bound = bound(call);
    if (!bound.isPositive()) {
      return timedOut(relay);
    }
    Sent<InputStream> sent =
        send(call, bound, "text/event-stream", HttpResponse.BodyHandlers.ofInputStream(), relay);
    if (sent.response() == null) {
      return sent.ending();
    }
    InputStream body = sent.response().body();
    Watchdog watchdog = new Watchdog(call.readTimeout(), call.deadline(), () -> close(body));
    try {
      int status = sent.response().statusCode();
      if (status != 200) {
        byte[] error = body.readNBytes((int) Math.min(readLimit + 1, Integer.MAX_VALUE - 8));
        return rejected(status, error.length > readLimit ? null : error, relay);
      }
      if (!relay.open()) {
        // The caller left before its stream opened: the relay says so
        return new Ending(Outcome.ANSWERED, 200);
      }
      return relayed(new Events(body, readLimit), watchdog, relay);
    } catch (TooLarge tooLarge) {
      log.warn("gateway model {}: an event of its stream is past what is read of one", entry.id());
      relay.reject(502, AnswerRelay.answerTooLarge());
      return new Ending(Outcome.CUT, 502);
    } catch (IOException failed) {
      if (watchdog.fired()) {
        return timedOut(relay);
      }
      log.warn(
          "gateway model {}: its stream broke off ({})",
          entry.id(),
          failed.getClass().getSimpleName());
      return failed(relay, BROKEN_OFF);
    } finally {
      // The watchdog first, so that it never stops what is closed anyway; a stream not read to its
      // end closes its connection, so the model's server stops
      watchdog.close();
      close(body);
    }
  }

  /**
   * The stream's events, each relayed as it came, to {@code [DONE]} or the first that ends it.
   *
   * @throws TooLarge an event's data is past what is read of one
   * @throws IOException the stream broke off, or the watchdog stopped it
   */
  private Ending relayed(Events events, Watchdog watchdog, AnswerRelay relay) throws IOException {
    while (true) {
      // The silence is counted from here: the time the caller took to be written to is not the
      // server's
      watchdog.touch();
      String data = events.next(watchdog::touch);
      if (data == null) {
        log.warn("gateway model {}: its stream ended before [DONE]", entry.id());
        return failed(relay, BROKEN_OFF);
      }
      if (data.equals(DONE)) {
        relay.done();
        return new Ending(Outcome.ANSWERED, 200);
      }
      ObjectNode chunk = jsonObject(data);
      if (chunk != null && chunk.hasNonNull("error")) {
        // The server's own error, which can quote only what the caller sent: relayed as written,
        // the answer's end
        log.warn("gateway model {}: its server sent an error in its stream", entry.id());
        relay.chunk(chunk, data);
        return new Ending(Outcome.UPSTREAM_ERROR, 200);
      }
      if (chunk == null || !AnswerAssembly.readable(chunk)) {
        // Neither the caller's client nor the line could read it: what came before stands
        log.warn("gateway model {}: its stream sent no chat completion chunk", entry.id());
        return failed(relay, "the model's server answered a chunk this gateway cannot read");
      }
      if (!relay.chunk(chunk, data)) {
        // Cut, or the caller left: the relay knows which
        return new Ending(Outcome.ANSWERED, 200);
      }
    }
  }

  /** The model read timeout, or the time left to the deadline when that is shorter. */
  private static Duration bound(GatewayCall call) {
    Duration left = Duration.between(Instant.now(), call.deadline());
    return left.compareTo(call.readTimeout()) < 0 ? left : call.readTimeout();
  }

  /**
   * The server's answer, once its headers came; or, without one, how the call ended, the caller
   * answered.
   */
  private record Sent<T>(HttpResponse<T> response, Ending ending) {}

  /**
   * Posts the request, and waits for the answer for {@code bound}: its headers, or its whole body,
   * as {@code handler} reads it.
   */
  private <T> Sent<T> send(
      GatewayCall call,
      Duration bound,
      String accept,
      HttpResponse.BodyHandler<T> handler,
      AnswerRelay relay) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(chatCompletions)
            .timeout(bound)
            .header("Content-Type", "application/json")
            .header("Accept", accept)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body(call)));
    if (AirlockVersionDocument.OPENAI.equals(entry.provider()) && entry.apiKey() != null) {
      request.header("Authorization", "Bearer " + entry.apiKey());
    }
    CompletableFuture<HttpResponse<T>> pending = http.sendAsync(request.build(), handler);
    try {
      return new Sent<>(pending.get(bound.toNanos(), TimeUnit.NANOSECONDS), null);
    } catch (TimeoutException slow) {
      abandon(pending);
      return new Sent<>(null, timedOut(relay));
    } catch (ExecutionException failed) {
      Throwable cause = failed.getCause();
      if (cause instanceof HttpTimeoutException
          && !(cause instanceof HttpConnectTimeoutException)) {
        return new Sent<>(null, timedOut(relay));
      }
      log.warn(
          "gateway model {}: its server cannot be reached ({})",
          entry.id(),
          cause.getClass().getSimpleName());
      relay.reject(502, AnswerRelay.unreachable());
      return new Sent<>(null, new Ending(Outcome.UPSTREAM_ERROR, 502));
    } catch (InterruptedException stopped) {
      abandon(pending);
      Thread.currentThread().interrupt();
      return new Sent<>(null, failed(relay, "the call to the model's server was stopped"));
    }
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
    if (status != 200) {
      return rejected(status, body, relay);
    }
    if (body == null) {
      log.warn("gateway model {}: its answer is past what is read of one", entry.id());
      relay.reject(502, AnswerRelay.answerTooLarge());
      return new Ending(Outcome.CUT, 502);
    }
    ObjectNode completion = jsonObject(body);
    if (completion == null) {
      log.warn("gateway model {}: its server answered no JSON object (HTTP 200)", entry.id());
      return failed(relay, "the model's server answered no chat completion");
    }
    relay.answer(completion, body);
    return new Ending(Outcome.ANSWERED, 200);
  }

  /**
   * A status other than 200, before any answer.
   *
   * @param body what the server wrote with it; null when it is past what is read of one
   */
  private Ending rejected(int status, byte[] body, AnswerRelay relay) {
    log.warn("gateway model {}: its server answered HTTP {}", entry.id(), status);
    // A 403 is the catalogue's credentials lacking access, not the caller's permission: relayed, it
    // would read as the gateway's own refusal, and its body may name the provider's account
    if (status == 401 || status == 403) {
      relay.reject(502, AnswerRelay.credentialsRefused());
      return new Ending(Outcome.UPSTREAM_ERROR, 502);
    }
    ObjectNode error = status >= 400 && status < 500 ? openAiError(body) : null;
    if (error != null) {
      relay.reject(status, error);
      return new Ending(Outcome.UPSTREAM_ERROR, status);
    }
    return failed(relay, "the model's server answered HTTP " + status);
  }

  private Ending timedOut(AnswerRelay relay) {
    log.warn("gateway model {}: no answer in time", entry.id());
    relay.reject(504, AnswerRelay.timedOut());
    return new Ending(Outcome.TIMEOUT, 504);
  }

  private static Ending failed(AnswerRelay relay, String message) {
    relay.reject(502, AnswerRelay.upstreamError(message));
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

  /** An event's data as one JSON object; null when it is none. */
  private static ObjectNode jsonObject(String data) {
    try {
      return JSON.readTree(data) instanceof ObjectNode object ? object : null;
    } catch (JacksonException notJson) {
      return null;
    }
  }

  /**
   * A call no longer waited for. Cancelling does nothing to a response that came as the wait ended,
   * so a stream it opened is closed too, which stops the model's server; a plain answer's body was
   * read whole and holds no connection.
   */
  private static <T> void abandon(CompletableFuture<HttpResponse<T>> pending) {
    pending.cancel(true);
    pending.thenAccept(response -> {
      if (response.body() instanceof InputStream stream) {
        close(stream);
      }
    });
  }

  /** Closes the stream's body, from the watchdog's thread or the reader's. */
  private static void close(InputStream body) {
    try {
      body.close();
    } catch (IOException ignored) {
      // Nothing more is read from it either way
    }
  }

  /** An event's data past what is read of one. */
  private static final class TooLarge extends IOException {
    TooLarge() {
      super("an event past what is read of one");
    }
  }

  /**
   * The data of a stream's events, as server-sent events frame them: an event's {@code data:} lines
   * joined by a line break, the event ended by a blank line. Other fields and comments are no part
   * of OpenAI's chat completions, and are skipped. A line ends with CRLF, LF or CR. One event's
   * lines are read to {@code limit} bytes, and no further, so a server that sends without end costs
   * the pod no more than that.
   */
  private static final class Events {

    private final InputStream in;
    private final long limit;
    private final byte[] buffer = new byte[8192];
    private int position;
    private int end;

    /** The last line ended with CR, so a LF that follows ends nothing. */
    private boolean afterCr;

    Events(InputStream in, long limit) {
      this.in = in;
      this.limit = limit;
    }

    /**
     * The next event's data; null when the stream ends first, an event it was in the middle of
     * dropped, as server-sent events drop it.
     *
     * @param sign runs at each line the server sent, a sign of it
     */
    String next(Runnable sign) throws IOException {
      StringBuilder data = null;
      long read = 0;
      while (true) {
        byte[] line = line(limit - read);
        if (line == null) return null;
        sign.run();
        read += line.length;
        if (line.length == 0) {
          if (data != null) return data.toString();
          // An event of no data, a comment's that keeps the connection alive: no part of the next
          read = 0;
          continue;
        }
        String field = new String(line, StandardCharsets.UTF_8);
        if (!field.startsWith("data:")) continue;
        String value = field.startsWith("data: ") ? field.substring(6) : field.substring(5);
        if (data == null) {
          data = new StringBuilder(value);
        } else {
          data.append('\n').append(value);
        }
      }
    }

    /** The next line, without its end; null when the stream ends first. */
    private byte[] line(long max) throws IOException {
      ByteArrayOutputStream line = new ByteArrayOutputStream();
      while (true) {
        if (position == end) {
          if (!fill()) return null;
          continue;
        }
        if (afterCr) {
          afterCr = false;
          if (buffer[position] == '\n') {
            position++;
            continue;
          }
        }
        int start = position;
        while (position < end && buffer[position] != '\n' && buffer[position] != '\r') {
          position++;
        }
        if (line.size() + (long) (position - start) > max) {
          throw new TooLarge();
        }
        line.write(buffer, start, position - start);
        if (position < end) {
          afterCr = buffer[position++] == '\r';
          return line.toByteArray();
        }
      }
    }

    private boolean fill() throws IOException {
      int read = in.read(buffer);
      position = 0;
      end = Math.max(read, 0);
      return read >= 0;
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
