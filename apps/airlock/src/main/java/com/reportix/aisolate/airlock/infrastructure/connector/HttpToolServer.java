package com.reportix.aisolate.airlock.infrastructure.connector;

import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
import com.reportix.aisolate.airlock.domain.connector.Grant;
import com.reportix.aisolate.airlock.domain.connector.Session;
import com.reportix.aisolate.airlock.domain.connector.ToolServer;
import com.reportix.aisolate.airlock.infrastructure.http.CappedBody;
import com.reportix.aisolate.airlock.infrastructure.http.ServerSentEvents;
import com.reportix.aisolate.airlock.infrastructure.http.TooLarge;
import com.reportix.aisolate.airlock.infrastructure.http.Watchdog;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The connector's requests to its outside tool server (design section 5.4; Decisions 8 to 12): MCP
 * 2025-06-18 over streamable HTTP, through the pod's one client, always as the person.
 *
 * <p>What goes is the grant's token as a bearer, the protocol's headers and the current span's
 * {@code traceparent}, and nothing of AIsolate's; to the configured address alone, since the client
 * follows no redirect; once, since nothing is retried. What comes back is bounded: one deadline for
 * a list or a call, its handshake and every page included, which the wait for each answer and the
 * watchdog of a stream both hold to; a JSON answer read to {@code maxAnswerBytes} and no further, a
 * stream counted to the same bound. Neither the token, nor the session id, nor anything the server
 * wrote reaches a log line or an exception's message: a failure is logged once, by its method and
 * its word, with no cause, since what the JDK's client and the JSON reader throw quotes what they
 * were given.
 */
@Slf4j
public final class HttpToolServer implements ToolServer {

  /** The revision the connector speaks, and the only one it takes (Decision 9). */
  static final String PROTOCOL_VERSION = "2025-06-18";

  private static final String ACCEPT = "application/json, text/event-stream";

  private static final String INITIALIZE = "initialize";
  private static final String INITIALIZED = "notifications/initialized";
  private static final String LIST = "tools/list";
  private static final String CALL = "tools/call";

  /** The connector's answer to a request of the server's: never logged, so named for no method. */
  private static final String REPLY = "reply";

  /**
   * A session id as the protocol allows one: visible ASCII alone. Any other could not go back in a
   * header as it was given.
   */
  private static final Pattern SESSION_ID = Pattern.compile("[\\x21-\\x7E]+");

  /**
   * How long a list and a call may take, from the first byte sent to the last read (design section
   * 5.4): a list's covers its handshake when one is needed and every page, a call's its handshake
   * too.
   */
  public record Limits(Duration list, Duration call) {

    public static final Limits FIXED = new Limits(Duration.ofMillis(1500), Duration.ofSeconds(15));

    public Limits {
      if (!list.isPositive() || !call.isPositive()) {
        throw new IllegalArgumentException("a tool server's limits are positive");
      }
    }
  }

  private final HttpClient http;
  private final URI endpoint;
  private final long maxAnswerBytes;
  private final Limits limits;
  private final JsonMapper json;
  private final AtomicLong ids = new AtomicLong();

  /** Whether a list was cut already: the pod warns once (Decision 10). */
  private final AtomicBoolean warnedOfACut = new AtomicBoolean();

