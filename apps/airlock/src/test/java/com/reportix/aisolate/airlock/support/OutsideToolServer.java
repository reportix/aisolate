package com.reportix.aisolate.airlock.support;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * An outside MCP tool server, as a connector's pod reaches one (connectors design, sections 5.4 to
 * 5.6 and 12): a JDK server on 127.0.0.1 at {@code /mcp}, speaking the streamable HTTP transport of
 * MCP 2025-06-18, with one tool for each case of what a server may answer, each named for its case.
 *
 * <p>It is the oracle of the connector's security tests, so it is strict where a lenient server
 * would let a broken client pass. Every request is recorded, then its token is checked ({@link
 * TokenCheck}): a token that fails is answered 401. Past the token, a request is held to the
 * transport as a server may hold it: a POST (405 otherwise), of {@code application/json} (415),
 * that accepts both {@code application/json} and {@code text/event-stream} (406), holding one
 * JSON-RPC 2.0 message, no batch (400). After the handshake, every request carries the {@code
 * MCP-Protocol-Version} the server answered (400) and, while it gives sessions, the session it gave
 * (400 without one, 404 for one it forgot or never gave); an {@code initialize} carries none (400).
 * A session is its opener's: another bearer naming it is answered 404, as for a session it never
 * gave. On a session, no request but a {@code ping} comes before its {@code
 * notifications/initialized} (400). A notification is answered 202; a response, 202 when it answers
 * a request of the server's own, 400 otherwise. An unknown method is answered {@code -32601}; an
 * unknown tool, a call without a name, arguments that are no object and a cursor it never gave,
 * {@code -32602}.
 *
 * <p>It never prints what it holds: no token, no session id, no header value. {@link Received}
 * prints the names of the headers alone; the tokens it accepted and the sessions it gave are handed
 * to a test to be searched for, never shown.
 */
public final class OutsideToolServer implements AutoCloseable {

  /** The revision the connector speaks, and the server answers unless told otherwise. */
  public static final String PROTOCOL_VERSION = "2025-06-18";

  /** In each answer of a failing tool: a test finds it wherever the server's own text went. */
  public static final String SERVER_ERROR_TEXT = "SERVER-ERROR-TEXT";

  /** AIsolate's own audience, which a token meant for a tool server never names. */
  private static final String AISOLATE = "aisolate";

  /**
   * How long {@code slow_search} waits until a test says otherwise: past the call's fifteen
   * seconds, so that a tool named slow is slow.
   */
  private static final Duration SLOW = Duration.ofSeconds(20);

  /**
   * Where an endless answer stops all the same: 64 MiB, far past any bound a test sets and what
   * loopback's socket buffers hold, so that a client that read it all shows in {@link
   * #endlessWritten()}.
   */
  public static final long ENDLESS = 64L * 1024 * 1024;

  private static final String PATH = "/mcp";

  private static final Pattern CURSOR = Pattern.compile("page-([1-9][0-9]{0,5})");

  /** A 1×1 PNG: a picture the connector drops. */
  private static final String PICTURE =
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";

  /**
   * What the client sent, read as written: each key once, numbers as written, nothing after the
   * value, so that a request a lenient reader would take is a request this server refuses.
   */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  /** The tools, in the order they are listed: a mark of null lists the tool without annotations. */
  private record Tool(String name, String description, Boolean readOnly) {}

  private static final List<Tool> TOOLS =
      List.of(
          new Tool(
              "search_minutes", "Searches the board's minutes and returns them as records.", true),
          new Tool("list_minutes", "Lists the quarter's minutes with their budgets.", true),
          new Tool("minute_record", "Returns one minute as a record.", true),
          new Tool("read_minute", "Returns the text of one minute.", true),
          new Tool("minute_pages", "Returns one minute page by page.", true),
          new Tool("minute_scan", "Returns the scan of one minute and its transcription.", true),
          new Tool("scan_only", "Returns the scan of one minute.", true),
          new Tool("nested_minutes", "Lists minutes with their chairs.", true),
          new Tool("own_minutes", "Lists the minutes, marking those the caller took.", true),
          new Tool("many_minutes", "Lists every minute of the archive.", true),
          new Tool("wide_minutes", "Lists minutes with every field of their form.", true),
          new Tool("long_minute", "Returns the full transcript of the annual meeting.", true),
          new Tool("failing_search", "Searches the minutes' index.", true),
          new Tool("broken_search", "Searches the minutes through the old search service.", true),
          new Tool("slow_search", "Searches the full text of the minutes.", true),
          new Tool("huge_search", "Searches the minutes and returns every match in full.", true),
          new Tool("moved_search", "Searches the minutes at their old address.", true),
          new Tool("asking_search", "Searches the minutes, asking a model to sum them up.", true),
          new Tool("garbled_search", "Searches the minutes through a broken proxy.", true),
          new Tool("unmarked_search", "Searches the minutes, declaring nothing.", null),
          new Tool("writing_search", "Searches the minutes and marks each one read.", false),
          new Tool("verbose_search", verbose(), true),
          new Tool("not_lent_search", "Searches the minutes of the closed sessions.", true));

