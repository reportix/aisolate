package com.reportix.aisolate.airlock.domain.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;

import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.airlock.AuditUnavailableException;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.Borrower;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import com.reportix.aisolate.airlock.domain.connector.ConnectorEntry.Answer;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.Answered;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.CallFailed;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.ListFailed;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.Listed;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.ListedTool;
import com.reportix.aisolate.airlock.domain.door.DoorErrors;
import com.reportix.aisolate.airlock.domain.door.DoorLimit;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.Observations;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import io.micrometer.common.KeyValue;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.core.StreamWriteConstraints;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * A connector's lending entry once its request is proven and read (design section 5.2; Decisions 2,
 * 13 and 14): the checks in the design's order, each refusal where it occurs, and what the borrower
 * is told. Every collaborator is a fake that writes to one journal: the buffer and the key (the
 * audit log), the person (admission, after its own key), the exchange (the identity provider), the
 * list and the call (the tool server) and the limit (its clock). The tool's check reads the list
 * and asks nobody, so it has no entry of its own.
 */
@ExtendWith(OutputCaptureExtension.class)
class ConnectorEntryTest {

  /** The server's JSON as the pod reads it: decimals as written. */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final String TOOL_SERVER = "archive";

  private static final String SCHEMA =
      "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}";

  private static final String MARKED = "{\"readOnlyHint\":true}";

  /** In each answer of a failing server: no answer to the borrower may hold it. */
  private static final String SERVER_ERROR_TEXT = "SERVER-ERROR-TEXT";

  private static final int CALLS_PER_MINUTE = 2;

  /**
   * The deepest arguments a call's line holds, in nested objects: Jackson's write depth, less the
   * line's own object, its tools and the call's entry above them. The request holds them a level
   * shallower, so the reader would take one level more, which the reading refuses.
   */
  private static final int DEEPEST = StreamWriteConstraints.DEFAULT_MAX_DEPTH - 3;

  /**
   * archive's v1: a connector of its tool server, which records' employee may ask and whose airlock
   * lists reporting among its machine clients.
   */
  private static final AirlockDefinition CONNECTOR =
      new AirlockDefinition(
          "archive",
          "v1",
          "",
          "3f1c0a9e2b7d",
          "records",
          "Archive",
          new AirlockDocument.Access(List.of("employee"), List.of(), List.of("reporting")),
          null,
          List.of(
              "search_minutes",
              "read_minute",
              "unmarked_search",
              "invalid_search",
              "unlisted_search",
              "not_lent_search"),
          List.of(),
          List.of(),
          null,
          new AirlockDefinition.HandlerSelection(null, null, null, null),
          false,
          null,
          null,
          new AirlockVersionDocument.Connector(TOOL_SERVER));

  /** The lending to workforce-cost: every tool of the version but not_lent_search, and one more. */
  private static final Lent.Entry ENTRY =
      new Lent.Entry(
          "planning",
          "workforce-cost",
          List.of(
              "search_minutes",
              "read_minute",
              "unmarked_search",
              "invalid_search",
              "unlisted_search",
              "other_search"),
          "0".repeat(64));

  private static final Borrower BORROWER = new Borrower("planning", "workforce-cost", "v1");

  /**
   * The server's list: two tools offered; unmarked_search without the mark, invalid_search of no
   * input schema the protocol has, not_lent_search lent to nobody, other_search not the version's;
   * unlisted_search is not there.
   */
  private static final List<ListedTool> LISTED =
      List.of(
          listed("search_minutes", "Searches the board's minutes.", SCHEMA, MARKED),
          listed("read_minute", "Returns the text of one minute.", SCHEMA, MARKED),
          listed("unmarked_search", "Searches the minutes.", SCHEMA, null),
          listed("invalid_search", "Searches the minutes.", "{\"type\":\"array\"}", MARKED),
          listed("not_lent_search", "Searches the closed sessions.", SCHEMA, MARKED),
          listed("other_search", "Searches another archive.", SCHEMA, MARKED));

