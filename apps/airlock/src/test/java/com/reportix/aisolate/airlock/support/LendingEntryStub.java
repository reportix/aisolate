package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.config.Borrowed;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * The lending entries a borrowing pod asks, for a test and a conformance runner. One JDK server
 * that the client under test is given as its proxy ({@code
 * HttpClient.newBuilder().proxy(stub.proxy())}), so a request leaves the client exactly as it
 * leaves the pod: its target the lending pod's absolute address, its {@code Host} that pod's, and
 * nothing in the code under test that knows of a stub. The stub tells the lendings apart by that
 * host, answers a list and each tool as a test sets them, by lending airlock, and keeps every
 * request it receives, whatever it answers.
 *
 * <p>Unset, a lending's list is {@code tools: []} and a call the entry's {@code -32602}, as the
 * entry answers a person it does not admit and a tool it does not lend. A request for a host no
 * lending was declared at is a proxy's 502.
 */
public final class LendingEntryStub implements AutoCloseable {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final Answer NOTHING_LISTED = Answer.result("{\"tools\":[]}");

  /**
   * One request as the stub received it.
   *
   * @param lendingAirlock the lending airlock its host is the address of; null for a host no
   *     lending was declared at
   * @param uri its target as sent, absolute
   * @param headers its headers, by name in any case, each with its values in order
   * @param body its body as text
   */
  public record Received(
      String lendingAirlock, URI uri, Map<String, List<String>> headers, String body) {

    /** The first value of that header, by its name in any case; null when it was not sent. */
    public String header(String name) {
      List<String> values = headers.get(name);
      return values == null || values.isEmpty() ? null : values.getFirst();
    }

    /** The JSON-RPC method of its body; null when its body is no JSON-RPC request. */
    public String method() {
      JsonNode method = message().path("method");
      return method.isString() ? method.stringValue() : null;
    }

    /** The tool a {@code tools/call} names; null for any other request. */
    public String tool() {
      JsonNode name = message().path("params").path("name");
      return "tools/call".equals(method()) && name.isString() ? name.stringValue() : null;
    }

    /** Its body as JSON; a missing node when it is none. */
    public JsonNode message() {
      try {
        return JSON.readTree(body);
      } catch (JacksonException notJson) {
        return MissingNode.getInstance();
      }
    }
  }

  /** What the stub answers one request with. */
  public sealed interface Answer {

    /** HTTP 200, a JSON-RPC result answering the request's id; {@code result} its JSON text. */
    static Answer result(String result) {
      return new Result(result);
    }

    /** HTTP 200, a JSON-RPC error answering the request's id, as the lending entry writes one. */
    static Answer error(int code, String message) {
      return new Error(code, message);
    }

    /** That status and no body. */
    static Answer status(int status) {
      return new Status(status, null, "");
    }

    /** That status with that body of that type: whatever an answer that is no JSON-RPC may be. */
    static Answer body(int status, String contentType, String body) {
      return new Status(status, contentType, body);
    }

    /**
     * HTTP 200, {@code text/event-stream}: a notification, which has no id, then the result
     * answering the request's id, as a streamable HTTP server may send it.
     */
    static Answer eventStream(String result) {
      return new EventStream(result);
    }

    /** No answer: the exchange is held open until the stub is closed. */
    static Answer silence() {
      return new Silence();
    }

    record Result(String result) implements Answer {}

    record Error(int code, String message) implements Answer {}

    record Status(int status, String contentType, String body) implements Answer {}

    record EventStream(String result) implements Answer {}

    record Silence() implements Answer {}
  }

  private final HttpServer server;
  private final ExecutorService executor;
  private final CountDownLatch closed = new CountDownLatch(1);
  private final Map<String, String> airlocksByHost = new ConcurrentHashMap<>();
  private final Map<String, Answer> lists = new ConcurrentHashMap<>();
  private final Map<String, Map<String, Answer>> calls = new ConcurrentHashMap<>();
  private final List<Received> received = new CopyOnWriteArrayList<>();

  private LendingEntryStub(HttpServer server, ExecutorService executor) {
    this.server = server;
    this.executor = executor;
  }