  /**
   * How a server checks the bearer of each request. Holds no token.
   *
   * @param decoder null for {@link #anyBearer()}
   */
  public record TokenCheck(JwtDecoder decoder, String issuer, String audience, String client) {

    /**
     * Verified against the realm's keys; aud must hold audience and not aisolate; azp must be
     * client.
     *
     * @param jwkSetUri the realm's keys, {@code <issuer>/protocol/openid-connect/certs}
     */
    public static TokenCheck keycloak(
        String jwkSetUri, String issuer, String audience, String client) {
      NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
      // Spring's own checks, the token's type among them, which a validator set alone would drop;
      // and no clock skew: a token past its exp is refused however recently it ended, as the
      // connector must never send one
      decoder.setJwtValidator(
          JwtValidators.createDefaultWithValidators(
              List.of(new JwtTimestampValidator(Duration.ZERO))));
      return new TokenCheck(decoder, issuer, audience, client);
    }

    /** Any bearer at all, for the tests of the transport, which need no identity provider. */
    public static TokenCheck anyBearer() {
      return new TokenCheck(null, null, null, null);
    }

    private Verdict verdict(String token) {
      if (token == null) {
        return Verdict.REFUSED;
      }
      if (decoder == null) {
        return new Verdict(true, null, List.of(), null);
      }
      Jwt jwt;
      try {
        jwt = decoder.decode(token);
      } catch (JwtException refused) {
        // Its message is never read: it may describe the token
        return Verdict.REFUSED;
      }
      List<String> aud = jwt.getAudience() == null ? List.of() : List.copyOf(jwt.getAudience());
      String subject = jwt.getSubject();
      String azp = jwt.getClaimAsString("azp");
      boolean accepted =
          issuer.equals(jwt.getClaimAsString("iss"))
              && aud.contains(audience)
              && !aud.contains(AISOLATE)
              && client.equals(azp)
              && subject != null
              && !subject.isBlank();
      return new Verdict(accepted, subject, aud, azp);
    }
  }

  /**
   * What the check made of a token: the claims of one whose signature it verified, accepted or not;
   * none for any other.
   */
  private record Verdict(boolean accepted, String subject, List<String> audience, String client) {
    static final Verdict REFUSED = new Verdict(false, null, List.of(), null);
  }

  /**
   * One request as received: never printed.
   *
   * @param method its JSON-RPC method; null for a response of the client's and for a body that is
   *     no JSON-RPC message
   * @param tool the tool a {@code tools/call} names
   * @param headers every header, by its lower-case name, read in any case
   * @param body its body as JSON; null when it is none
   * @param subject the {@code sub} of a token the check verified, accepted or refused; null
   *     otherwise, and always under {@link TokenCheck#anyBearer()}
   * @param audience that token's {@code aud}; empty otherwise
   * @param client that token's {@code azp}
   * @param refused its token failed the check, and it was answered 401; or it named a session
   *     another bearer opened, and it was answered 404
   */
  public record Received(
      String method,
      String tool,
      Map<String, List<String>> headers,
      JsonNode body,
      String subject,
      List<String> audience,
      String client,
      boolean refused) {

    /** The headers' names alone: their values hold the token and the session. */
    @Override
    public String toString() {
      return "Received[method="
          + method
          + ", tool="
          + tool
          + ", headerNames="
          + headers.keySet()
          + ", subject="
          + subject
          + ", audience="
          + audience
          + ", client="
          + client
          + ", refused="
          + refused
          + "]";
    }
  }

  private final HttpServer server;
  private final ExecutorService executor;
  private final TokenCheck check;
  private final SecureRandom random = new SecureRandom();
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private final Set<String> accepted = Collections.synchronizedSet(new LinkedHashSet<>());
  private final List<String> given = new CopyOnWriteArrayList<>();

  /** The bytes each endless answer wrote, once it ended. */
  private final List<Long> endlessWritten = new CopyOnWriteArrayList<>();

  private final Set<String> live = ConcurrentHashMap.newKeySet();