  private static final String ROWS =
      "{\"content\":[{\"type\":\"text\",\"text\":"
          + "\"[{\\\"minute\\\":\\\"M-101\\\",\\\"budget\\\":78000.00},"
          + "{\\\"minute\\\":\\\"M-102\\\",\\\"budget\\\":12500.5}]\"}]}";

  private static final String PASSAGES =
      "{\"content\":[{\"type\":\"text\",\"text\":\"The budget review approved the"
          + " digitisation of the archive.\"}]}";

  private static final Jwt ERIC = token("u-eric", "eric@example.com", "acme-chat", "employee");

  private static final Jwt JASMINE = token("u-jasmine", "jasmine@example.com", "acme-chat");

  /** reporting's own token: no e-mail, archive's machine client, a role archive lists. */
  private static final Jwt REPORTING = token("sa-reporting", null, "reporting", "employee");

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  private final List<String> journal = new CopyOnWriteArrayList<>();

  private final List<Observation.Context> spans = new CopyOnWriteArrayList<>();

  /** Whether the audit buffer has room: a test fills it. */
  private boolean accepting = true;

  /** What the identity provider answers: a test makes it fail. */
  private TokenExchange.Outcome exchanged =
      new TokenExchange.Exchanged("exchanged-token", Instant.now().plus(Duration.ofMinutes(5)));

  private final FakeServer server = new FakeServer();

  private final IdentityProperties identity =
      new IdentityProperties("https://aisolate.example", Principal.DEFAULT_ROLES_CLAIM, null);

  private final ExchangeTracing tracing = new ExchangeTracing(Observations.recording(spans));