  public static LendingEntryStub start() {
    try {
      ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
      LendingEntryStub stub =
          new LendingEntryStub(
              HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0), executor);
      stub.server.createContext("/", stub::handle);
      stub.server.setExecutor(executor);
      stub.server.start();
      return stub;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** What the client under test is given as its proxy: every request comes here. */
  public ProxySelector proxy() {
    return ProxySelector.of(server.getAddress());
  }

  /**
   * Declares a lending the stub answers for, at the address {@link Borrowed#address} gives its
   * three fields, so a request is told apart by its host.
   */
  public LendingEntryStub lender(String space, String airlock, String version) {
    airlocksByHost.put(
        URI.create(Borrowed.address(space, airlock, version)).getAuthority(), airlock);
    return this;
  }

  /** What every {@code tools/list} of that lending airlock is answered with from now on. */
  public LendingEntryStub list(String lendingAirlock, Answer answer) {
    lists.put(lendingAirlock, answer);
    return this;
  }

  /** What every {@code tools/call} of that tool at that lending airlock is answered with. */
  public LendingEntryStub call(String lendingAirlock, String tool, Answer answer) {
    calls.computeIfAbsent(lendingAirlock, airlock -> new ConcurrentHashMap<>()).put(tool, answer);
    return this;
  }

  /** Every request received, in order. */
  public List<Received> received() {
    return List.copyOf(received);
  }

  /** Every request received at that lending airlock's address, in order. */
  public List<Received> received(String lendingAirlock) {
    return received.stream()
        .filter(request -> lendingAirlock.equals(request.lendingAirlock()))
        .toList();
  }

  /** Releases every silent exchange, then stops. */
  @Override
  public void close() {
    closed.countDown();
    server.stop(0);
    executor.shutdownNow();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
      exchange
          .getRequestHeaders()
          .forEach((name, values) -> headers.put(name, List.copyOf(values)));
      String airlock = airlocksByHost.get(exchange.getRequestHeaders().getFirst("Host"));
      Received request = new Received(airlock, exchange.getRequestURI(), headers, body);
      received.add(request);
      if (airlock == null) {
        exchange.sendResponseHeaders(502, -1);
        return;
      }
      answer(exchange, request.message().path("id"), answerFor(airlock, request));
    }
  }

  private Answer answerFor(String airlock, Received request) {
    String method = request.method();
    if ("tools/list".equals(method)) {
      return lists.getOrDefault(airlock, NOTHING_LISTED);
    }
    if ("tools/call".equals(method)) {
      Answer answer = calls.getOrDefault(airlock, Map.of()).get(request.tool());
      return answer != null ? answer : Answer.error(-32602, "Unknown tool: " + request.tool());
    }
    return method == null
        ? Answer.status(400)
        : Answer.error(-32601, "Method not found: " + method);
  }

  private void answer(HttpExchange exchange, JsonNode id, Answer answer) throws IOException {
    switch (answer) {
      case Answer.Result result ->
          send(
              exchange,
              200,
              "application/json",
              response(id, "result", JSON.readTree(result.result())));
      case Answer.Error error -> {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("code", error.code());
        detail.put("message", error.message());
        send(exchange, 200, "application/json", response(id, "error", JSON.valueToTree(detail)));
      }
      case Answer.Status status -> {
        if (status.contentType() == null) {
          exchange.sendResponseHeaders(status.status(), -1);
        } else {
          send(exchange, status.status(), status.contentType(), status.body());
        }
      }
      case Answer.EventStream stream -> {
        List<String> events = new ArrayList<>();
        events.add(
            "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\","
                + "\"params\":{\"level\":\"info\",\"data\":\"listing\"}}\n\n");
        events.add(
            "event: message\ndata: "
                + response(id, "result", JSON.readTree(stream.result()))
                + "\n\n");
        send(exchange, 200, "text/event-stream", String.join("", events));
      }
      case Answer.Silence silence -> awaitClose();
    }
  }

  private static String response(JsonNode id, String member, JsonNode value) {
    Map<String, Object> message = new LinkedHashMap<>();
    message.put("jsonrpc", "2.0");
    message.put("id", id.isMissingNode() ? null : id);
    message.put(member, value);
    return JSON.writeValueAsString(message);
  }

  private static void send(HttpExchange exchange, int status, String contentType, String body)
      throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", contentType);
    exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    if (bytes.length > 0) {
      exchange.getResponseBody().write(bytes);
    }
  }

  private void awaitClose() {
    try {
      closed.await();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