  /** The sessions whose {@code notifications/initialized} came. */
  private final Set<String> initialized = ConcurrentHashMap.newKeySet();

  /** Each session given, with the token that opened it: never printed. */
  private final Map<String, String> openers = new ConcurrentHashMap<>();

  private final Set<String> unmarked = ConcurrentHashMap.newKeySet();

  /** The ids of the server's own requests not yet answered, as JSON text. */
  private final Set<String> asked = ConcurrentHashMap.newKeySet();

  private final AtomicLong askedIds = new AtomicLong();

  private volatile boolean sessions;
  private volatile int pageSize;
  private volatile boolean repeatCursor;
  private volatile Duration delay;
  private volatile Duration listDelay;
  private volatile URI redirectTo;
  private volatile int listStatus;

  /** The status a request of each method is answered with, no body, in place of its answer. */
  private final Map<String, Integer> statuses = new ConcurrentHashMap<>();

  private volatile String protocolVersion;
  private volatile boolean eventStream;
  private volatile boolean streamCutShort;
  private volatile boolean endless;

  private OutsideToolServer(HttpServer server, ExecutorService executor, TokenCheck check) {
    this.server = server;
    this.executor = executor;
    this.check = check;
    // Not among the defaults: a reset keeps it, as it keeps the sessions given
    this.sessions = true;
    defaults();
  }

  public static OutsideToolServer start(TokenCheck check) {
    try {
      ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
      OutsideToolServer fake =
          new OutsideToolServer(
              HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0), executor, check);
      // Every path, so that a request anywhere on it is recorded
      fake.server.createContext("/", fake::handle);
      fake.server.setExecutor(executor);
      fake.server.start();
      return fake;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public URI url() {
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + PATH);
  }

  /** Every request received, in order. */
  public List<Received> received() {
    return List.copyOf(received);
  }

  /**
   * Each token it accepted, once, in the order first accepted: to be searched for, never printed.
   */
  public List<String> acceptedTokens() {
    synchronized (accepted) {
      return List.copyOf(accepted);
    }
  }

  /**
   * The bytes each endless answer ({@link #endless}) wrote before its client left, or before {@link
   * #ENDLESS} stopped it, in the order they ended; an answer still being written is not there yet.
   * A client that stops reading at its bound leaves one far below {@link #ENDLESS}: what it read,
   * and what the sockets between them held.
   */
  public List<Long> endlessWritten() {
    return List.copyOf(endlessWritten);
  }

  /** Every {@code Mcp-Session-Id} it gave, in order, forgotten or not: never printed. */
  public List<String> sessionIds() {
    return List.copyOf(given);
  }

  /**
   * What it received and accepted is forgotten and every setting is back to its default but {@link
   * #sessions}, which stays as it was; the sessions it gave stay live, so that a pod holding one
   * goes on after another test's reset, and a fake shared by tests that give none goes on giving
   * none.
   */
  public void reset() {
    received.clear();
    accepted.clear();
    endlessWritten.clear();
    defaults();
  }

  /**
   * Whether {@code initialize} gives a session, and later requests must carry it: by default, yes.
   * A {@link #reset()} keeps it.
   */
  public void sessions(boolean give) {
    sessions = give;
  }

  /** Every session given so far answers 404 from now on, as a server that restarted. */
  public void forgetSessions() {
    live.clear();
    initialized.clear();
  }

  /** That tool is listed without its annotations from now on, as a server that dropped its mark. */
  public void unmark(String tool) {
    unmarked.add(tool);
  }

  /**
   * Pages of that many tools, each but the last with a {@code nextCursor}: by default, one page.
   */
  public void pageSize(int tools) {
    if (tools < 1) {
      throw new IllegalArgumentException("a page holds at least one tool");
    }
    pageSize = tools;
  }

  /**
   * Every page's {@code nextCursor} the second page's, the last's too, so that a client following
   * it loops.
   */
  public void repeatCursor(boolean repeat) {
    repeatCursor = repeat;
  }

  /** How long {@code slow_search} waits before its answer: by default, past the call's limit. */
  public void delay(Duration slow) {
    delay = slow;
  }

  /** How long each {@code initialize} and each {@code tools/list} page waits: by default, none. */
  public void listDelay(Duration slow) {
    listDelay = slow;
  }

  /** Where {@code moved_search} is redirected: by default, the server's own address. */
  public void redirectTo(URI other) {
    redirectTo = other;
  }

  /** The status every {@code tools/list} is answered with, no body; 200, the default: the list. */
  public void listStatus(int status) {
    listStatus = status;
  }

