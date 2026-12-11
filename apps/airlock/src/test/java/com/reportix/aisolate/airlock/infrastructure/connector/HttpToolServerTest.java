package com.reportix.aisolate.airlock.infrastructure.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
import com.reportix.aisolate.airlock.domain.connector.Grant;
import com.reportix.aisolate.airlock.domain.connector.Session;
import com.reportix.aisolate.airlock.domain.connector.ToolServer;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.Answered;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.CallFailed;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.Called;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.ListFailed;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.Listed;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.ListedTool;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.Listing;
import com.reportix.aisolate.airlock.infrastructure.connector.HttpToolServer.Limits;
import com.reportix.aisolate.airlock.support.OutsideToolServer;
import com.reportix.aisolate.airlock.support.OutsideToolServer.Received;
import com.reportix.aisolate.airlock.support.OutsideToolServer.TokenCheck;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The connector's requests to its tool server (design section 5.4; Decisions 9 to 12), against the
 * fake outside server, which is strict where a lenient one would let a broken client pass: what
 * goes to the server and nothing else, to its address alone, the handshake and its session, the
 * answers as JSON or as a stream, the limits of time and size, and the pages.
 *
 * <p>The grants' tokens are the tests' own, which the fake takes from any bearer; still no
 * assertion could show one, nor a session id, should it fail.
 */
@ExtendWith(OutputCaptureExtension.class)
class HttpToolServerTest {

  /** The mapper a pod hands it: Jackson's defaults, which read decimals as doubles. */
  private static final JsonMapper POD_JSON = JsonMapper.builder().build();

  /** Numbers as written, so that {@code 1.50} is told from {@code 1.5}. */
  private static final JsonMapper EXACT =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  /** Short limits, for the tests that wait for one. */
  private static final Limits SHORT = new Limits(Duration.ofMillis(300), Duration.ofMillis(600));

  /** {@code platform.connectors.maxAnswerBytes}' default. */
  private static final long DEFAULT_BOUND = 262_144;

  /** A small bound, which {@code huge_search} passes. */
  private static final long SMALL_BOUND = 65_536;

  /**
   * Far less than all an endless answer writes: what a client reads to its bound, plus what
   * loopback's socket buffers hold, which is a few MiB.
   */
  private static final long FAR_LESS_THAN_ALL = OutsideToolServer.ENDLESS / 4;

  /** What a loaded CI runner may take past a limit before the test calls it late. */
  private static final Duration MARGIN = Duration.ofSeconds(1);

  /**
   * How much before a limit, by the test's clock, the client's own timer may end a request whose
   * timeout is the time left: a fraction of a millisecond was measured on CI. A wait that ended at
   * once is still told apart from one that ended at the limit.
   */
  private static final Duration EARLY = Duration.ofMillis(5);

  /** Far within the call's fifteen seconds: an answer that waited for none of them. */
  private static final Duration AT_ONCE = Duration.ofSeconds(5);

  private static final String ACCEPT = "application/json, text/event-stream";

  /** Every header a request may carry: the protocol's, the trace's, and those the JDK adds. */
  private static final Set<String> HEADERS =
      Set.of(
          "authorization",
          "content-type",
          "accept",
          "mcp-protocol-version",
          "mcp-session-id",
          "traceparent",
          "host",
          "content-length",
          "connection",
          "user-agent");

  private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  private static final String SPAN_ID = "00f067aa0ba902b7";

  private static final String THE_WARNING = "the tool server's tools/list goes past";

  private OutsideToolServer server;

  @BeforeEach
  void start() {
    server = OutsideToolServer.start(TokenCheck.anyBearer());
  }

  @AfterEach
  void stop() {
    server.close();
  }

  // The handshake and the session

