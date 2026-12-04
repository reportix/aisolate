package com.reportix.aisolate.airlock.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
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
 * thread, so the stub still answers the next request and stops at once. A streamed answer is
 * written event by event, each flushed, and the stub records the requests whose client closed the
 * connection before their stream's end: a write that fails is how a server sees it.
 */
public final class OpenAiStub implements AutoCloseable {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * One event of a streamed answer.
   *
   * @param frame the event as written, its blank line included
   * @param delay how long the stub waits before it writes the event
   */
  public record Event(String frame, Duration delay) {

    /** {@code data: <data>} and a blank line, as the servers frame an event, at once. */
    public static Event of(String data) {
      return raw("data: " + data + "\n\n");
    }

    /** These bytes as they are, at once: a frame of the test's own. */
    public static Event raw(String frame) {
      return new Event(frame, Duration.ZERO);
    }

    /** This event, after {@code delay}. */
    public Event after(Duration delay) {
      return new Event(frame, delay);
    }
  }

  /**
   * One answer of the stub: a body sent as {@code application/json}, or a stream of events sent as
   * {@code text/event-stream}, status 200.
   *
   * @param delay how long the stub waits before it answers
   * @param events a streamed answer's events, in order; null for a body
   * @param breakOff whether, its events written, the stub drops the connection instead of ending
   *     the stream
   */
  public record Answer(
      int status, String body, Duration delay, List<Event> events, boolean breakOff) {

    /** {@code body} with this status, at once. */
    public static Answer of(int status, String body) {
      return new Answer(status, body, Duration.ZERO, null, false);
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

    /** A stream of these events, each written at once. */
    public static Answer stream(String... data) {
      return stream(List.of(data).stream().map(Event::of).toList());
    }

    /** A stream of these events, each after its delay. */
    public static Answer stream(List<Event> events) {
      return new Answer(200, null, Duration.ZERO, List.copyOf(events), false);
    }

    /** This answer, after {@code delay}. */
    public Answer after(Duration delay) {
      return new Answer(status, body, delay, events, breakOff);
    }

    /** This stream, its connection dropped once its events are written. */
    public Answer brokenOff() {
      return new Answer(status, body, delay, events, true);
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
  private final List<Request> abandoned = new CopyOnWriteArrayList<>();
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

  /** The requests whose client closed the connection before their stream was written whole. */
  public List<Request> abandoned() {
    return List.copyOf(abandoned);
  }

  /** Forgets what it received, what it was to answer and its hook. */
  public void reset() {
    answers.clear();
    requests.clear();
    abandoned.clear();
    onRequest = () -> {};
  }

  @Override
  public void close() {
    server.stop(0);
    threads.shutdownNow();
  }

  private void handle(HttpExchange exchange) throws IOException {
    boolean breaking = false;
    try {
      Map<String, List<String>> headers = new TreeMap<>();
      exchange
          .getRequestHeaders()
          .forEach(
              (name, values) -> headers.put(name.toLowerCase(Locale.ROOT), List.copyOf(values)));
      Request request =
          new Request(
              exchange.getRequestMethod(),
              exchange.getRequestURI().getRawPath(),
              headers,
              exchange.getRequestBody().readAllBytes());
      requests.add(request);
      onRequest.run();
      Answer answer = answers.poll();
      if (answer == null) {
        exchange.sendResponseHeaders(500, -1);
        return;
      }
      Thread.sleep(answer.delay());
      if (answer.events() != null) {
        breaking = stream(exchange, request, answer);
        if (breaking) {
          // Thrown with the exchange open: the server drops the connection, the stream unended
          throw new IllegalStateException("the stub breaks the connection off");
        }
        return;
      }
      byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
      exchange.getResponseBody().write(body);
    } catch (InterruptedException stopped) {
      // The stub stopped while this answer waited: the client gave up on it long ago.
      Thread.currentThread().interrupt();
    } catch (IOException gone) {
      // The client gave up first, as one with a timeout does: there is no one to answer.
    } finally {
      if (!breaking) {
        exchange.close();
      }
    }
  }

  /**
   * Writes the stream's events, each flushed; a write that fails is the client gone, and the
   * request is recorded as abandoned.
   *
   * @return whether the connection is to be broken off now that every event was written
   */
  private boolean stream(HttpExchange exchange, Request request, Answer answer)
      throws InterruptedException {
    exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
    try {
      exchange.sendResponseHeaders(200, 0);
      OutputStream out = exchange.getResponseBody();
      for (Event event : answer.events()) {
        Thread.sleep(event.delay());
        out.write(event.frame().getBytes(StandardCharsets.UTF_8));
        out.flush();
      }
      return answer.breakOff();
    } catch (IOException gone) {
      abandoned.add(request);
      return false;
    }
  }
}