  /**
   * @param http the pod's one client, {@link ConnectorHttp#client()}: one that follows no redirect
   * @param endpoint the tool server's address, which its token goes to alone
   * @param maxAnswerBytes {@code platform.connectors.maxAnswerBytes}: the most an answer may hold
   * @param limits {@link Limits#FIXED} in a pod
   * @param json the pod's mapper
   */
  public HttpToolServer(
      HttpClient http, URI endpoint, long maxAnswerBytes, Limits limits, JsonMapper json) {
    if (http.followRedirects() != HttpClient.Redirect.NEVER) {
      // A Location would take the person's exchanged token to an address the airlock never named
      throw new IllegalArgumentException("a tool server's client follows no redirect");
    }
    String scheme = endpoint.getScheme();
    if (!endpoint.isAbsolute()
        || endpoint.getHost() == null
        || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
      throw new IllegalArgumentException(
          "a tool server's address is an absolute http or https URI");
    }
    if (maxAnswerBytes < 1) {
      throw new IllegalArgumentException("a tool server's answer may hold at least one byte");
    }
    this.http = http;
    this.endpoint = endpoint;
    this.maxAnswerBytes = maxAnswerBytes;
    this.limits = Objects.requireNonNull(limits);
    // Numbers as the server wrote them, whatever the pod's mapper does with them: a tool's
    // description hash and a row's values are of what it sent
    this.json =
        json.rebuild()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();
  }

  @Override
  public Listing list(Grant grant) {
    Asking asking = asking(grant, limits.list());
    try {
      Session session = handshaken(asking);
      List<ListedTool> tools = new ArrayList<>();
      Set<String> followed = new HashSet<>();
      String cursor = null;
      for (int pages = 1; ; pages++) {
        JsonNode next = page(asking, session, cursor, tools);
        if (next.isMissingNode() || next.isNull()) {
          return new Listed(tools, pages, false);
        }
        if (!next.isString()) {
          throw new Failure(LIST, ConnectorError.SERVER_FAILED);
        }
        cursor = next.stringValue();
        // Past the tenth page, or back to a page already read: what was read is what is offered
        if (pages == MAX_PAGES || !followed.add(cursor)) {
          warnOfACut();
          return new Listed(tools, pages, true);
        }
      }
    } catch (Failure failure) {
      return new ListFailed(logged(failure));
    }
  }

  @Override
  public Called call(Grant grant, String tool, Map<String, Object> arguments) {
    Asking asking = asking(grant, limits.call());
    try {
      Session session = handshaken(asking);
      // The name and the arguments alone: no _meta, so the marks AIsolate's own servers read stay
      // inside AIsolate
      Map<String, Object> params = new LinkedHashMap<>();
      params.put("name", tool);
      params.put("arguments", Objects.requireNonNull(arguments));
      JsonNode message = respond(CALL, asking, session, params).message();
      if (message.has("error")) {
        throw new Failure(CALL, ConnectorError.SERVER_ERROR);
      }
      JsonNode result = message.get("result");
      if (!result.isObject()) {
        throw new Failure(CALL, ConnectorError.UNREADABLE);
      }
      return new Answered(result);
    } catch (Failure failure) {
      return new CallFailed(logged(failure));
    }
  }

  /**
   * The handshake made with this grant's token, made now when none was (Decision 9): {@code
   * initialize}, then {@code notifications/initialized}, which must be answered 2xx. Only then is
   * its outcome kept with the token, so a handshake that failed is made again by the next request.
   */
  private Session handshaken(Asking asking) throws Failure {
    Session held = asking.grant().session();
    if (held != null) {
      return held;
    }
    Map<String, Object> client = new LinkedHashMap<>();
    client.put("name", "aisolate-connector");
    client.put("version", "1");
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("protocolVersion", PROTOCOL_VERSION);
    // Tools only: the connector announces no capability of its own
    params.put("capabilities", Map.of());
    params.put("clientInfo", client);
    Answer initialized;
    try {
      initialized = respond(INITIALIZE, asking, null, params);
    } catch (Failure failure) {
      throw failure.asTheHandshakeCountsIt();
    }
    JsonNode version = initialized.message().path("result").path("protocolVersion");
    if (!version.isString() || !PROTOCOL_VERSION.equals(version.stringValue())) {
      // An error, no result, or another revision: the connector speaks this one alone
      throw new Failure(INITIALIZE, ConnectorError.SERVER_FAILED);
    }
    Session session = sessionOf(initialized.headers());
    Map<String, Object> notification = new LinkedHashMap<>();
    notification.put("jsonrpc", "2.0");
    notification.put("method", INITIALIZED);
    HttpResponse<Body> notified =
        send(asking, INITIALIZED, session, notification, HttpToolServer::unread);
    if (notified.statusCode() / 100 != 2) {
      throw new Failure(INITIALIZED, ConnectorError.SERVER_FAILED);
    }
    asking.grant().session(session);
    return session;
  }

