package com.reportix.aisolate.airlock.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import software.amazon.eventstream.HeaderValue;
import software.amazon.eventstream.Message;

/**
 * Amazon Bedrock's Converse and ConverseStream on 127.0.0.1: it answers each request with the next
 * scripted {@link Answer} and records what it received. Unscripted, it answers 500 with no body. A
 * delayed answer sleeps on its own thread, so the stub still answers the next request and stops at
 * once. A streamed answer is written frame by frame, each an event stream {@link Message} as the
 * service frames it, flushed; the stub records the requests whose client closed the connection
 * before their stream's end: a write that fails is how a server sees it.
 */
public final class ConverseStub implements AutoCloseable {

  /**
   * One frame of a streamed answer.
   *
   * @param headers the message's headers, in order
   * @param payload its JSON payload
   * @param delay how long the stub waits before it writes the frame
   */
  public record Frame(Map<String, String> headers, String payload, Duration delay) {

    /** An event of ConverseStream, {@code messageStart} or {@code contentBlockDelta} say. */
    public static Frame event(String type, String payload) {
      Map<String, String> headers = new LinkedHashMap<>();
      headers.put(":event-type", type);
      headers.put(":content-type", "application/json");
      headers.put(":message-type", "event");
      return new Frame(headers, payload, Duration.ZERO);
    }

    /**
     * An exception in the stream, {@code modelStreamErrorException} say, as the service ends one.
     */
    public static Frame exception(String type, String payload) {
      Map<String, String> headers = new LinkedHashMap<>();
      headers.put(":exception-type", type);
      headers.put(":content-type", "application/json");
      headers.put(":message-type", "exception");
      return new Frame(headers, payload, Duration.ZERO);
    }

    /** This frame, after {@code delay}. */
    public Frame after(Duration delay) {
      return new Frame(headers, payload, delay);
    }

    byte[] bytes() {
      Map<String, HeaderValue> values = new LinkedHashMap<>();
      headers.forEach((name, value) -> values.put(name, HeaderValue.fromString(value)));
      ByteBuffer encoded =
          new Message(values, payload.getBytes(StandardCharsets.UTF_8)).toByteBuffer();
      byte[] bytes = new byte[encoded.remaining()];
      encoded.get(bytes);
      return bytes;
    }
  }

  /**
   * One answer of the stub: a body sent as {@code application/json}, or a stream of frames sent as
   * {@code application/vnd.amazon.eventstream}, status 200.
   *
   * @param headers response headers beside {@code Content-Type: application/json}
   * @param delay how long the stub waits before it answers
   * @param frames a streamed answer's frames, in order; null for a body
   * @param breakOff whether, its frames written, the stub drops the connection instead of ending
   *     the stream
   */
  public record Answer(
      int status,
      Map<String, String> headers,
      String body,
      Duration delay,
      List<Frame> frames,
      boolean breakOff) {

    public Answer(int status, Map<String, String> headers, String body, Duration delay) {
      this(status, headers, body, delay, null, false);
    }

    /** Converse's answer {@code body}, at once. */
    public static Answer ok(String body) {
      return new Answer(200, Map.of(), body, Duration.ZERO);
    }

    /** Converse's answer of the plain text {@code text}, which holds no quote mark. */
    public static Answer text(String text) {
      return ok(
          """
          {"output":{"message":{"role":"assistant","content":[{"text":"%s"}]}},
           "stopReason":"end_turn","usage":{"inputTokens":12,"outputTokens":3,"totalTokens":15},
           "metrics":{"latencyMs":120}}\
          """
              .formatted(text));
    }

    /** Bedrock's refusal: its error code in {@code x-amzn-ErrorType}, as the service sends it. */
    public static Answer refusal(int status, String code, String body) {
      return new Answer(
          status,
          Map.of(
              "x-amzn-ErrorType", code + ":http://internal.amazon.com/coral/com.amazon.bedrock/"),
          body,
          Duration.ZERO);
    }

    /** ConverseStream's answer of these frames, each after its delay. */
    public static Answer stream(List<Frame> frames) {
      return new Answer(200, Map.of(), null, Duration.ZERO, List.copyOf(frames), false);
    }

    /** ConverseStream's answer of these frames, each at once. */
    public static Answer stream(Frame... frames) {
      return stream(List.of(frames));
    }

    /** This answer, after {@code delay}. */
    public Answer after(Duration delay) {
      return new Answer(status, headers, body, delay, frames, breakOff);
    }

    /** This stream, its connection dropped once its frames are written. */
    public Answer brokenOff() {
      return new Answer(status, headers, body, delay, frames, true);
    }
  }

  /**
   * One request the stub received.
   *
   * @param rawPath the path as sent, percent-encoding kept
   * @param headers header names lower-case, the first value of each
   */
  public record Request(String method, String rawPath, Map<String, String> headers, String body) {}

  private final Queue<Answer> answers = new ConcurrentLinkedQueue<>();
  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private final List<Request> abandoned = new CopyOnWriteArrayList<>();
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final HttpServer server;

  private ConverseStub() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.createContext("/", this::handle);
    server.setExecutor(threads);
    server.start();
  }

  public static ConverseStub start() {
    return new ConverseStub();
  }

  /** Queues {@code answers}, one per request to come, in order. */
  public ConverseStub answer(Answer... answers) {
    this.answers.addAll(List.of(answers));
    return this;
  }

  /** The stub as a catalogue entry's URL. */
  public String url() {
    return "http://127.0.0.1:" + port();
  }

  public int port() {
    return server.getAddress().getPort();
  }

  public List<Request> requests() {
    return List.copyOf(requests);
  }

  /** The requests whose client closed the connection before their stream was written whole. */
  public List<Request> abandoned() {
    return List.copyOf(abandoned);
  }

  /** Forgets what it received and what it was to answer. */
  public void reset() {
    answers.clear();
    requests.clear();
    abandoned.clear();
  }

  @Override
  public void close() {
    server.stop(0);
    threads.shutdownNow();
  }

  private void handle(HttpExchange exchange) throws IOException {
    boolean breaking = false;
    try {
      Map<String, String> headers = new HashMap<>();
      exchange
          .getRequestHeaders()
          .forEach((name, values) -> headers.put(name.toLowerCase(), values.getFirst()));
      Request request =
          new Request(
              exchange.getRequestMethod(),
              exchange.getRequestURI().getRawPath(),
              headers,
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      requests.add(request);
      Answer answer = answers.poll();
      if (answer == null) {
        exchange.sendResponseHeaders(500, -1);
        return;
      }
      Thread.sleep(answer.delay());
      if (answer.frames() != null) {
        breaking = stream(exchange, request, answer) && answer.breakOff();
        if (breaking) {
          // Thrown with the exchange open: the server drops the connection, the stream unended
          throw new IllegalStateException("the stub breaks the connection off");
        }
        return;
      }
      byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      answer.headers().forEach(exchange.getResponseHeaders()::add);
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
   * Writes the stream's frames, each flushed; a write that fails is the client gone, and the
   * request is recorded as abandoned.
   *
   * @return whether every frame was written
   */
  private boolean stream(HttpExchange exchange, Request request, Answer answer)
      throws InterruptedException {
    exchange.getResponseHeaders().add("Content-Type", "application/vnd.amazon.eventstream");
    try {
      exchange.sendResponseHeaders(200, 0);
      OutputStream out = exchange.getResponseBody();
      for (Frame frame : answer.frames()) {
        Thread.sleep(frame.delay());
        out.write(frame.bytes());
        out.flush();
      }
      return true;
    } catch (IOException gone) {
      abandoned.add(request);
      return false;
    }
  }
}
