package com.reportix.aisolate.airlock.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The backend's conversation calls on 127.0.0.1, kept in memory: the open (C2) answers the last 20
 * questions of the conversation, a ticket and the largest answer kept (H2), the append (C4) stores
 * a question and its answer document (H3) under its ticket, refusing an answer the backend refuses,
 * and the history (H5) lists, reads and deletes a person's conversations in an airlock. A
 * conversation is the person's, by the {@code sub} of the person's token it is handed (read, not
 * verified: the pod's own check admitted the token), and its space, airlock and id. It takes the
 * one ingest token it was given and keeps every request it receives, and every exchange it stored.
 * Stopped, nothing listens on its port until {@link #reset}, which also forgets what it kept.
 */
public final class ConversationBackendStub implements AutoCloseable {

  /**
   * One request: its raw path and query (null for none), header names lower-case, the first value
   * of each.
   */
  public record Request(
      String method, String path, String query, Map<String, String> headers, String body) {}

  /**
   * One exchange the append stored, as it came: its answer the document's text, null when the pod
   * sent none.
   */
  public record Stored(String at, String traceId, String question, String answer) {}

  /** The backend's own default, which its open answers. */
  public static final int MAX_ANSWER_BYTES = 262_144;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The backend's reader of an answer: a key given twice makes no JSON object. */
  private static final JsonMapper STRICT =
      JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  private static final String BASE = "/v1/conversations";

  private final String ingestToken;
  private final Map<List<String>, List<Stored>> conversations = new ConcurrentHashMap<>();
  private final Map<String, List<String>> tickets = new ConcurrentHashMap<>();
  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private final List<Stored> stored = new CopyOnWriteArrayList<>();
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final int port;
  private HttpServer server;

  private ConversationBackendStub(String ingestToken) {
    this.ingestToken = ingestToken;
    this.server = listen(0);
    this.port = server.getAddress().getPort();
  }

  public static ConversationBackendStub start(String ingestToken) {
    return new ConversationBackendStub(ingestToken);
  }

  /** {@code aisolate.conversations.url}: the conversation endpoints. */
  public String url() {
    return "http://127.0.0.1:" + port + BASE;
  }

  public List<Request> requests() {
    return List.copyOf(requests);
  }

  /** Every exchange the append stored, in the order they came, whichever the conversation. */
  public List<Stored> stored() {
    return List.copyOf(stored);
  }

  /** Forgets every conversation and request: each test starts on an empty backend. */
  public synchronized void reset() {
    conversations.clear();
    tickets.clear();
    requests.clear();
    stored.clear();
    if (server == null) {
      server = listen(port);
    }
  }

  /** Nothing listens on its port until {@link #reset}. */
  public synchronized void stop() {
    if (server != null) {
      server.stop(0);
      server = null;
    }
  }

  @Override
  public void close() {
    stop();
    threads.shutdownNow();
  }

  private HttpServer listen(int on) {
    try {
      HttpServer listening = HttpServer.create(new InetSocketAddress("127.0.0.1", on), 0);
      listening.createContext(BASE + "/", this::handle);
      listening.setExecutor(threads);
      listening.start();
      return listening;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      Map<String, String> headers = new HashMap<>();
      exchange
          .getRequestHeaders()
          .forEach((name, values) -> headers.put(name.toLowerCase(), values.getFirst()));
      String method = exchange.getRequestMethod();
      String path = exchange.getRequestURI().getRawPath();
      String query = exchange.getRequestURI().getRawQuery();
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      requests.add(new Request(method, path, query, headers, body));
      if (!("Bearer " + ingestToken).equals(headers.get("authorization"))) {
        answer(exchange, 403, "{\"status\":403,\"detail\":\"forbidden\"}");
        return;
      }
      switch (path) {
        case BASE + "/open" ->
            open(exchange, headers.get("aisolate-user-token"), JSON.readTree(body));
        case BASE + "/exchanges" -> append(exchange, JSON.readTree(body));
        default -> history(exchange, method, path, query, headers.get("aisolate-user-token"));
      }
    }
  }

  private void open(HttpExchange exchange, String userToken, JsonNode request) throws IOException {
    String subject = subjectOf(userToken);
    if (subject == null) {
      answer(exchange, 401, "{\"status\":401,\"detail\":\"user token refused\"}");
      return;
    }
    String conversation =
        request.path("conversation").isString()
            ? request.path("conversation").asString()
            : "default";
    List<String> key =
        List.of(
            subject,
            request.path("space").asString(),
            request.path("airlock").asString(),
            conversation);
    String ticket = UUID.randomUUID().toString();
    tickets.put(ticket, key);
    List<Stored> kept = conversations.getOrDefault(key, List.of());
    ObjectNode opened = JSON.createObjectNode().put("conversation", conversation);
    // The questions alone: an open recalls no answer.
    opened.putPOJO(
        "questions",
        kept.subList(Math.max(0, kept.size() - 20), kept.size()).stream()
            .map(question -> Map.of("text", question.question(), "at", question.at()))
            .toList());
    opened.put("ticket", ticket);
    opened.put("max_answer_bytes", MAX_ANSWER_BYTES);
    answer(exchange, 200, JSON.writeValueAsString(opened));
  }

  private void append(HttpExchange exchange, JsonNode request) throws IOException {
    List<String> key = tickets.get(request.path("ticket").asString(""));
    if (key == null) {
      answer(exchange, 403, "{\"status\":403,\"detail\":\"ticket refused\"}");
      return;
    }
    JsonNode document = request.path("answer");
    if (!document.isMissingNode() && !document.isNull() && !jsonObject(document)) {
      answer(exchange, 400, "{\"status\":400,\"detail\":\"answer\"}");
      return;
    }
    Stored exchanged =
        new Stored(
            request.path("at").asString(),
            request.path("trace_id").isString() ? request.path("trace_id").asString() : null,
            request.path("question").asString(),
            document.isString() ? document.asString() : null);
    List<Stored> kept = conversations.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>());
    kept.add(exchanged);
    stored.add(exchanged);
    answer(exchange, 201, "{\"position\":" + kept.size() + "}");
  }

  /**
   * H5: {@code GET} and {@code DELETE} of {@code /v1/conversations/{space}/{airlock}[/{id}]}, the
   * version named in the query. The list holds the person's conversations of that airlock, the one
   * whose last exchange is the latest first; a read, every exchange of one, each answer document
   * embedded. One page, always.
   */
  private void history(
      HttpExchange exchange, String method, String path, String query, String userToken)
      throws IOException {
    String[] named = path.substring(BASE.length() + 1).split("/");
    if (named.length < 2 || named.length > 3) {
      answer(exchange, 404, "{\"status\":404}");
      return;
    }
    if (query == null || !query.matches("(.*&)?version=[^&]+(&.*)?")) {
      answer(exchange, 400, "{\"status\":400,\"detail\":\"version\"}");
      return;
    }
    String subject = subjectOf(userToken);
    if (subject == null) {
      answer(exchange, 401, "{\"status\":401,\"detail\":\"user token refused\"}");
      return;
    }
    String version = query.replaceAll("(?:.*&)?version=([^&]+).*", "$1");
    List<String> airlock = List.of(subject, named[0], named[1]);
    List<String> one = named.length == 3 ? List.of(subject, named[0], named[1], named[2]) : null;
    switch (method + (one == null ? " all" : " one")) {
      case "GET all" -> answer(exchange, 200, list(airlock));
      case "GET one" -> {
        List<Stored> kept = conversations.get(one);
        if (kept == null) {
          answer(exchange, 404, "{\"status\":404,\"detail\":\"no such conversation\"}");
        } else {
          answer(exchange, 200, read(named[2], version, kept));
        }
      }
      case "DELETE one" -> {
        if (conversations.remove(one) == null) {
          answer(exchange, 404, "{\"status\":404,\"detail\":\"no such conversation\"}");
        } else {
          answer(exchange, 204, "");
        }
      }
      case "DELETE all" -> {
        conversations.keySet().removeIf(key -> key.subList(0, 3).equals(airlock));
        answer(exchange, 204, "");
      }
      default -> answer(exchange, 405, "{\"status\":405}");
    }
  }

  private String list(List<String> airlock) {
    ArrayNode listed = JSON.createArrayNode();
    conversations.entrySet().stream()
        .filter(kept -> kept.getKey().subList(0, 3).equals(airlock) && !kept.getValue().isEmpty())
        .sorted(
            Comparator.comparing(
                    (Map.Entry<List<String>, List<Stored>> kept) -> kept.getValue().getLast().at())
                .reversed())
        .forEach(kept ->
            listed
                .addObject()
                .put("id", kept.getKey().get(3))
                .put("title", kept.getValue().getFirst().question())
                .put("created_at", kept.getValue().getFirst().at())
                .put("last_exchange_at", kept.getValue().getLast().at())
                .put("exchanges", kept.getValue().size()));
    ObjectNode page = JSON.createObjectNode();
    page.set("conversations", listed);
    page.putNull("next_cursor");
    return JSON.writeValueAsString(page);
  }

  private static String read(String id, String version, List<Stored> kept) {
    ArrayNode exchanges = JSON.createArrayNode();
    for (int i = 0; i < kept.size(); i++) {
      Stored exchanged = kept.get(i);
      ObjectNode one =
          exchanges
              .addObject()
              .put("position", i + 1)
              .put("at", exchanged.at())
              .put("version", version)
              .put("trace_id", exchanged.traceId())
              .put("unreadable", false)
              .put("question", exchanged.question());
      one.set("answer", exchanged.answer() == null ? null : JSON.readTree(exchanged.answer()));
    }
    ObjectNode page = JSON.createObjectNode().put("id", id);
    page.set("exchanges", exchanges);
    page.putNull("next_cursor");
    return JSON.writeValueAsString(page);
  }

  /** As the backend judges an answer: a string whose whole text is one JSON object. */
  private static boolean jsonObject(JsonNode answer) {
    if (!answer.isString()) {
      return false;
    }
    try {
      JsonNode read = STRICT.readTree(answer.asString());
      return read != null && read.isObject();
    } catch (JacksonException notAnObject) {
      return false;
    }
  }

  /** The {@code sub} of a JWT's payload; null when there is none. */
  private static String subjectOf(String token) {
    if (token == null || token.split("\\.").length != 3) {
      return null;
    }
    JsonNode claims =
        JSON.readTree(
            new String(
                Base64.getUrlDecoder().decode(token.split("\\.")[1]), StandardCharsets.UTF_8));
    return claims.path("sub").isString() ? claims.path("sub").asString() : null;
  }

  private static void answer(HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    // Never a connection kept open: one would outlive a stop.
    exchange.getResponseHeaders().add("Connection", "close");
    exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    exchange.getResponseBody().write(bytes);
  }
}
