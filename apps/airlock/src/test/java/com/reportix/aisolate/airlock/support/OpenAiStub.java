package com.reportix.aisolate.airlock.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A server that speaks OpenAI's chat completions, as OpenAI's own and Ollama's do, on 127.0.0.1: it
 * answers each request with the next scripted {@link Answer} and records what it received, bytes
 * and headers as sent. Unscripted, it answers 500 with no body. A delayed answer sleeps on its own
 * thread, so the stub still answers the next request and stops at once.
 */
public final class OpenAiStub implements AutoCloseable {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * One answer of the stub, its body sent as {@code application/json}.
   *
   * @param delay how long the stub waits before it answers
   */
  public record Answer(int status, String body, Duration delay) {

    /** {@code body} with this status, at once. */
    public static Answer of(int status, String body) {
      return new Answer(status, body, Duration.ZERO);
    }

    /**
     * A plain {@code chat.completion} of this message, as the servers write one.
     *
     * @param message the assistant's message, a JSON object
     */
    public static Answer completion(String message, int promptTokens, int completionTokens) {
      return of(
          200,
          """
          {"id":"chatcmpl-7f3a","object":"chat.completion","created":1764840000,
           "model":"served-model","choices":[{"index":0,"message":%s,"finish_reason":"stop"}],
           "usage":{"prompt_tokens":%d,"completion_tokens":%d,"total_tokens":%d}}\
          """
              .formatted(message, promptTokens, completionTokens, promptTokens + completionTokens));
    }

    /** This answer, after {@code delay}. */
    public Answer after(Duration delay) {
      return new Answer(status, body, delay);
    }
  }

  /**
   * One request the stub received.
   *
   * @param path the path as sent, percent-encoding kept
   * @param headers every header by its name in lower case, each value as sent
   * @param body the bytes as sent
   */
  public record Request(
      String method, String path, Map<String, List<String>> headers, byte[] body) {

    /** The first value of the header, or null without it. */
    public String header(String name) {
      List<String> values = headers.get(name.toLowerCase(Locale.ROOT));
      return values == null ? null : values.getFirst();
    }

    public String text() {
      return new String(body, StandardCharsets.UTF_8);
    }

    public JsonNode json() {
      return JSON.readTree(text());
    }
  }

  private final Queue<Answer> answers = new ConcurrentLinkedQueue<>();
  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final HttpServer server;
  private volatile Runnable onRequest = () -> {};

  private OpenAiStub() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.createContext("/", this::handle);
    server.setExecutor(threads);
    server.start();
  }

  public static OpenAiStub start() {
    return new OpenAiStub();
  }

  /** Queues {@code answers}, one per request to come, in order. */
  public OpenAiStub answer(Answer... answers) {
    this.answers.addAll(List.of(answers));
    return this;
  }

  /** Runs once a request has been received, before it is answered. */
  public OpenAiStub onRequest(Runnable hook) {
    onRequest = hook;
    return this;
  }

  /** The stub's base URL, with no path. */
  public String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  public List<Request> requests() {
    return List.copyOf(requests);
  }

  /** Forgets what it received, what it was to answer and its hook. */
  public void reset() {
    answers.clear();
    requests.clear();
    onRequest = () -> {};
  }

  @Override
  public void close() {
    server.stop(0);
    threads.shutdownNow();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      Map<String, List<String>> headers = new TreeMap<>();
      exchange
          .getRequestHeaders()
          .forEach(
              (name, values) -> headers.put(name.toLowerCase(Locale.ROOT), List.copyOf(values)));
      requests.add(
          new Request(
              exchange.getRequestMethod(),
              exchange.getRequestURI().getRawPath(),
              headers,
              exchange.getRequestBody().readAllBytes()));
      onRequest.run();
      Answer answer = answers.poll();
      if (answer == null) {
        exchange.sendResponseHeaders(500, -1);
        return;
      }
      Thread.sleep(answer.delay());
      byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
      exchange.getResponseBody().write(body);
    } catch (InterruptedException stopped) {
      // The stub stopped while this answer waited: the client gave up on it long ago.
      Thread.currentThread().interrupt();
    } catch (IOException gone) {
      // The client gave up first, as one with a timeout does: there is no one to answer.
    }
  }
}
