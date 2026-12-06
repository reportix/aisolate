package com.reportix.aisolate.airlock.infrastructure.lending;

import com.reportix.aisolate.airlock.domain.chat.Lenders;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient.ToolSpec;
import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.config.Borrowed;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * The lending entries this pod's version borrows from, asked as plain JSON-RPC over the JDK's HTTP
 * client: an exchange lists and calls addresses and secrets read a moment before, under a hard
 * budget, one request per method, with no handshake and no session (Decision 12). The answers come
 * to what Decisions 2 and 4 say, nothing more, and nothing is retried.
 *
 * <p>One of the three classes that read the person's token. It reads it, with the W3C headers of
 * the current span, on the calling thread at the start of a list or a call, as {@code
 * McpSyncToolClient} does: the requests are sent from the client's own threads, where the security
 * context is empty. The token and the lending's secret go in the headers of a request to the
 * entry's url alone, which {@link Borrowed} took only as the address its own fields give; the pod's
 * client asks no proxy and follows no redirect, so neither can send them anywhere else. They never
 * reach a log line or an exception's message: a failure is logged by its lending airlock, its
 * method and its word, and becomes one of the fixed sentences, with no cause, since what the JDK's
 * client and the JSON reader throw quotes what they were given.
 */
@Slf4j
public final class HttpLenders implements Lenders {

  /** The revision the entry speaks, as the pod's own MCP clients send it. */
  static final String PROTOCOL_VERSION = "2025-06-18";

  /**
   * The longest a connection may take to open: 3 s, the most a list is ever given. A list or a call
   * given less still ends at its own budget, which the wait for its answer and its request's
   * timeout both hold to.
   */
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

  private static final String LIST = "tools/list";
  private static final String CALL = "tools/call";

  /** The lending entry's limit, word for word: any other -32000 is a failure, never the limit. */
  private static final Pattern LIMIT_REACHED =
      Pattern.compile("Tool call limit reached: [0-9]{1,6} calls per minute");

  private static final Listing NOT_LENT = new Listing.NotLent();
  private static final Listing UNREACHABLE = new Listing.Unreachable();
  private static final Listing FAILED = new Listing.Failed();

  private final HttpClient http;
  private final JsonMapper json;
  private final String lendingDir;
  private final AtomicLong ids = new AtomicLong();

  /**
   * @param http the pod's one client, {@link #podClient()}; a test's has a stub as its proxy
   * @param lendingDir where the controller mounts borrowed.json; blank on a pod started by hand,
   *     which borrows nothing
   */
  public HttpLenders(HttpClient http, JsonMapper json, String lendingDir) {
    this.http = http;
    this.json = json;
    this.lendingDir = lendingDir;
  }

  /**
   * The pod's client of the lending entries: HTTP/1.1, as the entry serves it, so no upgrade is
   * asked; no proxy, explicitly, since a client built without one uses the JVM's default selector,
   * which a proxy property would point elsewhere; no redirect followed.
   */
  public static HttpClient podClient() {
    return HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .proxy(HttpClient.Builder.NO_PROXY)
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(CONNECT_TIMEOUT)
        .build();
  }

  @Override
  public Borrowed borrowed() {
    return Borrowed.read(lendingDir);
  }

  @Override
  public Map<String, Listing> list(
      List<Borrowed.Entry> lendings, String borrowingVersion, Duration budget) {
    Asking asking = asking(borrowingVersion);
    long deadline = System.nanoTime() + budget.toNanos();
    Map<String, Sent> sent = new LinkedHashMap<>();
    for (Borrowed.Entry lending : lendings) {
      // No time left: no answer can come, so the token is not sent for none
      sent.put(
          lending.airlock(),
          budget.isPositive() ? send(asking, lending, LIST, Map.of(), budget) : null);
    }
    awaitUntil(deadline, sent.values());
    Map<String, Listing> listings = new LinkedHashMap<>();
    sent.forEach((airlock, request) -> {
      Listing listing = listingOf(request);
      if (!(listing instanceof Listing.Listed)) {
        log.warn("{} of the lending airlock {} ended {}", LIST, airlock, wordOf(listing));
      }
      listings.put(airlock, listing);
    });
    return Collections.unmodifiableMap(listings);
  }

  @Override
  public String call(
      Borrowed.Entry lending,
      String tool,
      Map<String, Object> arguments,
      String borrowingVersion,
      Duration timeout) {
    Asking asking = asking(borrowingVersion);
    if (!timeout.isPositive()) {
      throw failure(
          lending,
          ToolCallFailedException.LENDER_UNREACHABLE_SENTENCE,
          ToolCallFailedException.LENDER_UNREACHABLE);
    }
    long deadline = System.nanoTime() + timeout.toNanos();
    // No _meta: the lending pod pins its own version, and nothing of this one's goes there
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("name", tool);
    params.put("arguments", arguments);
    Sent sent = send(asking, lending, CALL, params, timeout);
    awaitUntil(deadline, List.of(sent));
    HttpResponse<String> response = answered(sent);
    if (response == null) {
      throw failure(
          lending,
          ToolCallFailedException.LENDER_UNREACHABLE_SENTENCE,
          ToolCallFailedException.LENDER_UNREACHABLE);
    }
    return textOf(lending, response, sent.id());
  }