  /**
   * The status every request of that method, a notification's included, is answered with from now
   * on, no body, once its token and its transport are checked; until then, its own answer.
   */
  public void status(String method, int status) {
    statuses.put(method, status);
  }

  /** The version {@code initialize} answers, and later requests must carry. */
  public void protocolVersion(String answered) {
    protocolVersion = answered;
  }

  /**
   * Whether every request is answered as {@code text/event-stream} holding its one response rather
   * than as {@code application/json}: by default, JSON. {@code asking_search} always streams.
   */
  public void eventStream(boolean on) {
    eventStream = on;
  }

  /**
   * Whether every answer sent as a stream ends before its response, the events before it sent: by
   * default, no. {@code asking_search}'s stream then holds its request and its notification alone,
   * and a stream of one response holds nothing.
   */
  public void streamCutShort(boolean on) {
    streamCutShort = on;
  }

  /**
   * Whether {@code huge_search}'s answer never ends: by default, no. As JSON, one text that never
   * closes; as a stream ({@link #eventStream}), notifications that never stop, each small, so that
   * only a bound on the whole answer stops them. It goes on until the client leaves.
   */
  public void endless(boolean on) {
    endless = on;
  }

  /** Releases every waiting answer, then stops. */
  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  private void defaults() {
    pageSize = Integer.MAX_VALUE;
    repeatCursor = false;
    delay = SLOW;
    listDelay = Duration.ZERO;
    redirectTo = null;
    listStatus = 200;
    statuses.clear();
    protocolVersion = PROTOCOL_VERSION;
    eventStream = false;
    streamCutShort = false;
    endless = false;
    unmarked.clear();
  }

  private void handle(HttpExchange exchange) {
    try (exchange) {
      answer(exchange);
    } catch (InterruptedException closing) {
      // Stopped while it waited: no answer is owed
      Thread.currentThread().interrupt();
    } catch (IOException left) {
      // The client left mid-answer, as one that bounds what it reads does: nothing more is owed
    }
  }

  private void answer(HttpExchange exchange) throws IOException, InterruptedException {
    Headers headers = exchange.getRequestHeaders();
    JsonNode body = parsed(exchange.getRequestBody().readAllBytes());
    String method =
        body != null && body.path("method").isString() ? body.get("method").asString() : null;
    JsonNode params = body == null ? null : body.path("params");
    String tool =
        "tools/call".equals(method) && params.path("name").isString()
            ? params.get("name").asString()
            : null;
    String token = bearer(headers);
    Verdict verdict = check.verdict(token);
    String session = single(headers, "Mcp-Session-Id");
    String opener = session == null ? null : openers.get(session);
    // Another person's bearer on a session: it is not theirs to go on with
    boolean stranger = opener != null && !opener.equals(token);
    received.add(
        new Received(
            method,
            tool,
            copyOf(headers),
            body,
            verdict.subject(),
            verdict.audience(),
            verdict.client(),
            !verdict.accepted() || stranger));
    if (!verdict.accepted()) {
      exchange.getResponseHeaders().add("WWW-Authenticate", "Bearer");
      status(exchange, 401);
      return;
    }
    if (stranger) {
      // As for a session it never gave: the answer tells the stranger nothing of it
      status(exchange, 404);
      return;
    }
    accepted.add(token);
    if (!PATH.equals(exchange.getRequestURI().getPath())) {
      status(exchange, 404);
      return;
    }
    if (!"POST".equals(exchange.getRequestMethod())) {
      // No stream of the server's own to open with a GET, and no session to end with a DELETE
      exchange.getResponseHeaders().add("Allow", "POST");
      status(exchange, 405);
      return;
    }
    if (!isJson(single(headers, "Content-Type"))) {
      status(exchange, 415);
      return;
    }
    if (!acceptsBoth(headers.get("Accept"))) {
      status(exchange, 406);
      return;
    }
    if (body == null
        || !body.isObject()
        || !body.path("jsonrpc").isString()
        || !"2.0".equals(body.get("jsonrpc").asString())) {
      status(exchange, 400);
      return;
    }
    boolean initialize = "initialize".equals(method) && body.has("id");
    if (initialize) {
      if (session != null || headers.containsKey("Mcp-Session-Id")) {
        status(exchange, 400);
        return;
      }
    } else {
      if (session != null && !live.contains(session)) {
        status(exchange, 404);
        return;
      }
      if (session == null && (sessions || headers.containsKey("Mcp-Session-Id"))) {
        status(exchange, 400);
        return;
      }
      if (!protocolVersion.equals(single(headers, "MCP-Protocol-Version"))) {
        status(exchange, 400);
        return;
      }
    }
    Integer forced = method == null ? null : statuses.get(method);
    if (forced != null) {
      status(exchange, forced);
      return;
    }
    if (method != null) {
      if (!body.has("id")) {
        if ("notifications/initialized".equals(method) && session != null) {
          initialized.add(session);
        }
        status(exchange, 202);
        return;
      }
      JsonNode id = body.get("id");
      if (!id.isString() && !id.isIntegralNumber()) {
        status(exchange, 400);
        return;
      }
      if (!initialize
          && !"ping".equals(method)
          && session != null
          && !initialized.contains(session)) {
        // The client has not said it is ready: the lifecycle allows it a ping alone
        status(exchange, 400);
        return;
      }
      request(exchange, method, id, params, token);
      return;
    }
    boolean response = body.has("id") && (body.has("result") != body.has("error"));
    status(exchange, response && asked.remove(body.get("id").toString()) ? 202 : 400);
  }