  @Test
  void
      givenAServerThatGivesASession_whenTwoRequestsGoWithOneGrant_thenOneHandshakeAndBothCarryTheSession() {
    // Arrange
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();

    // Act
    Listing listed = tools.list(grant);
    Called called = tools.call(grant, "minute_record", Map.of("query", "budget"));

    // Assert
    assertThat(listed).isInstanceOf(Listed.class);
    assertThat(called).isInstanceOf(Answered.class);
    assertThat(methods())
        .containsExactly("initialize", "notifications/initialized", "tools/list", "tools/call");
    assertThat(server.sessionIds().size()).isEqualTo(1);
    String session = server.sessionIds().getFirst();
    assertThat(
            server.received().stream()
                .skip(1)
                .allMatch(received -> session.equals(header(received, "mcp-session-id"))))
        .as("every request after initialize carries the session it gave")
        .isTrue();
    assertThat(grant.session() != null && session.equals(grant.session().id()))
        .as("the grant keeps the session")
        .isTrue();
  }

  @Test
  void givenAServerThatGivesNone_whenTwoRequestsGo_thenOneHandshakeAndNoSessionHeader() {
    // Arrange
    server.sessions(false);
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();

    // Act
    Listing listed = tools.list(grant);
    Called called = tools.call(grant, "minute_record", Map.of("query", "budget"));

    // Assert
    assertThat(listed).isInstanceOf(Listed.class);
    assertThat(called).isInstanceOf(Answered.class);
    assertThat(methods())
        .containsExactly("initialize", "notifications/initialized", "tools/list", "tools/call");
    assertThat(server.received())
        .allSatisfy(
            received -> assertThat(received.headers().keySet()).doesNotContain("mcp-session-id"));
    assertThat(grant.session() == Session.NONE).as("the handshake kept, with no session").isTrue();
  }

  @Test
  void givenAServerThatAnswersAnotherProtocolVersion_whenListed_thenServerFailed() {
    // Arrange
    server.protocolVersion("2025-03-26");
    Grant grant = grant();

    // Act
    Listing listing = tools(Limits.FIXED, DEFAULT_BOUND).list(grant);

    // Assert: the handshake goes no further, and nothing of it is kept
    assertThat(listing).isEqualTo(new ListFailed(ConnectorError.SERVER_FAILED));
    assertThat(methods()).containsExactly("initialize");
    assertThat(grant.session() == null).as("no handshake kept").isTrue();
  }

  @Test
  void
      givenAServerThatForgotTheSession_whenListed_thenServerFailedTheSessionDroppedAndTheNextRequestHandshakesAnew() {
    // Arrange: a handshake made, then forgotten by the server, as one that restarted
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();
    tools.list(grant);
    server.forgetSessions();
    server.reset();

    // Act
    Listing forgotten = tools.list(grant);
    boolean dropped = grant.session() == null;
    List<String> sent = methods();
    Listing renewed = tools.list(grant);

    // Assert: the request that met the forgotten session is not sent again
    assertThat(forgotten).isEqualTo(new ListFailed(ConnectorError.SERVER_FAILED));
    assertThat(dropped).as("the session dropped").isTrue();
    assertThat(sent).containsExactly("tools/list");
    assertThat(renewed).isInstanceOf(Listed.class);
    assertThat(methods())
        .containsExactly("tools/list", "initialize", "notifications/initialized", "tools/list");
    assertThat(server.sessionIds().size()).isEqualTo(2);
    String second = server.sessionIds().getLast();
    assertThat(second.equals(grant.session().id())).as("the new session kept").isTrue();
  }

  @Test
  void givenATokenNoHeaderCanHold_whenListed_thenServerFailedAndNothingSent() {
    // Arrange
    Grant grant = new Grant("grant-token\r\nX-Injected: 1", Instant.now().plusSeconds(300));

    // Act
    Listing listing = tools(Limits.FIXED, DEFAULT_BOUND).list(grant);

    // Assert
    assertThat(listing).isEqualTo(new ListFailed(ConnectorError.SERVER_FAILED));
    assertThat(server.received()).isEmpty();
  }

  // What is sent