  /** Decision 2: what a list's answer comes to. */
  private Listing listingOf(Sent sent) {
    HttpResponse<String> response = answered(sent);
    if (response == null) {
      return UNREACHABLE;
    }
    if (response.statusCode() == 404) {
      return NOT_LENT;
    }
    if (response.statusCode() != 200) {
      return FAILED;
    }
    JsonNode tools;
    try {
      tools = messageOf(response, sent.id()).path("result").path("tools");
    } catch (JacksonException unreadable) {
      return FAILED;
    }
    if (!tools.isArray()) {
      return FAILED;
    }
    List<ToolSpec> specs = new ArrayList<>();
    for (JsonNode tool : tools) {
      JsonNode name = tool.path("name");
      // A tool with no name could be offered under none: the list is no list of tools
      if (!name.isString()) {
        return FAILED;
      }
      JsonNode description = tool.path("description");
      JsonNode schema = tool.path("inputSchema");
      specs.add(
          new ToolSpec(
              name.stringValue(),
              description.isString() ? description.stringValue() : "",
              schema.isMissingNode() || schema.isNull() ? "{}" : json.writeValueAsString(schema)));
    }
    return new Listing.Listed(specs);
  }

  /** Decision 4: the text a call's answer returns, or the failure it is. */
  private String textOf(Borrowed.Entry lending, HttpResponse<String> response, long id) {
    if (response.statusCode() == 404) {
      throw failure(
          lending, ToolCallFailedException.NO_LONGER_LENT, ToolCallFailedException.NOT_LENT);
    }
    if (response.statusCode() != 200) {
      throw failure(lending, ToolCallFailedException.LENDER_FAILED, ToolCallFailedException.FAILED);
    }
    JsonNode message;
    try {
      message = messageOf(response, id);
    } catch (JacksonException unreadable) {
      throw failure(lending, ToolCallFailedException.LENDER_FAILED, ToolCallFailedException.FAILED);
    }
    JsonNode result = message.path("result");
    if (result.isObject()) {
      String text = firstTextOf(result);
      JsonNode isError = result.path("isError");
      if (isError.isBoolean() && isError.booleanValue()) {
        // Its text alone: the entry passes no _meta on a lent call, so no data source either
        throw failure(lending, text, ToolCallFailedException.FAILED);
      }
      return text;
    }
    JsonNode error = message.path("error");
    if (hasCode(error, -32602)) {
      throw failure(
          lending, ToolCallFailedException.NO_LONGER_LENT, ToolCallFailedException.NOT_LENT);
    }
    JsonNode limit = error.path("message");
    if (hasCode(error, -32000)
        && limit.isString()
        && LIMIT_REACHED.matcher(limit.stringValue()).matches()) {
      throw failure(lending, limit.stringValue(), ToolCallFailedException.LIMIT);
    }
    throw failure(lending, ToolCallFailedException.LENDER_FAILED, ToolCallFailedException.FAILED);
  }

  /**
   * The JSON-RPC message answering request {@code id}: the body, or in an event stream the first
   * {@code data:} line holding that id, as the Python pod's {@code mcp_client} reads one; a missing
   * node when the stream holds none.
   *
   * @throws JacksonException the body, or a data line, is no JSON; never logged, since it quotes
   *     what it read
   */
  private JsonNode messageOf(HttpResponse<String> response, long id) {
    String type = response.headers().firstValue("Content-Type").orElse("");
    if (!type.startsWith("text/event-stream")) {
      return json.readTree(response.body());
    }
    for (String line : response.body().lines().toList()) {
      if (line.startsWith("data:")) {
        JsonNode message = json.readTree(line.substring("data:".length()));
        JsonNode messageId = message.path("id");
        if (messageId.isIntegralNumber()
            && messageId.canConvertToLong()
            && messageId.longValue() == id) {
          return message;
        }
      }
    }
    return MissingNode.getInstance();
  }

  /** The result's first text content; empty when it has none. */
  private static String firstTextOf(JsonNode result) {
    JsonNode content = result.path("content");
    if (!content.isArray()) {
      return "";
    }
    for (JsonNode item : content) {
      JsonNode type = item.path("type");
      if (type.isString() && "text".equals(type.stringValue())) {
        JsonNode text = item.path("text");
        return text.isString() ? text.stringValue() : "";
      }
    }
    return "";
  }

  private static boolean hasCode(JsonNode error, long code) {
    JsonNode given = error.path("code");
    return given.isIntegralNumber() && given.canConvertToLong() && given.longValue() == code;
  }