  /** The session {@code initialize} gave; {@link Session#NONE} when it gave none. */
  private static Session sessionOf(HttpHeaders headers) throws Failure {
    List<String> given = headers.allValues("Mcp-Session-Id");
    if (given.isEmpty()) {
      return Session.NONE;
    }
    if (given.size() > 1 || !SESSION_ID.matcher(given.getFirst()).matches()) {
      throw new Failure(INITIALIZE, ConnectorError.SERVER_FAILED);
    }
    return new Session(given.getFirst());
  }

  /**
   * One page of the list, its tools added to those read: its {@code nextCursor}, missing when it
   * has none. Any answer that is no list of the protocol fails the list (Decision 12).
   */
  private JsonNode page(Asking asking, Session session, String cursor, List<ListedTool> tools)
      throws Failure {
    JsonNode message;
    try {
      message =
          respond(LIST, asking, session, cursor == null ? null : Map.of("cursor", cursor))
              .message();
    } catch (Failure failure) {
      throw failure.asTheHandshakeCountsIt();
    }
    JsonNode result = message.path("result");
    JsonNode listed = result.path("tools");
    if (!result.isObject() || !listed.isArray()) {
      throw new Failure(LIST, ConnectorError.SERVER_FAILED);
    }
    for (JsonNode tool : listed) {
      if (!tool.isObject()) {
        throw new Failure(LIST, ConnectorError.SERVER_FAILED);
      }
      JsonNode name = tool.get("name");
      tools.add(
          new ListedTool(
              name != null && name.isString() ? name.stringValue() : null,
              tool.get("description"),
              tool.get("inputSchema"),
              tool.get("annotations")));
    }
    return result.path("nextCursor");
  }

  /**
   * One request and its response: the JSON-RPC response to it, as JSON or as the event of a stream
   * that carries it, with the headers it came with.
   *
   * @param params null for none
   */
  private Answer respond(String method, Asking asking, Session session, Map<String, Object> params)
      throws Failure {
    long id = ids.incrementAndGet();
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("jsonrpc", "2.0");
    request.put("id", id);
    request.put("method", method);
    if (params != null) {
      request.put("params", params);
    }
    HttpResponse<Body> response = send(asking, method, session, request, this::answers);
    int status = response.statusCode();
    if (status != 200) {
      if (status == 404 && session != null && session.id() != null) {
        // The server forgot the session: this request is not sent again, the next one makes a
        // new handshake
        asking.grant().forgetSession();
      }
      throw new Failure(method, ConnectorError.SERVER_FAILED);
    }
    JsonNode message =
        switch (response.body()) {
          case Body.Json whole -> fromJson(method, id, whole.bytes());
          case Body.Stream stream -> fromStream(method, id, stream.in(), asking, session);
          case Body.Unread unread -> throw new Failure(method, ConnectorError.UNREADABLE);
        };
    return new Answer(message, response.headers());
  }

  /** The body read whole, which must be the response to request {@code id}. */
  private JsonNode fromJson(String method, long id, byte[] body) throws Failure {
    if (body == null) {
      throw new Failure(method, ConnectorError.TOO_LARGE);
    }
    JsonNode message = parsed(body);
    if (message == null || !isResponseTo(message, id)) {
      throw new Failure(method, ConnectorError.UNREADABLE);
    }
    return message;
  }