  @Test
  void
      givenAListAndACall_whenSent_thenEachRequestCarriesTheGrantsTokenAndTheProtocolsHeadersAlone() {
    // Arrange
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();

    // Act
    tools.list(grant);
    tools.call(grant, "minute_record", Map.of("query", "budget"));

    // Assert
    List<Received> received = server.received();
    assertThat(received).hasSize(4);
    for (Received request : received) {
      String method = request.method();
      assertThat(request.headers().keySet()).as(method).isSubsetOf(HEADERS);
      assertThat(request.headers().values().stream().allMatch(values -> values.size() == 1))
          .as(method + ": each header once")
          .isTrue();
      assertThat(("Bearer " + grant.token()).equals(header(request, "authorization")))
          .as(method + ": the grant's token, as a bearer")
          .isTrue();
      assertThat(header(request, "content-type")).as(method).isEqualTo("application/json");
      assertThat(header(request, "accept")).as(method).isEqualTo(ACCEPT);
      if (method.equals("initialize")) {
        assertThat(request.headers().keySet())
            .doesNotContain("mcp-protocol-version", "mcp-session-id");
      } else {
        assertThat(header(request, "mcp-protocol-version")).as(method).isEqualTo("2025-06-18");
        assertThat(request.headers().keySet()).as(method).contains("mcp-session-id");
      }
      assertThat(request.body().findValues("_meta")).as(method + ": no _meta").isEmpty();
    }
    assertThat(received.getFirst().body().path("params"))
        .isEqualTo(
            EXACT.readTree(
                """
                {"protocolVersion":"2025-06-18","capabilities":{},\
                "clientInfo":{"name":"aisolate-connector","version":"1"}}\
                """));
  }

  @Test
  void givenACurrentSpanWithTraceState_whenARequestIsSent_thenItCarriesTraceparentAlone() {
    // Arrange: a span whose trace state and baggage hold values of AIsolate's own
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();
    SpanContext span =
        SpanContext.create(
            TRACE_ID,
            SPAN_ID,
            TraceFlags.getSampled(),
            TraceState.builder().put("aisolate", "space-hr").build());
    Baggage baggage = Baggage.builder().put("person", "eric").build();

    // Act
    try (Scope current = Context.current().with(Span.wrap(span)).with(baggage).makeCurrent()) {
      tools.list(grant);
      tools.call(grant, "minute_record", Map.of("query", "budget"));
    }

    // Assert: the ids alone go
    assertThat(server.received())
        .hasSize(4)
        .allSatisfy(request -> {
          assertThat(header(request, "traceparent"))
              .isEqualTo("00-" + TRACE_ID + "-" + SPAN_ID + "-01");
          assertThat(request.headers().keySet()).doesNotContain("tracestate", "baggage");
        });
  }

  @Test
  void
      givenACallWithExactDecimalsANestedObjectAndNonAsciiText_whenSent_thenTheServerReadsTheSameValuesAndNoMeta() {
    // Arrange: the arguments as the lending entry reads them, decimals as BigDecimal
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();
    String text = "Protokoll der Sitzung — 会議録 ✓ 😀";
    Map<String, Object> arguments = new LinkedHashMap<>();
    arguments.put("amount", new BigDecimal("1.50"));
    arguments.put("filter", Map.of("chair", Map.of("role", "treasurer", "since", 2024)));
    arguments.put("query", text);

    // Act
    Called called = tools.call(grant, "minute_record", arguments);

    // Assert
    assertThat(called).isInstanceOf(Answered.class);
    JsonNode body = server.received().getLast().body();
    assertThat(List.copyOf(body.propertyNames()))
        .containsExactly("jsonrpc", "id", "method", "params");
    JsonNode params = body.path("params");
    assertThat(List.copyOf(params.propertyNames())).containsExactly("name", "arguments");
    assertThat(params.path("name").asString()).isEqualTo("minute_record");
    JsonNode amount = params.path("arguments").path("amount");
    assertThat(amount.isBigDecimal() && new BigDecimal("1.50").equals(amount.decimalValue()))
        .as("1.50 as written, its scale kept")
        .isTrue();
    assertThat(params.path("arguments").path("filter"))
        .isEqualTo(EXACT.readTree("{\"chair\":{\"role\":\"treasurer\",\"since\":2024}}"));
    assertThat(params.path("arguments").path("query").asString()).isEqualTo(text);
    assertThat(body.findValues("_meta")).isEmpty();
  }