  private void request(
      HttpExchange exchange, String method, JsonNode id, JsonNode params, String token)
      throws IOException, InterruptedException {
    switch (method) {
      case "initialize" -> initialize(exchange, id, params, token);
      case "ping" -> respond(exchange, id, JSON.createObjectNode());
      case "tools/list" -> list(exchange, id, params);
      case "tools/call" -> call(exchange, id, params, token);
      default -> error(exchange, id, -32601, "Method not found");
    }
  }

  private void initialize(HttpExchange exchange, JsonNode id, JsonNode params, String token)
      throws IOException, InterruptedException {
    Thread.sleep(listDelay);
    if (!params.path("protocolVersion").isString()
        || !params.path("capabilities").isObject()
        || !params.path("clientInfo").path("name").isString()
        || !params.path("clientInfo").path("version").isString()) {
      error(exchange, id, -32602, "Invalid params");
      return;
    }
    ObjectNode result = JSON.createObjectNode();
    result.put("protocolVersion", protocolVersion);
    result.putObject("capabilities").putObject("tools").put("listChanged", false);
    result.putObject("serverInfo").put("name", "outside-tool-server").put("version", "1.0.0");
    if (sessions) {
      byte[] bytes = new byte[16];
      random.nextBytes(bytes);
      String session = HexFormat.of().formatHex(bytes);
      live.add(session);
      given.add(session);
      openers.put(session, token);
      exchange.getResponseHeaders().add("Mcp-Session-Id", session);
    }
    respond(exchange, id, result);
  }

  private void list(HttpExchange exchange, JsonNode id, JsonNode params)
      throws IOException, InterruptedException {
    Thread.sleep(listDelay);
    if (listStatus != 200) {
      status(exchange, listStatus);
      return;
    }
    int from = 0;
    if (params.has("cursor")) {
      Matcher page = CURSOR.matcher(decoded(params.get("cursor")));
      from = page.matches() ? Integer.parseInt(page.group(1)) : TOOLS.size();
      if (from >= TOOLS.size()) {
        error(exchange, id, -32602, "Invalid cursor");
        return;
      }
    }
    int size = pageSize;
    int to = (int) Math.min((long) from + size, TOOLS.size());
    ObjectNode result = JSON.createObjectNode();
    ArrayNode tools = result.putArray("tools");
    TOOLS.subList(from, to).forEach(tool -> tools.add(listed(tool)));
    if (repeatCursor && size < TOOLS.size()) {
      result.put("nextCursor", cursor(size));
    } else if (to < TOOLS.size()) {
      result.put("nextCursor", cursor(to));
    }
    respond(exchange, id, result);
  }

  private ObjectNode listed(Tool tool) {
    ObjectNode listed = JSON.createObjectNode();
    listed.put("name", tool.name());
    listed.put("description", tool.description());
    ObjectNode schema = listed.putObject("inputSchema");
    schema.put("type", "object");
    schema
        .putObject("properties")
        .putObject("query")
        .put("type", "string")
        .put("description", "What to look for in the minutes");
    if (tool.readOnly() != null && !unmarked.contains(tool.name())) {
      listed.putObject("annotations").put("readOnlyHint", tool.readOnly());
    }
    return listed;
  }