  /**
   * The stream read event by event until the response to request {@code id} (Decision 11): a
   * request of the server's on the way is refused, a notification ignored. Its bytes are counted to
   * the bound, and a watchdog closes it at the deadline, since no timeout of the client's bounds a
   * body once the headers came. It is closed once the response came, so the server stops.
   */
  private JsonNode fromStream(
      String method, long id, InputStream body, Asking asking, Session session) throws Failure {
    Watchdog watchdog = new Watchdog(asking.left(), asking.at(), () -> close(body));
    try {
      ServerSentEvents events =
          new ServerSentEvents(new Bounded(body, maxAnswerBytes), maxAnswerBytes);
      while (true) {
        String data = events.next(() -> {});
        if (data == null) {
          // A stream the watchdog closed may read as one that ended
          throw new Failure(
              method,
              watchdog.fired() ? ConnectorError.SERVER_UNREACHABLE : ConnectorError.UNREADABLE);
        }
        if (data.isEmpty()) {
          // An event of no data, as a server may send to open its stream: no message
          continue;
        }
        JsonNode message = parsed(data.getBytes(StandardCharsets.UTF_8));
        if (message == null || !message.isObject()) {
          throw new Failure(method, ConnectorError.UNREADABLE);
        }
        if (message.has("method")) {
          JsonNode asked = message.get("id");
          if (asked != null && (asked.isString() || asked.isIntegralNumber())) {
            refuse(asked, asking, session);
          }
          continue;
        }
        if (isResponseTo(message, id)) {
          return message;
        }
      }
    } catch (TooLarge tooLarge) {
      throw new Failure(method, ConnectorError.TOO_LARGE);
    } catch (IOException broken) {
      throw new Failure(
          method, watchdog.fired() ? ConnectorError.SERVER_UNREACHABLE : ConnectorError.UNREADABLE);
    } finally {
      // The watchdog first, so that it never closes what is closed anyway
      watchdog.close();
      close(body);
    }
  }

  /**
   * Answers a request of the server's own (sampling, roots, elicitation) with the protocol's error
   * for an unknown method, since the connector announces no capability (design section 5.4): posted
   * to the same address with the same headers, and not waited for.
   */
  private void refuse(JsonNode asked, Asking asking, Session session) {
    Map<String, Object> error = new LinkedHashMap<>();
    error.put("code", -32601);
    error.put("message", "Method not found");
    Map<String, Object> reply = new LinkedHashMap<>();
    reply.put("jsonrpc", "2.0");
    reply.put("id", asked);
    reply.put("error", error);
    Duration left = asking.left();
    if (!left.isPositive()) {
      return;
    }
    try {
      http.sendAsync(
          request(asking, REPLY, session, json.writeValueAsString(reply), left),
          HttpToolServer::unread);
    } catch (Failure | IllegalArgumentException | IllegalStateException unsent) {
      // Not waited for, so not failed: the call goes on to its own response
    }
  }

  /**
   * Sends one request and waits for its answer until the deadline and no longer: its headers, and
   * its whole body when the handler reads one whole.
   */
  private HttpResponse<Body> send(
      Asking asking,
      String method,
      Session session,
      Map<String, Object> message,
      HttpResponse.BodyHandler<Body> handler)
      throws Failure {
    Duration left = asking.left();
    if (!left.isPositive()) {
      throw new Failure(method, ConnectorError.SERVER_UNREACHABLE);
    }
    HttpRequest request = request(asking, method, session, json.writeValueAsString(message), left);
    CompletableFuture<HttpResponse<Body>> pending;
    try {
      pending = http.sendAsync(request, handler);
    } catch (IllegalArgumentException | IllegalStateException unsent) {
      // A client already shut down with the pod
      throw new Failure(method, ConnectorError.SERVER_UNREACHABLE);
    }
    try {
      return pending.get(Math.max(0, asking.left().toNanos()), TimeUnit.NANOSECONDS);
    } catch (TimeoutException late) {
      abandon(pending);
      throw new Failure(method, ConnectorError.SERVER_UNREACHABLE);
    } catch (ExecutionException failed) {
      // No connection, the request's own timeout, a body that broke off: what failed is not kept,
      // since the JDK's client quotes what it was given
      throw new Failure(method, ConnectorError.SERVER_UNREACHABLE);
    } catch (InterruptedException interrupted) {
      abandon(pending);
      Thread.currentThread().interrupt();
      throw new Failure(method, ConnectorError.SERVER_UNREACHABLE);
    }
  }

