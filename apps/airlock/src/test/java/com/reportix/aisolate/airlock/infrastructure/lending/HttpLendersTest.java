package com.reportix.aisolate.airlock.infrastructure.lending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.Lenders;
import com.reportix.aisolate.airlock.domain.chat.Lenders.Listing;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient.ToolSpec;
import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.airlock.support.LendingEntryStub;
import com.reportix.aisolate.airlock.support.LendingEntryStub.Answer;
import com.reportix.aisolate.config.Borrowed;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.databind.json.JsonMapper;

/**
 * The borrowing pod's client of the lending entries: where a request goes, what it carries, what
 * each answer comes to, and what never leaves in clear. Driven over real sockets with the JDK's own
 * client, given the stub as its proxy, so each request leaves exactly as it leaves the pod.
 */
@ExtendWith(OutputCaptureExtension.class)
class HttpLendersTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The person's token, as the security context holds it. */
  private static final String TOKEN = "eyJhbGciOiJSUzI1NiJ9.a-persons-token.signature";

  /**
   * The lendings' secrets: the base64url of {@code borrowing conformance secret #01} and {@code
   * #02}, no credentials, as borrowed-file.json has them.
   */
  private static final String HR_SECRET = "Ym9ycm93aW5nIGNvbmZvcm1hbmNlIHNlY3JldCAjMDE";

  private static final String BUDGET_SECRET = "Ym9ycm93aW5nIGNvbmZvcm1hbmNlIHNlY3JldCAjMDI";

  private static final Borrowed.Entry HR_CONTRACTS =
      new Borrowed.Entry(
          "hr-acme",
          "hr-contracts",
          "v2",
          Borrowed.AIRLOCK,
          Borrowed.address("hr-acme", "hr-contracts", "v2"),
          HR_SECRET,
          List.of("read_headcount", "read_salaries"));

  private static final Borrowed.Entry BUDGET =
      new Borrowed.Entry(
          "finance",
          "budget",
          "v3",
          Borrowed.AIRLOCK,
          Borrowed.address("finance", "budget", "v3"),
          BUDGET_SECRET,
          List.of("read_budget"));

  /**
   * hr-contracts at a name no resolver knows (RFC 6761 keeps {@code .invalid} for that): reached
   * only by the pod's own client, which asks no proxy.
   */
  private static final Borrowed.Entry HR_CONTRACTS_UNRESOLVED =
      new Borrowed.Entry(
          "hr-acme",
          "hr-contracts",
          "v2",
          Borrowed.AIRLOCK,
          "http://hr-acme-hr-contracts-v2-airlock.invalid:8082/lending/mcp",
          HR_SECRET,
          List.of("read_headcount"));

  private static final String HEADCOUNT_SCHEMA =
      "{\"type\":\"object\",\"properties\":{\"department\":{\"type\":\"string\"}}}";

  private static final String HEADCOUNT_LIST =
      "{\"tools\":[{\"name\":\"read_headcount\",\"description\":\"Headcount by department\","
          + "\"inputSchema\":"
          + HEADCOUNT_SCHEMA
          + "}]}";

  private static final ToolSpec READ_HEADCOUNT =
      new ToolSpec("read_headcount", "Headcount by department", HEADCOUNT_SCHEMA);

  private static final String EVIDENCE =
      "{\"entity\":\"hr.headcount\",\"columns\":[\"department\",\"headcount\"],"
          + "\"rows\":[{\"department\":\"Finance\",\"headcount\":12}],\"row_count\":1}";

  private static final String TRACEPARENT =
      "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

  /**
   * Each request's own headers, and the three the JDK's client adds to any request it sends ({@code
   * Host}, {@code Content-Length}, {@code User-Agent}); in lower case, as names compare.
   */
  private static final List<String> HEADERS_OF_A_REQUEST =
      List.of(
          "authorization",
          "aisolate-lending",
          "aisolate-borrowing-version",
          "content-type",
          "accept",
          "mcp-protocol-version",
          "traceparent",
          "tracestate",
          "host",
          "content-length",
          "user-agent");

  private static final Pattern A_LIST =
      Pattern.compile(
          Pattern.quote("{\"jsonrpc\":\"2.0\",\"id\":")
              + "[0-9]+"
              + Pattern.quote(",\"method\":\"tools/list\",\"params\":{}}"));

  /** Where a row's request goes. */
  enum Reach {
    /** The stub, as each lending pod's address. */
    THE_ENTRY,
    /** A port nothing listens on. */
    A_REFUSED_PORT,
    /** A name that does not resolve, by the pod's own client. */
    A_NAME_THAT_DOES_NOT_RESOLVE
  }

  /** One row of Decision 2: what a lending's list answers, and what it comes to. */
  record ListRow(String name, Reach reach, Answer answer, Listing listing) {}

  /** One row of Decision 4: what a call is answered, and what it comes to. */
  record CallRow(String name, Reach reach, Answer answer, Called called) {}

  /** What a call comes to: the text returned, or the failure thrown. */
  sealed interface Called {}

  record Returned(String text) implements Called {}

  record Thrown(String error, String sentence, boolean dataUnreadable) implements Called {}

  static final List<ListRow> LIST_ROWS =
      List.of(
          new ListRow(
              "200 with tools",
              Reach.THE_ENTRY,
              Answer.result(HEADCOUNT_LIST),
              new Listing.Listed(List.of(READ_HEADCOUNT))),
          new ListRow(
              "200 with tools: []",
              Reach.THE_ENTRY,
              Answer.result("{\"tools\":[]}"),
              new Listing.Listed(List.of())),
          new ListRow(
              "404",
              Reach.THE_ENTRY,
              Answer.body(
                  404, "application/problem+json", "{\"status\":404,\"title\":\"Not Found\"}"),
              new Listing.NotLent()),
          new ListRow("401", Reach.THE_ENTRY, Answer.status(401), new Listing.Failed()),
          new ListRow("500", Reach.THE_ENTRY, Answer.status(500), new Listing.Failed()),
          new ListRow(
              "200 {}",
              Reach.THE_ENTRY,
              Answer.body(200, "application/json", "{}"),
              new Listing.Failed()),
          new ListRow(
              "200, not JSON",
              Reach.THE_ENTRY,
              Answer.body(200, "text/plain", "tools: read_headcount"),
              new Listing.Failed()),
          new ListRow(
              "a JSON-RPC error",
              Reach.THE_ENTRY,
              Answer.error(-32603, "the tool server could not be reached"),
              new Listing.Failed()),
          new ListRow(
              "a tool with no name",
              Reach.THE_ENTRY,
              Answer.result("{\"tools\":[{\"description\":\"Headcount by department\"}]}"),
              new Listing.Failed()),
          new ListRow(
              "an event stream with the result",
              Reach.THE_ENTRY,
              Answer.eventStream(HEADCOUNT_LIST),
              new Listing.Listed(List.of(READ_HEADCOUNT))),
          new ListRow("a refused port", Reach.A_REFUSED_PORT, null, new Listing.Unreachable()),
          new ListRow(
              "a name that does not resolve",
              Reach.A_NAME_THAT_DOES_NOT_RESOLVE,
              null,
              new Listing.Unreachable()));

  static final List<CallRow> CALL_ROWS =
      List.of(
          new CallRow(
              "200, a result",
              Reach.THE_ENTRY,
              Answer.result(result(EVIDENCE, false, "")),
              new Returned(EVIDENCE)),
          new CallRow(
              "200, a result whose text is no evidence: the exchange's to read",
              Reach.THE_ENTRY,
              Answer.result(result("full_name,gross_salary", false, "")),
              new Returned("full_name,gross_salary")),
          new CallRow(
              "200, a result with no content",
              Reach.THE_ENTRY,
              Answer.result("{\"content\":[]}"),
              new Returned("")),
          new CallRow(
              "an event stream with the result",
              Reach.THE_ENTRY,
              Answer.eventStream(result(EVIDENCE, false, "")),
              new Returned(EVIDENCE)),
          new CallRow(
              "200, a result with isError, its _meta not read",
              Reach.THE_ENTRY,
              Answer.result(
                  result(
                      "the data source refused the login",
                      true,
                      ",\"_meta\":{\"error\":\"login_refused\",\"data_source\":\"hr\"}")),
              new Thrown(
                  ToolCallFailedException.FAILED, "the data source refused the login", false)),
          new CallRow(
              "200, -32602",
              Reach.THE_ENTRY,
              Answer.error(-32602, "Unknown tool: read_headcount"),
              new Thrown(
                  ToolCallFailedException.NOT_LENT, ToolCallFailedException.NO_LONGER_LENT, true)),
          new CallRow(
              "404",
              Reach.THE_ENTRY,
              Answer.body(
                  404, "application/problem+json", "{\"status\":404,\"title\":\"Not Found\"}"),
              new Thrown(
                  ToolCallFailedException.NOT_LENT, ToolCallFailedException.NO_LONGER_LENT, true)),
          new CallRow(
              "200, -32000, the limit of 30",
              Reach.THE_ENTRY,
              Answer.error(-32000, "Tool call limit reached: 30 calls per minute"),
              new Thrown(
                  ToolCallFailedException.LIMIT,
                  "Tool call limit reached: 30 calls per minute",
                  false)),
          new CallRow(
              "200, -32000, a limit of 7 digits",
              Reach.THE_ENTRY,
              Answer.error(-32000, "Tool call limit reached: 1234567 calls per minute"),
              new Thrown(
                  ToolCallFailedException.FAILED, ToolCallFailedException.LENDER_FAILED, false)),
          new CallRow(
              "200, -32000, another message",
              Reach.THE_ENTRY,
              Answer.error(-32000, "Tool call limit reached: 30 calls per minute, try later"),
              new Thrown(
                  ToolCallFailedException.FAILED, ToolCallFailedException.LENDER_FAILED, false)),
          new CallRow(
              "no answer within the timeout",
              Reach.THE_ENTRY,
              Answer.silence(),
              new Thrown(
                  ToolCallFailedException.LENDER_UNREACHABLE,
                  ToolCallFailedException.LENDER_UNREACHABLE_SENTENCE,
                  true)),
          new CallRow(
              "a refused connection",
              Reach.A_REFUSED_PORT,
              null,
              new Thrown(
                  ToolCallFailedException.LENDER_UNREACHABLE,
                  ToolCallFailedException.LENDER_UNREACHABLE_SENTENCE,
                  true)),
          new CallRow(
              "a name that does not resolve",
              Reach.A_NAME_THAT_DOES_NOT_RESOLVE,
              null,
              new Thrown(
                  ToolCallFailedException.LENDER_UNREACHABLE,
                  ToolCallFailedException.LENDER_UNREACHABLE_SENTENCE,
                  true)),
          new CallRow(
              "500",
              Reach.THE_ENTRY,
              Answer.status(500),
              new Thrown(
                  ToolCallFailedException.FAILED, ToolCallFailedException.LENDER_FAILED, false)),
          new CallRow(
              "401",
              Reach.THE_ENTRY,
              Answer.status(401),
              new Thrown(
                  ToolCallFailedException.FAILED, ToolCallFailedException.LENDER_FAILED, false)),
          new CallRow(
              "200, -32603",
              Reach.THE_ENTRY,
              Answer.error(-32603, "the tool server could not be reached"),
              new Thrown(
                  ToolCallFailedException.FAILED, ToolCallFailedException.LENDER_FAILED, false)),
          new CallRow(
              "200 {}",
              Reach.THE_ENTRY,
              Answer.body(200, "application/json", "{}"),
              new Thrown(
                  ToolCallFailedException.FAILED, ToolCallFailedException.LENDER_FAILED, false)),
          new CallRow(
              "200, not JSON",
              Reach.THE_ENTRY,
              Answer.body(200, "text/plain", "full_name,gross_salary\nEric Lindholm,78000"),
              new Thrown(
                  ToolCallFailedException.FAILED, ToolCallFailedException.LENDER_FAILED, false)));

  @TempDir Path dir;

  private LendingEntryStub stub;
  private HttpLenders lenders;

  @BeforeEach
  void startTheEntries() {
    stub =
        LendingEntryStub.start()
            .lender("hr-acme", "hr-contracts", "v2")
            .lender("finance", "budget", "v3");
    lenders = new HttpLenders(throughTheStub(), JSON, dir.toString());
  }

  @AfterEach
  void stopTheEntries() {
    SecurityContextHolder.clearContext();
    stub.close();
  }

  @Test
  void givenTwoLendings_whenListed_thenEachIsAskedOnceAtItsAddressWithTheThreeHeaders() {
    // Arrange: the borrowed tools span current, with a trace state and the person's baggage, which
    // stays in the pod
    jwtOnThisThread(TOKEN);
    stub.list("hr-contracts", Answer.result(HEADCOUNT_LIST))
        .list("budget", Answer.result("{\"tools\":[]}"));
    Context current =
        Context.current()
            .with(
                Span.wrap(
                    SpanContext.create(
                        "4bf92f3577b34da6a3ce929d0e0e4736",
                        "00f067aa0ba902b7",
                        TraceFlags.getSampled(),
                        TraceState.builder().put("vendor", "value").build())))
            .with(Baggage.builder().put("person", "pat@acme.example").build());

    // Act
    Map<String, Listing> listings;
    try (Scope scope = current.makeCurrent()) {
      listings = lenders.list(List.of(HR_CONTRACTS, BUDGET), "v1", Duration.ofSeconds(3));
    }

    // Assert: each lending pod at its own address, with its own secret, and nothing else sent
    assertThat(listings)
        .containsExactly(
            Map.entry("hr-contracts", new Listing.Listed(List.of(READ_HEADCOUNT))),
            Map.entry("budget", new Listing.Listed(List.of())));
    assertThat(stub.received()).hasSize(2);
    LendingEntryStub.Received hr = stub.received("hr-contracts").getFirst();
    LendingEntryStub.Received budget = stub.received("budget").getFirst();
    assertThat(stub.received("hr-contracts")).hasSize(1);
    assertThat(stub.received("budget")).hasSize(1);
    assertThat(hr.uri())
        .isEqualTo(URI.create("http://hr-acme-hr-contracts-v2-airlock:8082/lending/mcp"));
    assertThat(budget.uri())
        .isEqualTo(URI.create("http://finance-budget-v3-airlock:8082/lending/mcp"));
    assertTheHeadersOfARequest(hr, HR_SECRET);
    assertTheHeadersOfARequest(budget, BUDGET_SECRET);
    assertThat(hr.body()).matches(A_LIST);
    assertThat(budget.body()).matches(A_LIST);
    // A counter of the client: two requests, two ids
    assertThat(hr.message().path("id").longValue())
        .isNotEqualTo(budget.message().path("id").longValue());
  }

  @Test
  void givenOneLendingSilent_whenListed_thenItIsUnreachableWhenTheBudgetEnds() {
    // Arrange
    jwtOnThisThread(TOKEN);
    stub.list("hr-contracts", Answer.silence()).list("budget", Answer.result(HEADCOUNT_LIST));
    Instant started = Instant.now();

    // Act
    Map<String, Listing> listings =
        lenders.list(List.of(HR_CONTRACTS, BUDGET), "v1", Duration.ofMillis(300));

    // Assert: the silent one costs the budget and no more; the other is listed
    Duration took = Duration.between(started, Instant.now());
    assertThat(listings)
        .containsExactly(
            Map.entry("hr-contracts", new Listing.Unreachable()),
            Map.entry("budget", new Listing.Listed(List.of(READ_HEADCOUNT))));
    assertThat(took)
        .isGreaterThanOrEqualTo(Duration.ofMillis(300))
        .isLessThan(Duration.ofSeconds(1));
  }

  static Stream<Arguments> listRows() {
    return LIST_ROWS.stream().map(row -> arguments(named(row.name(), row)));
  }

  @ParameterizedTest
  @MethodSource("listRows")
  void givenListAnswers_whenListed_thenEachMapsAsDecidedTwo(ListRow row) {
    // Arrange
    jwtOnThisThread(TOKEN);
    if (row.answer() != null) {
      stub.list("hr-contracts", row.answer());
    }

    // Act
    Map<String, Listing> listings =
        lendersReaching(row.reach())
            .list(List.of(entryReached(row.reach())), "v1", Duration.ofSeconds(3));

    // Assert
    assertThat(listings).containsExactly(Map.entry("hr-contracts", row.listing()));
  }

  @Test
  void givenACall_whenSent_thenItsBodyIsTheToolAndArgumentsWithoutMeta() {
    // Arrange: the lending pod pins its own version; nothing of the borrowing pod's travels
    jwtOnThisThread(TOKEN);
    stub.call("hr-contracts", "read_headcount", Answer.result(result(EVIDENCE, false, "")));
    Map<String, Object> arguments = new LinkedHashMap<>();
    arguments.put("department", "Finance");
    arguments.put("year", 2026);

    // Act
    String text;
    try (Scope scope = Context.current().with(Span.wrap(toolSpan())).makeCurrent()) {
      text = lenders.call(HR_CONTRACTS, "read_headcount", arguments, "v1", Duration.ofSeconds(20));
    }

    // Assert
    assertThat(text).isEqualTo(EVIDENCE);
    assertThat(stub.received("hr-contracts")).hasSize(1);
    LendingEntryStub.Received call = stub.received("hr-contracts").getFirst();
    assertThat(call.uri()).isEqualTo(URI.create(HR_CONTRACTS.url()));
    assertThat(call.body())
        .matches(
            Pattern.quote("{\"jsonrpc\":\"2.0\",\"id\":")
                + "[0-9]+"
                + Pattern.quote(
                    ",\"method\":\"tools/call\",\"params\":{\"name\":\"read_headcount\","
                        + "\"arguments\":{\"department\":\"Finance\",\"year\":2026}}}"));
    assertThat(call.header("traceparent")).isEqualTo(TRACEPARENT);
    assertThat(call.header("AIsolate-Lending")).isEqualTo(HR_SECRET);
    assertThat(call.header("Authorization")).isEqualTo("Bearer " + TOKEN);
  }

  static Stream<Arguments> callRows() {
    return CALL_ROWS.stream().map(row -> arguments(named(row.name(), row)));
  }

  @ParameterizedTest
  @MethodSource("callRows")
  void givenCallAnswers_whenCalled_thenEachMapsToTheWordAndSentenceOfDecisionFour(CallRow row) {
    // Arrange
    jwtOnThisThread(TOKEN);
    if (row.answer() != null) {
      stub.call("hr-contracts", "read_headcount", row.answer());
    }

    // Act
    AtomicReference<String> text = new AtomicReference<>();
    Throwable thrown =
        catchThrowable(() -> text.set(called(row).apply(lendersReaching(row.reach()))));

    // Assert: a failure carries no cause, which could quote what was sent or answered
    switch (row.called()) {
      case Returned returned -> {
        assertThat(thrown).isNull();
        assertThat(text).hasValue(returned.text());
      }
      case Thrown failure -> {
        assertThat(thrown).isInstanceOf(ToolCallFailedException.class).hasNoCause();
        ToolCallFailedException failed = (ToolCallFailedException) thrown;
        assertThat(failed.getError()).isEqualTo(failure.error());
        assertThat(failed).hasMessage(failure.sentence());
        assertThat(failed.getDataSource()).isNull();
        assertThat(failed.dataUnreadable()).isEqualTo(failure.dataUnreadable());
      }
    }
  }

  static Stream<Arguments> failingAnswers() {
    return Stream.of(
        arguments(named("500", Answer.status(500))),
        arguments(named("503", Answer.status(503))),
        arguments(named("-32603", Answer.error(-32603, "the tool server could not be reached"))),
        arguments(named("no answer", Answer.silence())));
  }

  @ParameterizedTest
  @MethodSource("failingAnswers")
  void givenAFailedCall_whenCalled_thenTheEntryReceivedItOnce(Answer answer) {
    // Arrange
    jwtOnThisThread(TOKEN);
    stub.call("hr-contracts", "read_headcount", answer);

    // Act
    ToolCallFailedException failed =
        catchThrowableOfType(
            ToolCallFailedException.class,
            () ->
                lenders.call(
                    HR_CONTRACTS, "read_headcount", Map.of(), "v1", Duration.ofMillis(500)));

    // Assert: no retry, whatever the failure
    assertThat(failed).isNotNull();
    assertThat(stub.received("hr-contracts")).hasSize(1);
  }

  @Test
  void givenLittleTimeLeft_whenCalled_thenTheTimeoutIsWhatWasGiven() {
    // Arrange
    jwtOnThisThread(TOKEN);
    stub.call("hr-contracts", "read_headcount", Answer.silence());
    Instant started = Instant.now();

    // Act
    ToolCallFailedException failed =
        catchThrowableOfType(
            ToolCallFailedException.class,
            () ->
                lenders.call(
                    HR_CONTRACTS, "read_headcount", Map.of(), "v1", Duration.ofMillis(200)));

    // Assert
    Duration took = Duration.between(started, Instant.now());
    assertThat(failed.getError()).isEqualTo(ToolCallFailedException.LENDER_UNREACHABLE);
    assertThat(took)
        .isGreaterThanOrEqualTo(Duration.ofMillis(200))
        .isLessThan(Duration.ofSeconds(1));
  }

  static Stream<Arguments> askedWithoutAPerson() {
    Named<Function<Lenders, Object>> list =
        named(
            "a list", lenders -> lenders.list(List.of(HR_CONTRACTS), "v1", Duration.ofSeconds(3)));
    Named<Function<Lenders, Object>> call =
        named(
            "a call",
            lenders ->
                lenders.call(
                    HR_CONTRACTS, "read_headcount", Map.of(), "v1", Duration.ofSeconds(3)));
    Named<Authentication> nobody = named("no authentication", null);
    Named<Authentication> noJwt =
        named("an authentication with no token", new TestingAuthenticationToken("pat", "n/a"));
    return Stream.of(
        arguments(list, nobody),
        arguments(list, noJwt),
        arguments(call, nobody),
        arguments(call, noJwt));
  }

  @ParameterizedTest
  @MethodSource("askedWithoutAPerson")
  void givenNoUserOnTheThread_whenListedOrCalled_thenNothingIsSent(
      Function<Lenders, Object> asked, Authentication authentication) {
    // Arrange: a call from a thread that is not the request's
    SecurityContextHolder.getContext().setAuthentication(authentication);

    // Act
    Throwable thrown = catchThrowable(() -> asked.apply(lenders));

    // Assert: a programming error, refused before anything leaves the pod
    assertThat(thrown).isInstanceOf(IllegalStateException.class);
    assertThat(stub.received()).isEmpty();
  }

  @Test
  void givenAnyFailure_whenLogged_thenNeitherTheSecretNorTheTokenIsInTheLog(CapturedOutput log) {
    // Arrange: every row of both tables, and answers that quote what the request carried
    jwtOnThisThread(TOKEN);
    String quoted = "Bearer " + TOKEN + " " + HR_SECRET;
    List<Answer> quoting =
        List.of(
            Answer.body(500, "text/plain", quoted),
            Answer.body(200, "text/plain", quoted),
            Answer.error(-32603, quoted),
            Answer.error(-32000, "Tool call limit reached: " + quoted));
    List<String> failures = new ArrayList<>();

    // Act
    for (ListRow row : LIST_ROWS) {
      if (row.answer() != null) {
        stub.list("hr-contracts", row.answer());
      }
      Listing listing =
          lendersReaching(row.reach())
              .list(List.of(entryReached(row.reach())), "v1", Duration.ofSeconds(3))
              .get("hr-contracts");
      failures.add(failure("tools/list", wordOf(listing)));
    }
    for (Answer answer : quoting) {
      stub.list("hr-contracts", answer);
      failures.add(
          failure(
              "tools/list",
              wordOf(
                  lenders
                      .list(List.of(HR_CONTRACTS), "v1", Duration.ofSeconds(3))
                      .get("hr-contracts"))));
    }
    for (CallRow row : CALL_ROWS) {
      if (row.answer() != null) {
        stub.call("hr-contracts", "read_headcount", row.answer());
      }
      Throwable thrown = catchThrowable(() -> called(row).apply(lendersReaching(row.reach())));
      failures.add(failure("tools/call", thrown));
    }
    for (Answer answer : quoting) {
      stub.call("hr-contracts", "read_headcount", answer);
      failures.add(
          failure(
              "tools/call",
              catchThrowable(() ->
                  lenders.call(
                      HR_CONTRACTS, "read_headcount", Map.of(), "v1", Duration.ofSeconds(3)))));
    }

    // Assert: each failure is logged by its lending airlock, its method and its word, and nothing
    // the request carried is anywhere in the log
    assertThat(log.getAll()).doesNotContain(TOKEN).doesNotContain(HR_SECRET);
    assertThat(failures).filteredOn(Objects::nonNull).isNotEmpty();
    failures.stream()
        .filter(Objects::nonNull)
        .forEach(line -> assertThat(log.getAll()).contains(line));
  }

  @Test
  void givenABorrowedFileUnderTheDirectory_whenAskedTwice_thenEachReadsTheFileAsItIsThen()
      throws IOException {
    // Arrange: the kubelet swaps the file under the running pod when a lending is made or withdrawn
    Path file = dir.resolve(Borrowed.FILE);
    Files.writeString(file, borrowedFile(HR_CONTRACTS, BUDGET));
    Borrowed first = lenders.borrowed();
    Files.writeString(file, borrowedFile(BUDGET));

    // Act
    Borrowed second = lenders.borrowed();

    // Assert
    assertThat(first.lendings()).containsExactly(HR_CONTRACTS, BUDGET);
    assertThat(second.lendings()).containsExactly(BUDGET);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"  "})
  void givenNoLendingDirectory_whenAsked_thenItBorrowsNothing(String lendingDir) {
    // Arrange: a pod started by hand, given none
    HttpLenders unconfigured = new HttpLenders(throughTheStub(), JSON, lendingDir);

    // Act
    Borrowed borrowed = unconfigured.borrowed();

    // Assert
    assertThat(borrowed).isEqualTo(Borrowed.NOTHING);
  }

  @Test
  void givenThePodsClient_whenBuilt_thenItSpeaksHttp11ToTheAddressItselfAndFollowsNoRedirect() {
    // Arrange: the person's token goes to the lending pod's address alone, so no proxy the JVM is
    // told of (http.proxyHost) and no Location a lending pod answers may take it elsewhere

    // Act
    HttpClient client = HttpLenders.podClient();

    // Assert
    assertThat(client.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
    assertThat(client.followRedirects()).isEqualTo(HttpClient.Redirect.NEVER);
    assertThat(client.proxy()).isPresent();
    assertThat(client.proxy().orElseThrow().select(URI.create(HR_CONTRACTS.url())))
        .containsExactly(Proxy.NO_PROXY);
    assertThat(client.connectTimeout())
        .hasValueSatisfying(
            timeout -> assertThat(timeout).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(3)));
  }

  static Stream<Arguments> headerValuesNoRequestHolds() {
    Borrowed.Entry brokenSecret =
        new Borrowed.Entry(
            "hr-acme",
            "hr-contracts",
            "v2",
            Borrowed.AIRLOCK,
            HR_CONTRACTS.url(),
            HR_SECRET + "\r\nX-Injected: 1",
            HR_CONTRACTS.tools());
    return Stream.of(
        arguments(
            named("a line break in the token", TOKEN + "\r\nX-Injected: 1"),
            named("hr-contracts", HR_CONTRACTS)),
        arguments(named("a line break in the secret", TOKEN), named("hr-contracts", brokenSecret)));
  }

  @ParameterizedTest
  @MethodSource("headerValuesNoRequestHolds")
  void givenAHeaderValueNoRequestCanHold_whenListedOrCalled_thenTheFailureQuotesNeither(
      String token, Borrowed.Entry lending) {
    // Arrange: the JDK's client refuses such a value by quoting it in its message
    jwtOnThisThread(token);

    // Act
    Throwable listed =
        catchThrowable(() -> lenders.list(List.of(lending), "v1", Duration.ofSeconds(3)));
    Throwable called =
        catchThrowable(
            () -> lenders.call(lending, "read_headcount", Map.of(), "v1", Duration.ofSeconds(3)));

    // Assert
    for (Throwable thrown : List.of(listed, called)) {
      assertThat(thrown).isInstanceOf(IllegalStateException.class).hasNoCause();
      assertThat(thrown.toString()).doesNotContain(TOKEN).doesNotContain(HR_SECRET);
    }
    assertThat(stub.received()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"PT0S", "PT-1S"})
  void givenNoTimeLeft_whenListedOrCalled_thenNothingIsSentAndNothingAnswers(String left) {
    // Arrange: no answer can come within no time, so the token is not sent for none
    jwtOnThisThread(TOKEN);
    Duration timeLeft = Duration.parse(left);

    // Act
    Map<String, Listing> listings = lenders.list(List.of(HR_CONTRACTS, BUDGET), "v1", timeLeft);
    ToolCallFailedException failed =
        catchThrowableOfType(
            ToolCallFailedException.class,
            () -> lenders.call(HR_CONTRACTS, "read_headcount", Map.of(), "v1", timeLeft));

    // Assert
    assertThat(listings)
        .containsExactly(
            Map.entry("hr-contracts", new Listing.Unreachable()),
            Map.entry("budget", new Listing.Unreachable()));
    assertThat(failed.getError()).isEqualTo(ToolCallFailedException.LENDER_UNREACHABLE);
    assertThat(stub.received()).isEmpty();
  }

  private static void assertTheHeadersOfARequest(LendingEntryStub.Received request, String secret) {
    assertThat(request.headers().keySet().stream().map(name -> name.toLowerCase(Locale.ROOT)))
        .containsExactlyInAnyOrderElementsOf(HEADERS_OF_A_REQUEST);
    assertThat(request.headers().get("Authorization")).containsExactly("Bearer " + TOKEN);
    assertThat(request.headers().get("AIsolate-Lending")).containsExactly(secret);
    assertThat(request.headers().get("AIsolate-Borrowing-Version")).containsExactly("v1");
    assertThat(request.headers().get("Content-Type")).containsExactly("application/json");
    assertThat(request.headers().get("Accept"))
        .containsExactly("application/json, text/event-stream");
    assertThat(request.headers().get("MCP-Protocol-Version")).containsExactly("2025-06-18");
    assertThat(request.headers().get("traceparent")).containsExactly(TRACEPARENT);
    assertThat(request.headers().get("tracestate")).containsExactly("vendor=value");
  }

  /** The call a row makes; a silent entry is given less time than one that answers. */
  private static Function<Lenders, String> called(CallRow row) {
    Duration timeout =
        row.answer() instanceof Answer.Silence ? Duration.ofMillis(300) : Duration.ofSeconds(5);
    return lenders ->
        lenders.call(entryReached(row.reach()), "read_headcount", Map.of(), "v1", timeout);
  }

  private HttpLenders lendersReaching(Reach reach) {
    return switch (reach) {
      case THE_ENTRY -> lenders;
      case A_REFUSED_PORT -> new HttpLenders(throughARefusedPort(), JSON, dir.toString());
      case A_NAME_THAT_DOES_NOT_RESOLVE ->
          new HttpLenders(HttpLenders.podClient(), JSON, dir.toString());
    };
  }

  private static Borrowed.Entry entryReached(Reach reach) {
    return reach == Reach.A_NAME_THAT_DOES_NOT_RESOLVE ? HR_CONTRACTS_UNRESOLVED : HR_CONTRACTS;
  }

  /** The log line a failure leaves; null for none. */
  private static String failure(String method, String word) {
    return word == null ? null : method + " of the lending airlock hr-contracts ended " + word;
  }

  private static String failure(String method, Throwable thrown) {
    return thrown instanceof ToolCallFailedException failed
        ? failure(method, failed.getError())
        : null;
  }

  private static String wordOf(Listing listing) {
    return switch (listing) {
      case Listing.Listed listed -> null;
      case Listing.NotLent notLent -> ToolCallFailedException.NOT_LENT;
      case Listing.Unreachable unreachable -> ToolCallFailedException.LENDER_UNREACHABLE;
      case Listing.Failed failed -> ToolCallFailedException.FAILED;
    };
  }

  private HttpClient throughTheStub() {
    return HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .proxy(stub.proxy())
        .connectTimeout(Duration.ofSeconds(3))
        .build();
  }

  /** A client whose every request goes to a port nothing listens on. */
  private static HttpClient throughARefusedPort() {
    int port;
    try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
      port = socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .proxy(ProxySelector.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), port)))
        .build();
  }

  private static SpanContext toolSpan() {
    return SpanContext.create(
        "4bf92f3577b34da6a3ce929d0e0e4736",
        "00f067aa0ba902b7",
        TraceFlags.getSampled(),
        TraceState.getDefault());
  }

  /** An MCP result with that first text; {@code more} is JSON members added after isError. */
  private static String result(String text, boolean isError, String more) {
    return "{\"content\":[{\"type\":\"text\",\"text\":"
        + JSON.writeValueAsString(text)
        + "}],\"isError\":"
        + isError
        + more
        + "}";
  }

  /** borrowed.json as the controller writes it for these lendings. */
  private static String borrowedFile(Borrowed.Entry... lendings) {
    List<Map<String, Object>> from =
        Stream.of(lendings)
            .<Map<String, Object>>map(lending ->
                Map.of(
                    "space", lending.space(),
                    "airlock", lending.airlock(),
                    "version", lending.version(),
                    "kind", lending.kind(),
                    "url", lending.url(),
                    "secret", lending.secret(),
                    "tools", lending.tools()))
            .toList();
    return JSON.writeValueAsString(Map.of("from", from));
  }

  /** Puts a JWT authentication carrying this token value into the calling thread's context. */
  private static void jwtOnThisThread(String tokenValue) {
    Jwt jwt =
        new Jwt(
            tokenValue,
            Instant.now(),
            Instant.now().plusSeconds(60),
            Map.of("alg", "RS256"),
            Map.of("sub", "pat", "aud", List.of("aisolate")));
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
  }
}