  // The answers

  @Test
  void givenAJsonAnswer_whenCalled_thenAnsweredWithItsResult() {
    // Arrange
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);

    // Act
    Called called = tools.call(grant(), "search_minutes", Map.of("query", "budget"));

    // Assert: the result as the server wrote it
    assertThat(called)
        .isInstanceOfSatisfying(
            Answered.class,
            answered -> {
              assertThat(answered.result().path("structuredContent").path("minutes").size())
                  .isEqualTo(3);
              assertThat(answered.result().path("content").isArray()).isTrue();
            });
  }

  @Test
  void givenAnEventStreamAnswer_whenCalled_thenAnswered() {
    // Arrange: every answer a stream, the handshake's too
    server.eventStream(true);
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);

    // Act
    Called called = tools.call(grant(), "minute_record", Map.of("query", "budget"));

    // Assert
    assertThat(called)
        .isInstanceOfSatisfying(
            Answered.class,
            answered ->
                assertThat(answered.result().path("content").get(0).path("text").asString())
                    .contains("M-101"));
  }

  @Test
  void
      givenAStreamWithARequestOfTheServersAndANotification_whenCalled_thenTheServersRequestIsAnswered32601AndTheCallAnswered() {
    // Arrange
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();
    tools.list(grant);

    // Act
    Called called = tools.call(grant, "asking_search", Map.of("query", "budget"));

    // Assert: the reply is not waited for, so it is awaited here
    assertThat(called)
        .isInstanceOfSatisfying(
            Answered.class,
            answered ->
                assertThat(answered.result().path("content").get(0).path("text").asString())
                    .contains("asking_search"));
    await().atMost(AT_ONCE).until(() -> replies().size() == 1);
    Received reply = replies().getFirst();
    assertThat(reply.body())
        .isEqualTo(
            EXACT.readTree(
                """
                {"jsonrpc":"2.0","id":"outside-1",\
                "error":{"code":-32601,"message":"Method not found"}}\
                """));
    assertThat(reply.refused()).isFalse();
    assertThat(("Bearer " + grant.token()).equals(header(reply, "authorization")))
        .as("the reply carries the grant's token")
        .isTrue();
    assertThat(header(reply, "mcp-protocol-version")).isEqualTo("2025-06-18");
    assertThat(grant.session().id().equals(header(reply, "mcp-session-id")))
        .as("the reply carries the session")
        .isTrue();
  }

  @Test
  void givenAStreamThatEndsWithoutTheResponse_whenCalled_thenUnreadableWithinTheLimit() {
    // Arrange: the handshake made first, its answer whole; the call's stream then ends early
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();
    tools.list(grant);
    server.streamCutShort(true);

    // Act
    long started = System.nanoTime();
    Called called = tools.call(grant, "asking_search", Map.of("query", "budget"));
    Duration took = since(started);

    // Assert
    assertThat(called).isEqualTo(new CallFailed(ConnectorError.UNREADABLE));
    assertThat(took).isLessThan(AT_ONCE);
  }

  @Test
  void givenAJsonRpcError_whenCalled_thenServerError() {
    // Arrange
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);

    // Act
    Called called = tools.call(grant(), "broken_search", Map.of("query", "budget"));

    // Assert
    assertThat(called).isEqualTo(new CallFailed(ConnectorError.SERVER_ERROR));
  }

  @Test
  void givenAResultMarkedAsAnError_whenCalled_thenAnsweredForTheConversionToRead() {
    // Arrange
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);

    // Act
    Called called = tools.call(grant(), "failing_search", Map.of("query", "budget"));

    // Assert: a result of the protocol, its isError read where its rows would be
    assertThat(called)
        .isInstanceOfSatisfying(
            Answered.class,
            answered -> assertThat(answered.result().path("isError").asBoolean()).isTrue());
  }

  @Test
  void givenABodyThatIsNoJson_whenCalled_thenUnreadable() {
    // Arrange
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);

    // Act
    Called called = tools.call(grant(), "garbled_search", Map.of("query", "budget"));

    // Assert
    assertThat(called).isEqualTo(new CallFailed(ConnectorError.UNREADABLE));
  }

  /** How {@code huge_search} answers: as JSON or as a stream, its 300,000 bytes or without end. */
  record PastTheBound(boolean eventStream, boolean endless) {}

  static Stream<Arguments> answersPastTheBound() {
    return Stream.of(
        arguments(named("a JSON body of 300,000 bytes", new PastTheBound(false, false))),
        arguments(named("one event of 300,000 bytes", new PastTheBound(true, false))),
        arguments(named("a JSON body without end", new PastTheBound(false, true))),
        arguments(
            named(
                "small notifications without end, never the response",
                new PastTheBound(true, true))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answersPastTheBound")
  void givenAnAnswerPastTheBound_whenCalled_thenTooLargeAndNoMoreThanTheBoundRead(
      PastTheBound answer) {
    // Arrange
    HttpToolServer tools = tools(Limits.FIXED, SMALL_BOUND);
    Grant grant = grant();
    tools.list(grant);
    server.eventStream(answer.eventStream());
    server.endless(answer.endless());

    // Act
    long started = System.nanoTime();
    Called called = tools.call(grant, "huge_search", Map.of("query", "budget"));
    Duration took = since(started);

    // Assert: an answer without end shows how much was read. A client that stopped at the bound
    // left the server with what the sockets between them hold; one that read the whole answer
    // before judging its size took all the server would write, which loopback carries at once
    assertThat(called).isEqualTo(new CallFailed(ConnectorError.TOO_LARGE));
    assertThat(took).isLessThan(AT_ONCE);
    if (answer.endless()) {
      await().atMost(AT_ONCE).until(() -> !server.endlessWritten().isEmpty());
      assertThat(server.endlessWritten().getFirst()).isLessThan(FAR_LESS_THAN_ALL);
    }
  }

  @Test
  void givenARedirect_whenCalled_thenServerFailedAndTheOtherAddressReceivedNothing() {
    // Arrange
    try (OutsideToolServer other = OutsideToolServer.start(TokenCheck.anyBearer())) {
      server.redirectTo(other.url());
      HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
      Grant grant = grant();
      tools.list(grant);

      // Act
      Called called = tools.call(grant, "moved_search", Map.of("query", "budget"));

      // Assert: the token went to the configured address alone, once
      assertThat(called).isEqualTo(new CallFailed(ConnectorError.SERVER_FAILED));
      assertThat(other.received()).isEmpty();
      assertThat(methods())
          .containsExactly("initialize", "notifications/initialized", "tools/list", "tools/call");
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = HttpClient.Redirect.class,
      names = {"NORMAL", "ALWAYS"})
  void givenAClientThatFollowsRedirects_whenMade_thenRefused(HttpClient.Redirect redirect) {
    // Arrange: a client that would take the token to whatever address a Location names
    HttpClient following = HttpClient.newBuilder().followRedirects(redirect).build();

    // Act
    Throwable thrown =
        catchThrowable(() ->
            new HttpToolServer(following, server.url(), DEFAULT_BOUND, Limits.FIXED, POD_JSON));

    // Assert
    assertThat(thrown)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("a tool server's client follows no redirect");
  }

  static Stream<Arguments> statusesOtherThan200() {
    return Stream.of(
        arguments(named("401", 401), true),
        arguments(named("404, on no session", 404), false),
        arguments(named("500", 500), true));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("statusesOtherThan200")
  void givenAStatusOtherThan200_whenListed_thenServerFailed(int status, boolean sessions) {
    // Arrange
    server.sessions(sessions);
    server.listStatus(status);
    Grant grant = grant();

    // Act
    Listing listing = tools(Limits.FIXED, DEFAULT_BOUND).list(grant);

    // Assert: no session forgotten, so the handshake is kept
    assertThat(listing).isEqualTo(new ListFailed(ConnectorError.SERVER_FAILED));
    assertThat(grant.session() != null).as("the handshake kept").isTrue();
    assertThat(methods()).containsExactly("initialize", "notifications/initialized", "tools/list");
  }

  static Stream<Arguments> refusalsOfTheToken() {
    return Stream.of("initialize", "notifications/initialized", "tools/list", "tools/call")
        .flatMap(method ->
            Stream.of(401, 403)
                .map(status -> arguments(named(method + " answered " + status, method), status)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusalsOfTheToken")
  void givenTheServerRefusingTheToken_whenListedOrCalled_thenServerFailedAndTheGrantRefused(
      String method, int status) {
    // Arrange
    server.status(method, status);
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();

    // Act: the list, then the call, which only a refused call reaches with the handshake made
    Listing listing = tools.list(grant);
    Called called =
        "tools/call".equals(method) ? tools.call(grant, "minute_record", Map.of()) : null;

    // Assert: this request fails all the same, and the store hands the grant out no more
    if (called == null) {
      assertThat(listing).isEqualTo(new ListFailed(ConnectorError.SERVER_FAILED));
    } else {
      assertThat(listing).isInstanceOf(Listed.class);
      assertThat(called).isEqualTo(new CallFailed(ConnectorError.SERVER_FAILED));
    }
    assertThat(grant.refused()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 404, 500, 503})
  void givenAnotherStatus_whenListed_thenServerFailedAndTheGrantKept(int status) {
    // Arrange: no session, so a 404 is no session forgotten either
    server.sessions(false);
    server.status("tools/list", status);
    Grant grant = grant();

    // Act
    Listing listing = tools(Limits.FIXED, DEFAULT_BOUND).list(grant);

    // Assert: the token is not what the server refused
    assertThat(listing).isEqualTo(new ListFailed(ConnectorError.SERVER_FAILED));
    assertThat(grant.refused()).isFalse();
  }

  // The limits

  @Test
  void givenASlowCall_whenCalled_thenServerUnreachableWithinTheCallLimit() {
    // Arrange: slow_search answers after twenty seconds
    HttpToolServer tools = tools(SHORT, DEFAULT_BOUND);
    Grant grant = grant();
    tools.list(grant);

    // Act
    long started = System.nanoTime();
    Called called = tools.call(grant, "slow_search", Map.of("query", "budget"));
    Duration took = since(started);

    // Assert
    assertThat(called).isEqualTo(new CallFailed(ConnectorError.SERVER_UNREACHABLE));
    assertThat(took).isBetween(SHORT.call().minus(EARLY), SHORT.call().plus(MARGIN));
  }

  @Test
  void givenASlowHandshake_whenListed_thenServerUnreachableWithinTheListLimit() {
    // Arrange
    server.listDelay(Duration.ofSeconds(2));
    HttpToolServer tools = tools(SHORT, DEFAULT_BOUND);

    // Act
    long started = System.nanoTime();
    Listing listing = tools.list(grant());
    Duration took = since(started);

    // Assert
    assertThat(listing).isEqualTo(new ListFailed(ConnectorError.SERVER_UNREACHABLE));
    assertThat(took).isBetween(SHORT.list().minus(EARLY), SHORT.list().plus(MARGIN));
  }

  @Test
  void
      givenRequestsThatEachTakeAThirdOfTheListLimit_whenTheHandshakeAndThreePagesGo_thenServerUnreachable() {
    // Arrange: each request within the limit alone, the four together past it
    server.listDelay(SHORT.list().dividedBy(3));
    server.pageSize(10);
    HttpToolServer tools = tools(SHORT, DEFAULT_BOUND);

    // Act
    long started = System.nanoTime();
    Listing listing = tools.list(grant());
    Duration took = since(started);

    // Assert: one limit for the handshake and every page
    assertThat(listing).isEqualTo(new ListFailed(ConnectorError.SERVER_UNREACHABLE));
    assertThat(took).isBetween(SHORT.list().minus(EARLY), SHORT.list().plus(MARGIN));
  }

  @Test
  void givenNoListener_whenListed_thenServerUnreachable() {
    // Arrange: a port just let go, where nothing listens
    URI nowhere = URI.create("http://127.0.0.1:" + freePort() + "/mcp");
    HttpToolServer tools =
        new HttpToolServer(ConnectorHttp.client(), nowhere, DEFAULT_BOUND, SHORT, POD_JSON);

    // Act
    Listing listing = tools.list(grant());

    // Assert
    assertThat(listing).isEqualTo(new ListFailed(ConnectorError.SERVER_UNREACHABLE));
  }

  @Test
  void givenTheFixedLimits_whenRead_thenOneAndAHalfSecondsAndFifteen() {
    // Act
    Limits fixed = Limits.FIXED;

    // Assert
    assertThat(fixed.list()).isEqualTo(Duration.ofMillis(1500));
    assertThat(fixed.call()).isEqualTo(Duration.ofSeconds(15));
  }

  // The pages

  @Test
  void givenTheServersToolsInPagesOfTen_whenListed_thenAllOfThemFromThreePages() {
    // Arrange: the tools as one page gives them, the oracle
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();
    Listed whole = (Listed) tools.list(grant);
    server.pageSize(10);

    // Act
    Listing listing = tools.list(grant);

    // Assert
    assertThat(whole.tools()).hasSize(23);
    assertThat(listing)
        .isInstanceOfSatisfying(
            Listed.class,
            paged -> {
              assertThat(paged.pages()).isEqualTo(3);
              assertThat(paged.cut()).isFalse();
              assertThat(names(paged)).containsExactlyElementsOf(names(whole));
            });
    ListedTool first = whole.tools().getFirst();
    assertThat(first.name()).isEqualTo("search_minutes");
    assertThat(first.description().isString()).isTrue();
    assertThat(first.inputSchema().path("type").asString()).isEqualTo("object");
    assertThat(first.annotations().path("readOnlyHint").booleanValue()).isTrue();
    assertThat(
            whole.tools().stream()
                .filter(tool -> tool.name().equals("unmarked_search"))
                .allMatch(tool -> tool.annotations() == null))
        .as("a tool listed without annotations has none")
        .isTrue();
  }

  @Test
  void givenMoreThanTenPagesOfOne_whenListed_thenTenPagesAndCut() {
    // Arrange
    server.pageSize(1);
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);

    // Act
    Listing listing = tools.list(grant());

    // Assert: the tools of the pages read, and no page past the tenth asked for
    assertThat(listing)
        .isInstanceOfSatisfying(
            Listed.class,
            listed -> {
              assertThat(listed.pages()).isEqualTo(ToolServer.MAX_PAGES);
              assertThat(listed.cut()).isTrue();
              assertThat(listed.tools()).hasSize(10);
            });
    assertThat(methods().stream().filter("tools/list"::equals)).hasSize(10);
  }

  @Test
  void givenACursorThatRepeats_whenListed_thenStopsAndCut() {
    // Arrange: the second page names itself as the next
    server.pageSize(10);
    server.repeatCursor(true);
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);

    // Act
    Listing listing = tools.list(grant());

    // Assert
    assertThat(listing)
        .isInstanceOfSatisfying(
            Listed.class,
            listed -> {
              assertThat(listed.pages()).isEqualTo(2);
              assertThat(listed.cut()).isTrue();
              assertThat(listed.tools()).hasSize(20);
            });
    assertThat(methods().stream().filter("tools/list"::equals)).hasSize(2);
  }

  @Test
  void givenListsThatAreCut_whenListedTwice_thenThePodWarnsOnce(CapturedOutput output) {
    // Arrange
    server.pageSize(1);
    HttpToolServer tools = tools(Limits.FIXED, DEFAULT_BOUND);
    Grant grant = grant();

    // Act
    tools.list(grant);
    tools.list(grant);

    // Assert
    assertThat(output.getAll().split(THE_WARNING, -1)).hasSize(2);
  }

  // The log

  @Test
  void givenEveryCaseAbove_whenTheirLogIsRead_thenItHoldsNoTokenNoSessionIdAndNoServerText(
      CapturedOutput output) {
    // Arrange: a grant for each run of cases, and a server that quotes the token in its error
    List<Grant> grants = new ArrayList<>();
    Supplier<Grant> fresh =
        () -> {
          Grant grant = grant();
          grants.add(grant);
          return grant;
        };
    HttpToolServer tools = tools(Limits.FIXED, SMALL_BOUND);
    HttpToolServer slow = tools(SHORT, SMALL_BOUND);
    Grant grant = fresh.get();
    Map<String, Object> query = Map.of("query", "budget");

    // Act: every outcome a list or a call can have
    tools.list(grant);
    for (String tool :
        List.of(
            "search_minutes",
            "broken_search",
            "failing_search",
            "garbled_search",
            "huge_search",
            "moved_search",
            "asking_search")) {
      tools.call(grant, tool, query);
    }
    server.streamCutShort(true);
    tools.call(grant, "asking_search", query);
    server.reset();
    server.endless(true);
    server.eventStream(true);
    tools.call(grant, "huge_search", query);
    server.reset();
    server.listStatus(500);
    tools.list(grant);
    server.reset();
    server.forgetSessions();
    tools.list(grant);
    tools.list(grant);
    server.pageSize(1);
    tools.list(grant);
    server.reset();
    slow.call(grant, "slow_search", query);
    server.listDelay(Duration.ofSeconds(2));
    slow.list(fresh.get());
    server.reset();
    server.protocolVersion("2025-03-26");
    tools.list(fresh.get());
    server.reset();
    new HttpToolServer(
            ConnectorHttp.client(),
            URI.create("http://127.0.0.1:" + freePort() + "/mcp"),
            SMALL_BOUND,
            SHORT,
            POD_JSON)
        .list(fresh.get());
    Grant unsendable = new Grant("grant-unsendable\r\nX-Injected: 1", Instant.now());
    grants.add(unsendable);
    tools.list(unsendable);

    // Assert: each failure logged by its method and word, nothing of what was sent or answered
    String log = output.getAll();
    assertThat(log)
        .contains("the tool server's tools/call ended server_error")
        .contains("the tool server's tools/call ended unreadable")
        .contains("the tool server's tools/call ended too_large")
        .contains("the tool server's tools/call ended server_failed")
        .contains("the tool server's tools/call ended server_unreachable")
        .contains("the tool server's tools/list ended server_failed")
        .contains("the tool server's initialize ended server_failed")
        .contains("the tool server's initialize ended server_unreachable")
        .contains(THE_WARNING);
    for (Grant each : grants) {
      assertThat(log.contains(each.token())).as("a grant's token in the log").isFalse();
    }
    assertThat(server.sessionIds().size()).isGreaterThanOrEqualTo(2);
    for (String session : server.sessionIds()) {
      assertThat(log.contains(session)).as("a session id in the log").isFalse();
    }
    assertThat(log).doesNotContain(OutsideToolServer.SERVER_ERROR_TEXT).doesNotContain("Bearer ");
  }

  // The test's own helpers

  private HttpToolServer tools(Limits limits, long maxAnswerBytes) {
    return new HttpToolServer(
        ConnectorHttp.client(), server.url(), maxAnswerBytes, limits, POD_JSON);
  }

  /** A grant of the test's own, its token told apart from every other's. */
  private static Grant grant() {
    return new Grant("grant-" + UUID.randomUUID(), Instant.now().plusSeconds(300));
  }

  /** The JSON-RPC method of each request the server received, in order; null for a response. */
  private List<String> methods() {
    return server.received().stream().map(Received::method).toList();
  }

  /** The responses the client sent: its replies to the server's own requests. */
  private List<Received> replies() {
    return server.received().stream().filter(received -> received.method() == null).toList();
  }

  private static String header(Received received, String name) {
    List<String> values = received.headers().get(name);
    return values == null || values.isEmpty() ? null : values.getFirst();
  }

  private static List<String> names(Listed listed) {
    return listed.tools().stream().map(ListedTool::name).toList();
  }

  private static Duration since(long started) {
    return Duration.ofNanos(System.nanoTime() - started);
  }

  private static int freePort() {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