  /** Stdout alone, so its lines reach the audit logger, which {@link #audit} reads. */
  private final AuditLog auditLog =
      new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()) {
        @Override
        public boolean accepting() {
          journal.add("buffer");
          return accepting;
        }

        @Override
        public SealingKey sealingKey(String space, String airlock, String version, String subject) {
          journal.add("key");
          return null;
        }
      };

  /**
   * The pod's own admission, which asks the buffer and the key of the audit log; the person is
   * judged inside it, after the key, so the journal names the person when it returns.
   */
  private final AirlockAdmissionService admission =
      new AirlockAdmissionService(null, identity, auditLog, tracing) {
        @Override
        public boolean admitsConnector(AirlockDefinition connector, Jwt userToken) {
          boolean admitted = super.admitsConnector(connector, userToken);
          journal.add("person");
          return admitted;
        }

        @Override
        public LentAdmission admitConnectorCall(AirlockDefinition connector, Jwt userToken) {
          LentAdmission admitted = super.admitConnectorCall(connector, userToken);
          journal.add("person");
          return admitted;
        }
      };

  /** The pod's limit, its clock read once per call it counts. */
  private final DoorLimit limit =
      new DoorLimit(
          CALLS_PER_MINUTE,
          1,
          () -> {
            journal.add("limit");
            return Instant.now();
          });

  private final ConnectorEntry entry =
      new ConnectorEntry(
          admission,
          new ExchangedTokens(
              subject -> {
                journal.add("exchange");
                return exchanged;
              },
              TOOL_SERVER,
              16,
              InstantSource.system()),
          server,
          new OfferedTools(new SimpleMeterRegistry()),
          limit,
          auditLog,
          tracing,
          identity,
          TOOL_SERVER);

  @Test
  void givenACall_whenEverythingAdmits_thenTheChecksRunInTheDesignsOrder() {
    // Act
    Answer answer = call(ERIC, "search_minutes", "{\"query\":\"budget\"}");

    // Assert
    assertThat(journal)
        .containsExactly("buffer", "key", "person", "exchange", "list", "limit", "call");
    assertThat(result(answer).path("isError").asBoolean()).isFalse();
  }

  @Test
  void givenAFullBuffer_whenCalled_thenAuditUnavailableAndTheJournalHoldsBufferAlone() {
    // Arrange: failing closed, the pod cannot keep another line
    accepting = false;

    // Act
    Throwable thrown = catchThrowable(() -> call(ERIC, "search_minutes", "{}"));

    // Assert: no call without its record, so nothing is asked of anyone
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(journal).containsExactly("buffer");
    assertThat(audit.lines()).isEmpty();
  }

  static Stream<Arguments> refusedPeople() {
    return Stream.of(
        arguments(named("a person without a role", JASMINE), "role"),
        arguments(named("a machine client's own token", REPORTING), "client"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusedPeople")
  void givenAPersonRefused_whenCalled_thenTheEmptyResultARefusalLineAndNoExchangeOrServer(
      Jwt token, String reason) {
    // Act
    Answer answer = call(token, "search_minutes", "{\"query\":\"budget\"}");

    // Assert: the bytes a server's answer with nothing left would have, so the borrower cannot
    // tell the two apart; the identity provider and the server never learn the person tried
    String empty = ConnectorResults.empty("search_minutes", TOOL_SERVER);
    JsonNode result = result(answer);
    assertThat(result.path("isError").asBoolean()).isFalse();
    assertThat(result.path("content").path(0).path("text").asString()).isEqualTo(empty);
    assertThat(result.path("structuredContent")).isEqualTo(JSON.readTree(empty));
    assertThat(journal).containsExactly("buffer", "key", "person");
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.path("event").asString()).isEqualTo("refusal");
          assertThat(line.path("reason").asString()).isEqualTo(reason);
          assertThat(line.path("tool_server").asString()).isEqualTo(TOOL_SERVER);
          assertThat(line.path("borrower").path("airlock").asString()).isEqualTo("workforce-cost");
          assertThat(line.path("tools").path(0).path("name").asString())
              .isEqualTo("search_minutes");
          assertThat(line.path("tools").path(0).path("args"))
              .isEqualTo(JSON.readTree("{\"query\":\"budget\"}"));
        });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusedPeople")
  void givenAPersonRefused_whenListed_thenNoToolsAndNothingAsked(Jwt token, String reason) {
    // Act
    Answer answer = entry.list(CONNECTOR, ENTRY, BORROWER, token, list());

    // Assert: a list leaves no line, so neither the buffer nor the key is asked
    assertThat(result(answer).path("tools")).isEqualTo(JSON.readTree("[]"));
    assertThat(JSON.readTree(((Answer.Json) answer).body()).path("id").asInt()).isEqualTo(2);
    assertThat(journal).containsExactly("person");
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenAPersonAdmitted_whenListed_thenTheOfferedToolsAsTheServerGaveThem() {
    // Act
    Answer answer = entry.list(CONNECTOR, ENTRY, BORROWER, ERIC, list());

    // Assert: in the lending's order, each with the server's description and input schema alone
    JsonNode tools = result(answer).path("tools");
    assertThat(tools)
        .containsExactly(
            JSON.readTree(
                "{\"name\":\"search_minutes\",\"description\":\"Searches the board's minutes.\","
                    + "\"inputSchema\":"
                    + SCHEMA
                    + "}"),
            JSON.readTree(
                "{\"name\":\"read_minute\",\"description\":\"Returns the text of one minute.\","
                    + "\"inputSchema\":"
                    + SCHEMA
                    + "}"));
    assertThat(LISTED.getFirst().inputSchema()).isEqualTo(JSON.readTree(SCHEMA));
    assertThat(journal).containsExactly("person", "exchange", "list");
    assertThat(audit.lines()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = ConnectorError.class,
      names = {"EXCHANGE_REFUSED", "EXCHANGE_UNREACHABLE"})
  void givenAFailedExchange_whenCalled_thenAFailedCallWithItsWordAndNoServerRequest(
      ConnectorError error) {
    // Arrange
    exchanged = new TokenExchange.Failed(error);

    // Act
    Answer answer = call(ERIC, "search_minutes", "{\"query\":\"budget\"}");

    // Assert: the entry's fixed sentence; nothing was sent, so the line holds no arguments, and no
    // description, since the call failed before the list
    JsonNode result = result(answer);
    assertThat(result.path("isError").asBoolean()).isTrue();
    assertThat(result.path("content").path(0).path("text").asString()).isEqualTo(error.sentence());
    assertThat(journal).containsExactly("buffer", "key", "person", "exchange");
    JsonNode call = failedCall(error);
    assertThat(call.path("args").isNull()).isTrue();
    assertThat(call.path("description_hash").isNull()).isTrue();
    assertThat(outcomeOf("token exchange")).isEqualTo(error.json());
  }

  @ParameterizedTest
  @EnumSource(
      value = ConnectorError.class,
      names = {"SERVER_UNREACHABLE", "SERVER_FAILED"})
  void givenAFailedList_whenCalledOrListed_thenServerUnreachableOrServerFailed(
      ConnectorError error) {
    // Arrange
    server.listing = new ListFailed(error);

    // Act
    Answer called = call(ERIC, "search_minutes", "{\"query\":\"budget\"}");
    Answer listed = entry.list(CONNECTOR, ENTRY, BORROWER, ERIC, list());

    // Assert: the call was never sent, so its line holds no arguments and no description
    JsonNode result = result(called);
    assertThat(result.path("isError").asBoolean()).isTrue();
    assertThat(result.path("content").path(0).path("text").asString()).isEqualTo(error.sentence());
    JsonNode call = failedCall(error);
    assertThat(call.path("args").isNull()).isTrue();
    assertThat(call.path("description_hash").isNull()).isTrue();
    assertThat(listed).isEqualTo(new Answer.Error(DoorErrors.toolsUnlisted(error.sentence())));
    assertThat(journal).doesNotContain("limit", "call");
    assertThat(outcomeOf("tool server list")).isEqualTo(error.json());
  }

  static Stream<Arguments> toolsNotOffered() {
    return Stream.of(
        arguments(named("without the read-only mark", "unmarked_search")),
        arguments(named("not lent to the borrower", "not_lent_search")),
        arguments(named("not the version's", "other_search")),
        arguments(named("of no shape the protocol has", "invalid_search")),
        arguments(named("not listed by the server", "unlisted_search")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("toolsNotOffered")
  void givenAToolNotOffered_whenCalled_thenUnknownToolARefusalLineReasonToolAndNoCall(String tool) {
    // Act
    Answer answer = call(ERIC, tool, "{\"query\":\"budget\"}");

    // Assert: one sentence whatever the cause, and nothing of the limit taken
    assertThat(answer).isEqualTo(new Answer.Error(DoorErrors.unknownTool(tool)));
    assertThat(journal).containsExactly("buffer", "key", "person", "exchange", "list");
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.path("event").asString()).isEqualTo("refusal");
          assertThat(line.path("reason").asString()).isEqualTo("tool");
          assertThat(line.path("tools").path(0).path("name").asString()).isEqualTo(tool);
        });
  }

  @Test
  void givenAPersonPastTheLimit_whenCalled_thenLimitReachedARefusalLineReasonLimitAndNoCall() {
    // Arrange: eric's calls of the last minute, through any borrower or the door
    for (int i = 0; i < CALLS_PER_MINUTE; i++) {
      limit.tryAcquire("u-eric");
    }
    journal.clear();

    // Act
    Answer answer = call(ERIC, "search_minutes", "{\"query\":\"budget\"}");

    // Assert
    assertThat(answer).isEqualTo(new Answer.Error(DoorErrors.limitReached(CALLS_PER_MINUTE)));
    assertThat(journal).containsExactly("buffer", "key", "person", "exchange", "list", "limit");
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.path("event").asString()).isEqualTo("refusal");
          assertThat(line.path("reason").asString()).isEqualTo("limit");
          assertThat(line.path("tool_server").asString()).isEqualTo(TOOL_SERVER);
        });
  }

  static Stream<Arguments> failuresOfTheCall() {
    return Stream.of(
        arguments(
            named("no answer in time", new CallFailed(ConnectorError.SERVER_UNREACHABLE)),
            ConnectorError.SERVER_UNREACHABLE),
        arguments(
            named("a status other than 200", new CallFailed(ConnectorError.SERVER_FAILED)),
            ConnectorError.SERVER_FAILED),
        arguments(
            named("a JSON-RPC error", new CallFailed(ConnectorError.SERVER_ERROR)),
            ConnectorError.SERVER_ERROR),
        arguments(
            named(
                "a result marked as an error",
                new Answered(
                    JSON.readTree(
                        "{\"content\":[{\"type\":\"text\",\"text\":\""
                            + SERVER_ERROR_TEXT
                            + ": the index is offline\"}],\"isError\":true}"))),
            ConnectorError.SERVER_ERROR),
        arguments(
            named(
                "a result of no shape the protocol has",
                new Answered(JSON.readTree("{\"content\":\"" + SERVER_ERROR_TEXT + "\"}"))),
            ConnectorError.UNREADABLE),
        arguments(
            named("an answer past the bound", new CallFailed(ConnectorError.TOO_LARGE)),
            ConnectorError.TOO_LARGE));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("failuresOfTheCall")
  void
      givenEachFailureOfTheCallOrTheConversion_whenCalled_thenAFailedCallWithItsWordAndTheListedToolsHash(
          ToolServer.Called called, ConnectorError error) {
    // Arrange
    server.called = called;

    // Act
    Answer answer = call(ERIC, "search_minutes", "{\"query\":\"budget\"}");

    // Assert: the entry's fixed sentence and never the server's text; the line holds what was
    // sent and the tool as it was listed
    JsonNode result = result(answer);
    assertThat(result.path("isError").asBoolean()).isTrue();
    assertTheSentence(result, error);
    assertThat(((Answer.Json) answer).body().contains(SERVER_ERROR_TEXT)).isFalse();
    JsonNode call = failedCall(error);
    assertThat(call.path("args")).isEqualTo(JSON.readTree("{\"query\":\"budget\"}"));
    assertThat(call.path("description_hash").asString())
        .isEqualTo(hashOf(LISTED.getFirst()))
        .hasSize(64);
    assertThat(call.path("rows").isNull()).isTrue();
    assertThat(call.path("passages").isNull()).isTrue();
    assertThat(call.path("rows_hash").isNull()).isTrue();
    assertThat(server.sent).isEqualTo(Map.of("query", "budget"));
    assertThat(outcomeOf("tool search_minutes")).isEqualTo(error.json());
  }

  @Test
  void
      givenAnAnswerWhoseConversionThrows_whenCalled_thenAFailedCallUnreadableWithItsLineAndItsTypeAloneLogged(
          CapturedOutput output) {
    // Arrange: an answer that throws as it is read, its message quoting the server's text, as a
    // reader the conversion trusts could
    server.called =
        new Answered(
            mock(
                JsonNode.class,
                invocation -> {
                  throw new IllegalStateException(SERVER_ERROR_TEXT + ": the answer broke");
                }));

    // Act
    Answer answer = call(ERIC, "search_minutes", "{\"query\":\"budget\"}");

    // Assert: the call keeps its record, unreadable, with what was sent and the tool as listed
    JsonNode result = result(answer);
    assertThat(result.path("isError").asBoolean()).isTrue();
    assertTheSentence(result, ConnectorError.UNREADABLE);
    JsonNode call = failedCall(ConnectorError.UNREADABLE);
    assertThat(call.path("args")).isEqualTo(JSON.readTree("{\"query\":\"budget\"}"));
    assertThat(call.path("description_hash").asString()).isEqualTo(hashOf(LISTED.getFirst()));
    assertThat(outcomeOf("tool search_minutes")).isEqualTo(ConnectorError.UNREADABLE.json());
    // What broke is named by its type alone: its message may quote the server's text
    assertThat(output.getAll().contains("IllegalStateException"))
        .as("what broke, by its type, in the log")
        .isTrue();
    assertThat(output.getAll().contains(SERVER_ERROR_TEXT))
        .as("the server's text in the log")
        .isFalse();
  }

  @Test
  void
      givenACallThatThrowsAsItIsSent_whenCalled_thenAFailedCallServerFailedWithItsArgumentsAndTheLimitTaken(
          CapturedOutput output) {
    // Arrange: the server's client breaks as it sends, its message quoting the server's text, as a
    // client the entry trusts could
    server.broken = new IllegalStateException(SERVER_ERROR_TEXT + ": the client broke");

    // Act
    Answer answer = call(ERIC, "search_minutes", "{\"query\":\"budget\"}");

    // Assert: no 500 and no call without its record. The call may have gone out, so its line keeps
    // what was sent, and it took the limit as a sent call does
    JsonNode result = result(answer);
    assertThat(result.path("isError").asBoolean()).isTrue();
    assertTheSentence(result, ConnectorError.SERVER_FAILED);
    JsonNode call = failedCall(ConnectorError.SERVER_FAILED);
    assertThat(call.path("args")).isEqualTo(JSON.readTree("{\"query\":\"budget\"}"));
    assertThat(call.path("description_hash").asString()).isEqualTo(hashOf(LISTED.getFirst()));
    assertThat(journal)
        .containsExactly("buffer", "key", "person", "exchange", "list", "limit", "call");
    assertThat(outcomeOf("tool search_minutes")).isEqualTo(ConnectorError.SERVER_FAILED.json());
    assertThat(output.getAll().contains("IllegalStateException"))
        .as("what broke, by its type, in the log")
        .isTrue();
    assertThat(output.getAll().contains(SERVER_ERROR_TEXT))
        .as("the server's text in the log")
        .isFalse();
  }

  @Test
  void givenArgumentsDeeperThanTheLineHolds_whenRead_thenRefusedAsMalformedBeforeTheEntry() {
    // Act
    Throwable refused = catchThrowable(() -> DoorRequest.parse(callBody(nested(DEEPEST + 1))));

    // Assert: the lending entry's reading refuses them as a body that is no call, so the entry
    // never sees such a call, whatever the pod's lines are written with
    assertThat(refused).isInstanceOf(DoorRequest.Malformed.class);
    assertThat(((DoorRequest.Malformed) refused).status()).isEqualTo(400);
    assertThat(((DoorRequest.Malformed) refused).error()).isEqualTo(DoorErrors.INVALID_PARAMS);
  }

  @Test
  void givenACallWhoseLineCannotBeWritten_whenCalled_thenRefusedBeforeAnythingAndNoLine(
      CapturedOutput output) {
    // Arrange: a call the reading would not give, its arguments one level deeper than the line
    // holds, built as a request; it stands for any call whose line cannot be written
    DoorRequest unwritable =
        new DoorRequest(
            3,
            DoorRequest.TOOLS_CALL,
            "search_minutes",
            JSON.readValue(nested(DEEPEST + 1), new TypeReference<Map<String, Object>>() {}),
            false,
            null);

    // Act
    Answer answer = entry.call(CONNECTOR, ENTRY, BORROWER, ERIC, unwritable, Instant.now());

    // Assert: its line could not be written, so nothing is asked or counted, and no line is left
    assertThat(journal).isEmpty();
    assertThat(server.sent).isNull();
    assertThat(audit.lines()).isEmpty();
    assertThat(answer).isEqualTo(new Answer.Malformed(DoorErrors.INVALID_PARAMS));
    // The refusal is seen, by what broke the line's writing alone, never its message
    assertThat(
            output
                .getAll()
                .lines()
                .anyMatch(logged ->
                    logged.contains("a call's line for records/archive cannot be written")
                        && logged.contains("(StreamConstraintsException)")))
        .as("the refusal's warning, naming what broke by its type")
        .isTrue();
    assertThat(output.getAll().contains("{\"a\":{\"a\":")).as("the arguments in the log").isFalse();
  }

  @Test
  void givenTheDeepestArgumentsTheLineHolds_whenCalled_thenSentAndTheirLineWritten() {
    // Act
    Answer answer = call(ERIC, "search_minutes", nested(DEEPEST));

    // Assert: the bound is where the line stops being writable, and no shallower
    assertThat(result(answer).path("isError").asBoolean()).isFalse();
    assertThat(journal).contains("call");
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.path("event").asString()).isEqualTo("tool_call");
          assertThat(line.path("tools").path(0).path("args").isObject()).isTrue();
        });
  }

  static Stream<Arguments> answers() {
    return Stream.of(
        arguments(named("records", ROWS), "rows", 2),
        arguments(named("text", PASSAGES), "passages", 1));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answers")
  void givenAnAnsweredCall_whenCalled_thenTheConvertedResultAndALineWithRowsOrPassages(
      String answered, String kind, int count) {
    // Arrange
    server.called = new Answered(JSON.readTree(answered));
    ConnectorResults.Converted expected =
        ConnectorResults.convert("search_minutes", TOOL_SERVER, JSON.readTree(answered));
    String text =
        switch (expected) {
          case ConnectorResults.Rows rows -> rows.text();
          case ConnectorResults.Passages passages -> passages.text();
          case ConnectorResults.Failed failed -> throw new AssertionError(failed.error());
        };
    String rowsHash =
        switch (expected) {
          case ConnectorResults.Rows rows -> rows.rowsHash();
          case ConnectorResults.Passages passages -> passages.rowsHash();
          case ConnectorResults.Failed failed -> throw new AssertionError(failed.error());
        };

    // Act
    Answer answer = call(ERIC, "search_minutes", "{\"query\":\"budget\"}");

    // Assert: the result an asking pod already reads, and the line's provenance of it
    JsonNode result = result(answer);
    assertThat(result.path("isError").asBoolean()).isFalse();
    assertThat(result.path("content").path(0).path("text").asString()).isEqualTo(text);
    assertThat(result.path("structuredContent")).isEqualTo(JSON.readTree(text));
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.path("event").asString()).isEqualTo("tool_call");
          assertThat(line.path("outcome").asString()).isEqualTo("answered");
          assertThat(line.path("tool_server").asString()).isEqualTo(TOOL_SERVER);
          assertThat(line.path("borrower").path("airlock").asString()).isEqualTo("workforce-cost");
          JsonNode call = line.path("tools").path(0);
          assertThat(call.path(kind).asInt()).isEqualTo(count);
          assertThat(call.path(kind.equals("rows") ? "passages" : "rows").isNull()).isTrue();
          assertThat(call.path("rows_hash").asString()).isEqualTo(rowsHash);
          assertThat(call.path("truncated").asBoolean()).isFalse();
          assertThat(call.path("description_hash").asString()).isEqualTo(hashOf(LISTED.getFirst()));
          assertThat(call.path("args")).isEqualTo(JSON.readTree("{\"query\":\"budget\"}"));
          assertThat(call.path("data_source").asString()).isEqualTo(TOOL_SERVER);
          assertThat(call.path("error").isNull()).isTrue();
        });
    // Its spans: counts and outcomes, under the request's root
    assertThat(outcomeOf("token exchange")).isEqualTo("exchanged");
    Observation.Context list = span("tool server list");
    assertThat(tag(list, "aisolate.outcome")).isEqualTo("listed");
    assertThat(tag(list, "aisolate.tools.listed")).isEqualTo("6");
    assertThat(tag(list, "aisolate.tools.offered")).isEqualTo("2");
    assertThat(tag(list, "aisolate.pages")).isEqualTo("1");
    Observation.Context tool = span("tool search_minutes");
    assertThat(tag(tool, "aisolate.outcome")).isEqualTo("answered");
    assertThat(tag(tool, "aisolate.tool_server")).isEqualTo(TOOL_SERVER);
    assertThat(tag(tool, "aisolate." + kind)).isEqualTo(String.valueOf(count));
  }

  /** The tool server: answers what a test sets, and keeps what it was sent. */
  private final class FakeServer implements ToolServer {

    Listing listing = new Listed(LISTED, 1, false);

    Called called = new Answered(JSON.readTree(ROWS));

    /** What the call throws, as it is sent, when a test sets it; null: it answers. */
    RuntimeException broken;

    Map<String, Object> sent;

    @Override
    public Listing list(Grant grant) {
      journal.add("list");
      return listing;
    }

    @Override
    public Called call(Grant grant, String tool, Map<String, Object> arguments) {
      journal.add("call");
      sent = arguments;
      if (broken != null) {
        throw broken;
      }
      return called;
    }
  }

  private Answer call(Jwt token, String tool, String arguments) {
    return entry.call(
        CONNECTOR,
        ENTRY,
        BORROWER,
        token,
        DoorRequest.parse(
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\""
                + tool
                + "\",\"arguments\":"
                + arguments
                + "}}"),
        Instant.now());
  }

  /** A call of search_minutes with those arguments, as the borrower sends it. */
  private static String callBody(String arguments) {
    return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":"
        + "\"search_minutes\",\"arguments\":"
        + arguments
        + "}}";
  }

  /** Arguments that many objects deep: {@code {"a":{"a":…{"a":1}…}}}. */
  private static String nested(int depth) {
    return "{\"a\":".repeat(depth) + "1" + "}".repeat(depth);
  }

  private static DoorRequest list() {
    return DoorRequest.parse("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
  }

  /** The JSON-RPC result of an answer the entry wrote whole. */
  private static JsonNode result(Answer answer) {
    assertThat(answer).isInstanceOf(Answer.Json.class);
    return JSON.readTree(((Answer.Json) answer).body()).path("result");
  }

  /**
   * The answer's text is the entry's fixed sentence for that word: compared as a boolean, since a
   * text that is not the sentence may be what the server wrote, which a failure must not print.
   */
  private static void assertTheSentence(JsonNode result, ConnectorError error) {
    assertThat(result.path("content").path(0).path("text").asString().equals(error.sentence()))
        .as("the answer's text is the fixed sentence for %s", error.json())
        .isTrue();
  }

  /** The one line, a failed call's, with that word: its call's entry. */
  private JsonNode failedCall(ConnectorError error) {
    // A count, never the lines: a line that should not be there may hold what the server wrote
    assertThat(audit.events().size()).as("lines written").isEqualTo(1);
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("event").asString()).isEqualTo("tool_call");
    assertThat(line.path("outcome").asString()).isEqualTo("error");
    assertThat(line.path("tool_server").asString()).isEqualTo(TOOL_SERVER);
    JsonNode call = line.path("tools").path(0);
    assertThat(call.path("error").asString()).isEqualTo(error.json());
    assertThat(call.path("data_source").asString()).isEqualTo(TOOL_SERVER);
    return call;
  }

  private Observation.Context span(String name) {
    return spans.stream()
        .filter(span -> name.equals(span.getContextualName()))
        .findFirst()
        .orElseThrow(() ->
            new AssertionError(
                "no span "
                    + name
                    + " among "
                    + spans.stream().map(Observation.Context::getContextualName).toList()));
  }

  private String outcomeOf(String name) {
    return tag(span(name), "aisolate.outcome");
  }

  private static String tag(Observation.Context span, String key) {
    KeyValue value = span.getHighCardinalityKeyValue(key);
    return value == null ? null : value.getValue();
  }

  private static String hashOf(ListedTool tool) {
    return DescriptionHash.of(tool.name(), tool.description(), tool.inputSchema());
  }

  private static ListedTool listed(
      String name, String description, String inputSchema, String annotations) {
    return new ListedTool(
        name,
        JSON.readTree(JSON.writeValueAsString(description)),
        JSON.readTree(inputSchema),
        annotations == null ? null : JSON.readTree(annotations));
  }

  /** A validated token as Spring Security hands it over. */
  private static Jwt token(String sub, String email, String azp, String... roles) {
    Jwt.Builder token =
        Jwt.withTokenValue(sub + "-token")
            .header("alg", "RS256")
            .subject(sub)
            .claim("azp", azp)
            .claim("realm_access", Map.of("roles", List.of(roles)))
            .expiresAt(Instant.now().plus(Duration.ofMinutes(5)));
    if (email != null) {
      token.claim("email", email);
    }
    return token.build();
  }
}