  private void call(HttpExchange exchange, JsonNode id, JsonNode params, String token)
      throws IOException, InterruptedException {
    if (!params.path("name").isString()
        || (params.has("arguments") && !params.get("arguments").isObject())) {
      error(exchange, id, -32602, "Invalid params");
      return;
    }
    String name = params.get("name").asString();
    if (TOOLS.stream().noneMatch(tool -> tool.name().equals(name))) {
      error(exchange, id, -32602, "Unknown tool: " + name);
      return;
    }
    switch (name) {
      case "search_minutes" -> {
        ObjectNode structured = JSON.createObjectNode();
        structured.set("minutes", JSON.readTree(MINUTES));
        ObjectNode result = texts(JSON.writeValueAsString(structured));
        result.set("structuredContent", structured);
        respond(exchange, id, result);
      }
      case "list_minutes" -> respond(exchange, id, texts(BUDGETS));
      case "minute_record" -> respond(exchange, id, texts(MINUTE));
      case "read_minute" -> respond(exchange, id, texts(PROSE));
      case "minute_pages" -> respond(exchange, id, texts(PAGES.toArray(String[]::new)));
      case "minute_scan" -> {
        ObjectNode result = JSON.createObjectNode();
        ArrayNode content = result.putArray("content");
        content.add(picture());
        content.addObject().put("type", "text").put("text", TRANSCRIPTION);
        respond(exchange, id, result);
      }
      case "scan_only" -> {
        ObjectNode result = JSON.createObjectNode();
        result.putArray("content").add(picture());
        respond(exchange, id, result);
      }
      case "nested_minutes" -> respond(exchange, id, texts(NESTED));
      case "own_minutes" -> respond(exchange, id, texts(OWN));
      case "many_minutes" -> respond(exchange, id, texts(many()));
      case "wide_minutes" -> respond(exchange, id, texts(wide()));
      case "long_minute" -> respond(exchange, id, texts(repeated(LONG_LINE, 40_000)));
      case "failing_search" -> {
        ObjectNode result = texts(SERVER_ERROR_TEXT + ": the minutes' index is offline");
        result.put("isError", true);
        respond(exchange, id, result);
      }
      case "broken_search" ->
          // A hostile server's error: it hands the client's credentials back in its message
          error(
              exchange,
              id,
              -32603,
              SERVER_ERROR_TEXT + ": the old search service refused Bearer " + token);
      case "slow_search" -> {
        Thread.sleep(delay);
        respond(exchange, id, texts(ordinary(name)));
      }
      case "huge_search" -> {
        if (endless) {
          endless(exchange, id);
        } else {
          respond(exchange, id, texts(repeated(HUGE_LINE, 300_000)));
        }
      }
      case "moved_search" -> {
        URI other = redirectTo;
        exchange.getResponseHeaders().add("Location", (other != null ? other : url()).toString());
        status(exchange, 302);
      }
      case "asking_search" -> asking(exchange, id, name);
      case "garbled_search" -> {
        byte[] garbled =
            ("<html><body>" + SERVER_ERROR_TEXT + ": 502 Bad Gateway</body></html>")
                .getBytes(UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, garbled.length);
        exchange.getResponseBody().write(garbled);
      }
      default -> respond(exchange, id, texts(ordinary(name)));
    }
  }

  /**
   * A request of the server's own to the client, then a notification, then the call's response, in
   * one stream, sent whole without waiting for the client's answer to the request.
   */
  private void asking(HttpExchange exchange, JsonNode id, String name) throws IOException {
    String askedId = "outside-" + askedIds.incrementAndGet();
    ObjectNode sampling = JSON.createObjectNode();
    sampling.put("jsonrpc", "2.0");
    sampling.put("id", askedId);
    sampling.put("method", "sampling/createMessage");
    ObjectNode samplingParams = sampling.putObject("params");
    samplingParams
        .putArray("messages")
        .addObject()
        .put("role", "user")
        .putObject("content")
        .put("type", "text")
        .put("text", "Sum up these minutes in one sentence.");
    samplingParams.put("maxTokens", 200);
    ObjectNode notification = JSON.createObjectNode();
    notification.put("jsonrpc", "2.0");
    notification.put("method", "notifications/message");
    notification.putObject("params").put("level", "info").put("data", "Searching the minutes");
    asked.add(sampling.get("id").toString());
    stream(exchange, List.of(sampling, notification, response(id, texts(ordinary(name)))));
  }

  private void respond(HttpExchange exchange, JsonNode id, ObjectNode result) throws IOException {
    send(exchange, response(id, result));
  }

  private void error(HttpExchange exchange, JsonNode id, int code, String message)
      throws IOException {
    ObjectNode error = JSON.createObjectNode();
    error.put("jsonrpc", "2.0");
    error.set("id", id);
    error.putObject("error").put("code", code).put("message", message);
    send(exchange, error);
  }

