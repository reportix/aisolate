package com.reportix.aisolate.airlock.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Amazon Bedrock's Converse on 127.0.0.1: it answers each request with the next scripted {@link
 * Answer} and records what it received. Unscripted, it answers 500 with no body. A delayed answer
 * sleeps on its own thread, so the stub still answers the next request and stops at once.
 */
public final class ConverseStub implements AutoCloseable {

  /**
   * One answer of the stub.
   *
   * @param headers response headers beside {@code Content-Type: application/json}
   * @param delay how long the stub waits before it answers
   */
  public record Answer(int status, Map<String, String> headers, String body, Duration delay) {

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
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  public List<Request> requests() {
    return List.copyOf(requests);
  }

  @Override
  public void close() {
    server.stop(0);
    threads.shutdownNow();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      Map<String, String> headers = new HashMap<>();
      exchange
          .getRequestHeaders()
          .forEach((name, values) -> headers.put(name.toLowerCase(), values.getFirst()));
      requests.add(
          new Request(
              exchange.getRequestMethod(),
              exchange.getRequestURI().getRawPath(),
              headers,
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
      Answer answer = answers.poll();
      if (answer == null) {
        exchange.sendResponseHeaders(500, -1);
        return;
      }
      Thread.sleep(answer.delay());
      byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      answer.headers().forEach(exchange.getResponseHeaders()::add);
      exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
      exchange.getResponseBody().write(body);
    } catch (InterruptedException stopped) {
      // The stub stopped while this answer waited: the client gave up on it long ago.
      Thread.currentThread().interrupt();
    }
  }
}
