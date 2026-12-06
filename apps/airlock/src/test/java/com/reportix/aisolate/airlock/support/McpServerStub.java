package com.reportix.aisolate.airlock.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A version's MCP server for a conformance runner, no more than a handshake, a list and a call
 * need: it lists the tools its case file gives, answers each call as the case says, keeps every
 * call and counts every list it receives. Its answers are the file's {@code tool_server.answers}
 * with the case's laid over them: {@code text}, {@code isError} and {@code _meta} make the MCP
 * result, {@code status} alone the HTTP status of an answer with no result.
 */
public final class McpServerStub {

  /** One tools/call as the server received it. */
  public record Received(String name, JsonNode arguments, JsonNode meta, String authorization) {}

  private final HttpServer server;
  private final JsonNode tools;
  private final JsonMapper json;
  private final List<Received> calls = new CopyOnWriteArrayList<>();
  private final AtomicInteger listings = new AtomicInteger();
  private volatile Map<String, JsonNode> answers = Map.of();
  private volatile int listingStatus;
  private volatile Duration listingDelay = Duration.ZERO;

  private McpServerStub(HttpServer server, JsonNode tools, JsonMapper json) {
    this.server = server;
    this.tools = tools;
    this.json = json;
  }

  /**
   * @param tools what every tools/list answers, in its order: the case file's {@code
   *     tool_server.tools}
   * @param json the runner's mapper, which reads what the pod sends as the runner compares it
   */
  public static McpServerStub start(JsonNode tools, JsonMapper json) {
    try {
      McpServerStub stub =
          new McpServerStub(
              HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0), tools, json);
      stub.server.createContext("/mcp", stub::handle);
      stub.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      stub.server.start();
      return stub;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The case file's answers with the case's laid over them, tool by tool. */
  public static Map<String, JsonNode> answers(JsonNode file, JsonNode c) {
    Map<String, JsonNode> answers = new HashMap<>();
    file.path("tool_server")
        .path("answers")
        .properties()
        .forEach(answer -> answers.put(answer.getKey(), answer.getValue()));
    c.path("answers")
        .properties()
        .forEach(answer -> answers.put(answer.getKey(), answer.getValue()));
    return answers;
  }

  public String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
  }

  /**
   * @param listingStatus the HTTP status every tools/list gets instead of the list; 0: the list
   */
  public void serve(Map<String, JsonNode> answers, int listingStatus) {
    serve(answers, listingStatus, Duration.ZERO);
  }

  /**
   * @param listingStatus the HTTP status every tools/list gets instead of the list; 0: the list
   * @param listingDelay how long every tools/list waits for its answer, a server slow to list
   */
  public void serve(Map<String, JsonNode> answers, int listingStatus, Duration listingDelay) {
    this.answers = Map.copyOf(answers);
    this.listingStatus = listingStatus;
    this.listingDelay = listingDelay;
  }

  /** Every tools/call received, in order. */
  public List<Received> calls() {
    return calls;
  }

  /** How many tools/list it received. */
  public int listings() {
    return listings.get();
  }

  private void handle(HttpExchange exchange) throws IOException {
    String authorization = exchange.getRequestHeaders().getFirst("Authorization");
    // Like the real server: no bearer, no answer
    if (authorization == null) {
      status(exchange, 401);
      return;
    }
    JsonNode request = json.readTree(exchange.getRequestBody().readAllBytes());
    String method = request.path("method").asString();
    JsonNode params = request.path("params");
    if (method.startsWith("notifications/")) {
      status(exchange, 202);
      return;
    }
    switch (method) {
      case "initialize" ->
          respond(
              exchange,
              request.path("id"),
              json.readTree(
                  "{\"protocolVersion\":\""
                      + params.path("protocolVersion").asString()
                      + "\",\"capabilities\":{\"tools\":{}},"
                      + "\"serverInfo\":{\"name\":\"stub-mcp-server\",\"version\":\"0.1.0\"}}"));
      case "tools/list" -> {
        listings.incrementAndGet();
        hold(listingDelay);
        if (listingStatus != 0) {
          status(exchange, listingStatus);
        } else {
          ObjectNode result = json.createObjectNode();
          result.set("tools", tools);
          respond(exchange, request.path("id"), result);
        }
      }
      case "tools/call" -> {
        String name = params.path("name").asString();
        calls.add(
            new Received(
                name,
                params.has("arguments") ? params.get("arguments") : null,
                params.has("_meta") ? params.get("_meta") : null,
                authorization));
        JsonNode answer = answers.get(name);
        if (answer != null && answer.has("status")) {
          status(exchange, answer.path("status").asInt());
        } else {
          respond(exchange, request.path("id"), resultOf(name, answer));
        }
      }
      default -> status(exchange, 404);
    }
  }

  /** The MCP result of an answer: its text, isError and, when it has one, its _meta. */
  private JsonNode resultOf(String name, JsonNode answer) {
    ObjectNode result = json.createObjectNode();
    ObjectNode content = result.putArray("content").addObject();
    content.put("type", "text");
    if (answer == null) {
      content.put("text", "unknown tool " + name);
      result.put("isError", true);
      return result;
    }
    content.put("text", answer.path("text").asString());
    result.put("isError", answer.path("isError").asBoolean());
    if (answer.has("_meta") && !answer.path("_meta").isNull()) {
      result.set("_meta", answer.path("_meta"));
    }
    return result;
  }

  private void respond(HttpExchange exchange, JsonNode id, JsonNode result) throws IOException {
    ObjectNode response = json.createObjectNode();
    response.put("jsonrpc", "2.0");
    response.set("id", id);
    response.set("result", result);
    byte[] body = json.writeValueAsBytes(response);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, body.length);
    exchange.getResponseBody().write(body);
    exchange.close();
  }

  private static void hold(Duration delay) {
    try {
      Thread.sleep(delay);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static void status(HttpExchange exchange, int status) throws IOException {
    exchange.sendResponseHeaders(status, -1);
    exchange.close();
  }
}