  /**
   * One request, sent at once from the client's threads with the headers of Decision 4 and nothing
   * else: the body written from a map, its id the next of this client's.
   */
  private Sent send(
      Asking asking,
      Borrowed.Entry lending,
      String method,
      Map<String, Object> params,
      Duration timeout) {
    long id = ids.incrementAndGet();
    Map<String, Object> message = new LinkedHashMap<>();
    message.put("jsonrpc", "2.0");
    message.put("id", id);
    message.put("method", method);
    message.put("params", params);
    String body = json.writeValueAsString(message);
    HttpRequest request;
    try {
      HttpRequest.Builder builder =
          HttpRequest.newBuilder(URI.create(lending.url()))
              .timeout(timeout)
              .header("Authorization", "Bearer " + asking.token())
              .header(LendingGate.SECRET_HEADER, lending.secret())
              .header(LendingGate.VERSION_HEADER, asking.borrowingVersion())
              .header("Content-Type", "application/json")
              .header("Accept", "application/json, text/event-stream")
              .header("MCP-Protocol-Version", PROTOCOL_VERSION)
              // A String, as the pod's MCP client sends one: a lone surrogate, which UTF-8 cannot
              // hold, goes as ?
              .POST(HttpRequest.BodyPublishers.ofString(body));
      asking.trace().forEach(builder::header);
      request = builder.build();
    } catch (IllegalArgumentException refused) {
      // No cause: the JDK's client quotes the value it refuses, the token's or the secret's
      throw new IllegalStateException("a request to a lending entry holds a value no header can");
    }
    return new Sent(id, http.sendAsync(request, HttpResponse.BodyHandlers.ofString()));
  }

  /**
   * Waits for every request together, until the deadline at most. One that failed or is still
   * running is read as no answer by {@link #answered}.
   */
  private static void awaitUntil(long deadline, Iterable<Sent> sent) {
    List<CompletableFuture<HttpResponse<String>>> responses = new ArrayList<>();
    sent.forEach(request -> {
      if (request != null) {
        responses.add(request.response());
      }
    });
    try {
      CompletableFuture.allOf(responses.toArray(CompletableFuture[]::new))
          .get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
    } catch (TimeoutException | ExecutionException ended) {
      // Each request is read on its own: the budget ended, or every one is done and one failed
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * The answer of a request, or null when there is none by now: one never sent, one that failed (a
   * refused connection, a name that does not resolve, its own timeout), and one still running,
   * which is cancelled here, so it ends now and not when its timeout does.
   */
  private static HttpResponse<String> answered(Sent sent) {
    if (sent == null) {
      return null;
    }
    CompletableFuture<HttpResponse<String>> response = sent.response();
    if (response.state() == Future.State.RUNNING && response.cancel(true)) {
      return null;
    }
    return response.state() == Future.State.SUCCESS ? response.resultNow() : null;
  }

  /** A failed call: logged by its lending airlock, its method and its word alone. */
  private static ToolCallFailedException failure(
      Borrowed.Entry lending, String sentence, String word) {
    log.warn("{} of the lending airlock {} ended {}", CALL, lending.airlock(), word);
    return ToolCallFailedException.borrowed(sentence, word);
  }

  private static String wordOf(Listing listing) {
    return switch (listing) {
      case Listing.Listed listed -> "listed";
      case Listing.NotLent notLent -> ToolCallFailedException.NOT_LENT;
      case Listing.Unreachable unreachable -> ToolCallFailedException.LENDER_UNREACHABLE;
      case Listing.Failed failed -> ToolCallFailedException.FAILED;
    };
  }

  /**
   * What every request of one list or one call carries, read on the calling thread before any is
   * sent: no user there, and nothing is.
   */
  private static Asking asking(String borrowingVersion) {
    return new Asking(currentUserToken(), currentTrace(), borrowingVersion);
  }

  /**
   * The token of the request running on this thread. Nothing there means a list or a call from a
   * thread that is not the request's, a programming error, not a lender's failure.
   */
  private static String currentUserToken() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
      return jwt.getTokenValue();
    }
    throw new IllegalStateException(
        "a request to a lending entry without an authenticated user on this thread");
  }

  /**
   * {@code traceparent}, and {@code tracestate} when there is one, of the current span; never the
   * baggage, which another propagator writes.
   */
  private static Map<String, String> currentTrace() {
    Map<String, String> headers = new HashMap<>();
    W3CTraceContextPropagator.getInstance()
        .inject(Context.current(), headers, (carrier, key, value) -> carrier.put(key, value));
    return headers;
  }

  /** The person's token, the version that borrows and the trace, for one list or one call. */
  private record Asking(String token, Map<String, String> trace, String borrowingVersion) {
    /** Without the token: a record prints every component. */
    @Override
    public String toString() {
      return "Asking[borrowingVersion=" + borrowingVersion + ", trace=" + trace + "]";
    }
  }

  /** One request sent: its JSON-RPC id and its answer to come. */
  private record Sent(long id, CompletableFuture<HttpResponse<String>> response) {}
}