  /**
   * The request with the headers of design section 5.4 and nothing else: the grant's token, the
   * protocol's (its version after the handshake, the session the server gave) and the trace's ids.
   */
  private HttpRequest request(
      Asking asking, String method, Session session, String body, Duration timeout) throws Failure {
    try {
      HttpRequest.Builder request =
          HttpRequest.newBuilder(endpoint)
              .timeout(timeout)
              .header("Authorization", "Bearer " + asking.grant().token())
              .header("Content-Type", "application/json")
              .header("Accept", ACCEPT)
              // A String, as HttpLenders sends one: a lone surrogate, which UTF-8 cannot hold,
              // goes as ?
              .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
      if (!INITIALIZE.equals(method)) {
        request.header("MCP-Protocol-Version", PROTOCOL_VERSION);
      }
      if (session != null && session.id() != null) {
        request.header("Mcp-Session-Id", session.id());
      }
      if (asking.traceparent() != null) {
        request.header("traceparent", asking.traceparent());
      }
      return request.build();
    } catch (IllegalArgumentException refused) {
      // No cause: the JDK's client quotes the value it refuses, the token's or the session's
      throw new Failure(method, ConnectorError.SERVER_FAILED);
    }
  }

  /**
   * A 200's body as its type says: JSON read whole to the bound, a stream handed over to be read as
   * it comes. Any other's is not read.
   */
  private BodySubscriber<Body> answers(HttpResponse.ResponseInfo info) {
    if (info.statusCode() == 200) {
      String type =
          info.headers()
              .firstValue("Content-Type")
              .orElse("")
              .split(";", 2)[0]
              .strip()
              .toLowerCase(Locale.ROOT);
      if (type.equals("application/json")) {
        return BodySubscribers.mapping(new CappedBody(maxAnswerBytes), Body.Json::new);
      }
      if (type.equals("text/event-stream")) {
        return BodySubscribers.mapping(BodySubscribers.ofInputStream(), Body.Stream::new);
      }
    }
    return unread(info);
  }

  /**
   * A body not read: its first byte closes the connection, so a server that answers without end
   * costs nothing.
   */
  private static BodySubscriber<Body> unread(HttpResponse.ResponseInfo info) {
    return BodySubscribers.mapping(new CappedBody(0), nothing -> Body.UNREAD);
  }

  /** The text as JSON, numbers as written; null when it is none. */
  private JsonNode parsed(byte[] text) {
    try {
      return json.readTree(text);
    } catch (JacksonException notJson) {
      return null;
    }
  }

  /** A JSON-RPC 2.0 response to request {@code id}: its id, and a result or an error, not both. */
  private static boolean isResponseTo(JsonNode message, long id) {
    JsonNode version = message.path("jsonrpc");
    JsonNode answered = message.path("id");
    return message.isObject()
        && version.isString()
        && "2.0".equals(version.stringValue())
        && answered.isIntegralNumber()
        && answered.canConvertToLong()
        && answered.longValue() == id
        && message.has("result") != message.has("error");
  }

  /** Warns of a cut list once a pod: it says the server lists more than the connector reads. */
  private void warnOfACut() {
    if (warnedOfACut.compareAndSet(false, true)) {
      log.warn(
          "the tool server's tools/list goes past {} pages, or repeats a cursor: the tools past"
              + " the pages read are not offered",
          MAX_PAGES);
    }
  }

  /** The failure's word, logged once by its method and its word alone. */
  private static ConnectorError logged(Failure failure) {
    log.warn("the tool server's {} ended {}", failure.method, failure.error.json());
    return failure.error;
  }