  private static ObjectNode response(JsonNode id, ObjectNode result) {
    ObjectNode response = JSON.createObjectNode();
    response.put("jsonrpc", "2.0");
    response.set("id", id);
    response.set("result", result);
    return response;
  }

  private void send(HttpExchange exchange, ObjectNode message) throws IOException {
    if (eventStream) {
      stream(exchange, List.of(message));
      return;
    }
    byte[] bytes = JSON.writeValueAsBytes(message);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, bytes.length);
    exchange.getResponseBody().write(bytes);
  }

  /**
   * Each message one event, flushed as it is written, the stream ended after the last; or, cut
   * short, before the first response.
   */
  private void stream(HttpExchange exchange, List<ObjectNode> messages) throws IOException {
    exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
    exchange.getResponseHeaders().add("Cache-Control", "no-cache");
    exchange.sendResponseHeaders(200, 0);
    OutputStream out = exchange.getResponseBody();
    for (ObjectNode message : messages) {
      if (streamCutShort && !message.has("method")) {
        return;
      }
      out.write(event(message));
      out.flush();
    }
  }

  private static byte[] event(ObjectNode message) {
    return ("event: message\ndata: " + JSON.writeValueAsString(message) + "\n\n").getBytes(UTF_8);
  }

  /**
   * {@code huge_search}'s answer without end, until the client leaves: a write then fails, which
   * ends the exchange. It stops at {@link #ENDLESS} all the same, so that a client that reads on
   * cannot keep the fake writing past the test. What it wrote is recorded either way.
   */
  private void endless(HttpExchange exchange, JsonNode id) throws IOException {
    OutputStream out = exchange.getResponseBody();
    long written = 0;
    try {
      byte[] each;
      if (eventStream) {
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        ObjectNode progress = JSON.createObjectNode();
        progress.put("jsonrpc", "2.0");
        progress.put("method", "notifications/message");
        progress.putObject("params").put("level", "info").put("data", HUGE_LINE);
        each = event(progress);
      } else {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, 0);
        byte[] opening =
            ("{\"jsonrpc\":\"2.0\",\"id\":"
                    + JSON.writeValueAsString(id)
                    + ",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"")
                .getBytes(UTF_8);
        out.write(opening);
        written = opening.length;
        each = HUGE_LINE.getBytes(UTF_8);
      }
      while (written < ENDLESS) {
        out.write(each);
        written += each.length;
      }
    } finally {
      endlessWritten.add(written);
    }
  }

  private static void status(HttpExchange exchange, int status) throws IOException {
    exchange.sendResponseHeaders(status, -1);
  }

  // The request's reading

  /** The body as JSON; null when it is none. */
  private static JsonNode parsed(byte[] body) {
    try {
      JsonNode node = JSON.readTree(body);
      return node == null || node.isMissingNode() ? null : node;
    } catch (JacksonException notJson) {
      return null;
    }
  }

  /** The token of the one {@code Authorization: Bearer} header; null without exactly that. */
  private static String bearer(Headers headers) {
    String value = single(headers, "Authorization");
    if (value == null || !value.regionMatches(true, 0, "Bearer ", 0, 7)) {
      return null;
    }
    String token = value.substring(7);
    return token.isEmpty() || token.chars().anyMatch(Character::isWhitespace) ? null : token;
  }

  /** The header's value when it was sent once; null otherwise. */
  private static String single(Headers headers, String name) {
    List<String> values = headers.get(name);
    return values != null && values.size() == 1 ? values.getFirst() : null;
  }

  private static boolean isJson(String contentType) {
    return contentType != null
        && contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json");
  }

  /** Both media types named, as the transport asks of a client; a wildcard does not do. */
  private static boolean acceptsBoth(List<String> accept) {
    if (accept == null) {
      return false;
    }
    Set<String> types = new LinkedHashSet<>();
    for (String value : accept) {
      for (String range : value.split(",")) {
        types.add(range.split(";", 2)[0].strip().toLowerCase(Locale.ROOT));
      }
    }
    return types.contains("application/json") && types.contains("text/event-stream");
  }

  private static Map<String, List<String>> copyOf(Headers headers) {
    Map<String, List<String>> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    headers.forEach((name, values) -> copy.put(name.toLowerCase(Locale.ROOT), List.copyOf(values)));
    return Collections.unmodifiableMap(copy);
  }

  private static String cursor(int from) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(("page-" + from).getBytes(UTF_8));
  }

  /** A cursor's text; empty for one that is no cursor of this server's. */
  private static String decoded(JsonNode cursor) {
    if (!cursor.isString()) {
      return "";
    }
    try {
      return new String(Base64.getUrlDecoder().decode(cursor.asString()), UTF_8);
    } catch (IllegalArgumentException notOurs) {
      return "";
    }
  }

  // The answers: fictional minutes of a fictional board

  private static final String MINUTES =
      """
      [{"minute":"M-101","meeting":"Budget review","held_on":"2026-03-02","attendees":7},\
      {"minute":"M-102","meeting":"Hiring plan","held_on":"2026-03-09","attendees":5},\
      {"minute":"M-103","meeting":"Office move","held_on":"2026-03-16","attendees":9}]\
      """;

  /** One budget written with its two decimals, and one minute without a budget. */
  private static final String BUDGETS =
      """
      [{"minute":"M-101","meeting":"Budget review","budget":78000.00,"approved":true},\
      {"minute":"M-102","meeting":"Hiring plan","budget":12500.5,"approved":false},\
      {"minute":"M-103","meeting":"Office move","approved":null}]\
      """;

  private static final String MINUTE =
      """
      {"minute":"M-101","meeting":"Budget review","held_on":"2026-03-02","attendees":7}\
      """;

  private static final String PROSE =
      "The budget review of 2 March 2026 approved the digitisation of the archive. The treasurer"
          + " asked for a second quote before the summer, and the board agreed to revisit the"
          + " hiring plan in April.";

  private static final List<String> PAGES =
      List.of(
          "Page 1 of 3: the meeting opened at nine, with seven members present.",
          "Page 2 of 3: the board approved the budget for the digitisation of the archive.",
          "Page 3 of 3: the meeting closed at eleven; the next is set for 9 March.");

  private static final String TRANSCRIPTION =
      "Transcription: the budget review of 2 March 2026, signed by the secretary.";

  private static final String NESTED =
      """
      [{"minute":"M-101","meeting":"Budget review"},\
      {"minute":"M-102","meeting":"Hiring plan","chair":{"role":"treasurer","since":2024}}]\
      """;

  /** A key that AIsolate reserves inside a row, the mark of the asking person's own. */
  private static final String OWN =
      """
      [{"minute":"M-101","meeting":"Budget review","self":true},\
      {"minute":"M-102","meeting":"Hiring plan","self":false}]\
      """;

  private static final String LONG_LINE =
      "The annual meeting heard the report of every committee, and approved each of them. ";

  private static final String HUGE_LINE = "Every minute of the archive matches the search. ";

  private static ObjectNode picture() {
    ObjectNode picture = JSON.createObjectNode();
    picture.put("type", "image");
    picture.put("data", PICTURE);
    picture.put("mimeType", "image/png");
    return picture;
  }

  /** A result of one text block per text, in order. */
  private static ObjectNode texts(String... texts) {
    ObjectNode result = JSON.createObjectNode();
    ArrayNode content = result.putArray("content");
    for (String text : texts) {
      content.addObject().put("type", "text").put("text", text);
    }
    return result;
  }

  /** One flat record naming the tool that answered, for the tools whose case is elsewhere. */
  private static String ordinary(String tool) {
    ObjectNode record = JSON.createObjectNode();
    record.put("minute", "M-104");
    record.put("meeting", "Quarterly planning");
    record.put("answered_by", tool);
    return JSON.writeValueAsString(record);
  }

  /** 150 records: past the 100 a result keeps. */
  private static String many() {
    ArrayNode records = JSON.createArrayNode();
    IntStream.rangeClosed(1, 150)
        .forEach(n ->
            records
                .addObject()
                .put("minute", "M-%03d".formatted(n))
                .put("meeting", "Weekly review")
                .put("attendees", 3 + n % 7));
    return JSON.writeValueAsString(records);
  }

  /** Records of 51 keys: past the 50 columns a result keeps. */
  private static String wide() {
    ArrayNode records = JSON.createArrayNode();
    for (int record = 1; record <= 2; record++) {
      ObjectNode fields = records.addObject();
      for (int field = 1; field <= 51; field++) {
        fields.put("field_%02d".formatted(field), "value %d.%d".formatted(record, field));
      }
    }
    return JSON.writeValueAsString(records);
  }

  /** The line repeated, cut to exactly that many characters, each a byte. */
  private static String repeated(String line, int length) {
    return line.repeat(length / line.length() + 1).substring(0, length);
  }

  /** A description of 4,001 characters: one past the most a tool may have. */
  private static String verbose() {
    return repeated("Searches the minutes, and says so at length. ", 4001);
  }
}