  /**
   * A request no longer waited for. Cancelling does nothing to a response that came as the wait
   * ended, so a stream it opened is closed too, which stops the server.
   */
  private static void abandon(CompletableFuture<HttpResponse<Body>> pending) {
    pending.cancel(true);
    pending.thenAccept(response -> {
      if (response.body() instanceof Body.Stream stream) {
        close(stream.in());
      }
    });
  }

  /** Closes a stream's body, from the watchdog's thread or the reader's. */
  private static void close(InputStream body) {
    try {
      body.close();
    } catch (IOException ignored) {
      // Nothing more is read from it either way
    }
  }

  /**
   * The current span's {@code traceparent}, which holds ids alone; null when there is none. Its
   * {@code tracestate} is dropped, and no baggage is read: they may hold values of AIsolate's own
   * (Decision 19).
   */
  private static String traceparent() {
    Map<String, String> headers = new HashMap<>();
    W3CTraceContextPropagator.getInstance()
        .inject(Context.current(), headers, (carrier, key, value) -> carrier.put(key, value));
    return headers.get("traceparent");
  }

  /**
   * What every request of one list or one call carries, the trace read on the calling thread before
   * any is sent, and the deadline they all hold to, by {@link System#nanoTime()}.
   */
  private static Asking asking(Grant grant, Duration limit) {
    return new Asking(grant, System.nanoTime() + limit.toNanos(), traceparent());
  }

  private record Asking(Grant grant, long deadline, String traceparent) {

    Duration left() {
      return Duration.ofNanos(deadline - System.nanoTime());
    }

    /** The deadline as an instant, as the watchdog takes it. */
    Instant at() {
      return Instant.now().plus(left());
    }
  }

  /** A response to one request, and the headers it came with. */
  private record Answer(JsonNode message, HttpHeaders headers) {

    /** Without the message, which is the server's text, nor the headers, which hold its session. */
    @Override
    public String toString() {
      return "Answer[]";
    }
  }

  /** What a response brought, read as its status and its type say. */
  private sealed interface Body {

    Body UNREAD = new Unread();

    /** A JSON body read whole; null when it went past the bound. */
    record Json(byte[] bytes) implements Body {}

    /** A stream, read as it comes. */
    record Stream(InputStream in) implements Body {}

    /** A body not read: a status other than 200, or a type neither JSON nor a stream. */
    record Unread() implements Body {}
  }

  /**
   * A stream's bytes counted to the bound, past which it is too large: {@link ServerSentEvents}
   * bounds one event, this the whole, so that a server that streams without end costs no more.
   */
  private static final class Bounded extends FilterInputStream {

    private final long limit;
    private long read;

    Bounded(InputStream in, long limit) {
      super(in);
      this.limit = limit;
    }

    @Override
    public int read() throws IOException {
      int read = super.read();
      if (read >= 0) {
        counted(1);
      }
      return read;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int read = super.read(buffer, offset, length);
      if (read > 0) {
        counted(read);
      }
      return read;
    }

    @Override
    public long skip(long n) throws IOException {
      long skipped = super.skip(n);
      if (skipped > 0) {
        counted(skipped);
      }
      return skipped;
    }

    private void counted(long bytes) throws TooLarge {
      read += bytes;
      if (read > limit) {
        throw new TooLarge();
      }
    }
  }

  /**
   * A request that failed: the method at fault and the word. No message, no cause and no stack:
   * nothing of the server's, and it never leaves this class.
   */
  private static final class Failure extends Exception {

    private final String method;
    private final ConnectorError error;

    Failure(String method, ConnectorError error) {
      super(null, null, false, false);
      this.method = method;
      this.error = error;
    }

    /**
     * As the handshake and a list count it (Decision 12): no answer in time is the server out of
     * reach, any other failure the server's.
     */
    Failure asTheHandshakeCountsIt() {
      return error == ConnectorError.SERVER_UNREACHABLE || error == ConnectorError.SERVER_FAILED
          ? this
          : new Failure(method, ConnectorError.SERVER_FAILED);
    }
  }
}
