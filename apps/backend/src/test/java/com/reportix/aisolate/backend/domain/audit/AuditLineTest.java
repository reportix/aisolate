package com.reportix.aisolate.backend.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.support.SealedLines;
import com.reportix.aisolate.config.AuditText;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the ingest takes for an audit line: in a sealing install a sealed one, whole, and nothing
 * that says or carries its text in clear; in a development install a clear one too, when it says
 * so; of each event, the outcomes it has. A line stored before sealing still reads, as clear.
 */
class AuditLineTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  static Stream<String> cases() {
    return SealedLines.cases().stream();
  }

  @ParameterizedTest
  @MethodSource("cases")
  void givenASealedLineOfTheVectors_whenParsed_thenItsColumnsNameTheKeyAndTheMode(String caseId) {
    // Arrange
    String line = SealedLines.sealed(caseId);

    // Act
    AuditLine parsed = AuditLine.parse(line, AuditText.SEALED);

    // Assert: and the stored body gives the same columns again, which verify relies on
    assertThat(parsed.columns().textMode()).isEqualTo("sealed");
    assertThat(parsed.columns().keyId()).isEqualTo(SealedLines.keyId());
    assertThat(AuditLine.columnsOf(parsed.body())).isEqualTo(parsed.columns());
  }

  @Test
  void givenTheSealedToolCallLineOfTheVectors_whenParsed_thenAToolCallAnsweredAndSealed() {
    // Arrange: one call a client made at the door, its arguments sealed as an exchange's are
    String line = SealedLines.sealed("tool-call");

    // Act
    AuditLine.Columns columns = AuditLine.parse(line, AuditText.SEALED).columns();

    // Assert
    assertThat(columns.event()).isEqualTo("tool_call");
    assertThat(columns.outcome()).isEqualTo("answered");
    assertThat(columns.keyId()).isEqualTo(SealedLines.keyId());
    assertThat(columns.textMode()).isEqualTo("sealed");
  }

  @ParameterizedTest
  @ValueSource(strings = {"chat", "tool-call", "TOOL_CALL"})
  void givenASealedLineOfAnUnknownEvent_whenParsed_thenRefusedNamingTheThreeEvents(String event) {
    // Arrange
    String line = SealedLines.sealed("exchange", Map.of("event", event));

    // Act
    Throwable thrown = catchThrowable(() -> AuditLine.parse(line, AuditText.SEALED));

    // Assert
    assertRefused(thrown, "event: exchange, refusal, tool_call, gateway_request or gateway_answer");
  }

  @Test
  void givenALineStoredBeforeSealing_whenItsColumnsAreRead_thenClearAndWithoutAKey() {
    // Arrange: such a line names no mode, its text in place
    ObjectNode line = (ObjectNode) JSON.readTree(conformance("exchange.json").toFile());
    line.remove("text");

    // Act
    AuditLine.Columns columns = AuditLine.columnsOf(JSON.writeValueAsString(line));

    // Assert
    assertThat(columns.textMode()).isEqualTo("clear");
    assertThat(columns.keyId()).isNull();
  }

  static Stream<Arguments> linesNotSealed() {
    List<Arguments> lines = new ArrayList<>();
    for (String caseId : SealedLines.cases()) {
      lines.add(arguments(named(caseId + " in clear", SealedLines.clear(caseId))));
    }
    // Sealed in everything but the word: only text can be what refuses them
    lines.add(
        arguments(named("text clear", SealedLines.sealed("exchange", Map.of("text", "clear")))));
    lines.add(arguments(named("text missing", sealed("exchange", line -> line.remove("text")))));
    lines.add(
        arguments(named("text SEALED", SealedLines.sealed("exchange", Map.of("text", "SEALED")))));
    return lines.stream();
  }

  @ParameterizedTest
  @MethodSource("linesNotSealed")
  void givenASealingInstallAndALineThatIsNotSealed_whenParsed_thenRefused(String line) {
    // Arrange / Act
    Throwable thrown = catchThrowable(() -> AuditLine.parse(line, AuditText.SEALED));

    // Assert
    assertRefused(thrown, "text: sealed is required");
  }

  @Test
  void givenALentCallInClear_whenASealingInstallIsAsked_thenRefusedAsAnyClearLine()
      throws IOException {
    // Arrange: the lent call as a development install's pod writes it, its text after its
    // borrower: the conformance example, byte for byte. Such an install takes it, borrower and
    // all, so only the install's sealing can refuse it
    String line = SealedLines.clearMarked("tool-call-lent", Map.of());
    assertThat(line).isEqualTo(Files.readString(conformance("tool-call-lent.json")).strip());
    assertThat(JSON.readTree(AuditLine.parse(line, AuditText.CLEAR).body()).has("borrower"))
        .isTrue();

    // Act
    Throwable thrown = catchThrowable(() -> AuditLine.parse(line, AuditText.SEALED));

    // Assert
    assertRefused(thrown, "text: sealed is required");
  }

  static Stream<Arguments> textLeftOnASealedLine() {
    List<Arguments> lines = new ArrayList<>();
    for (String part : List.of("question", "answer", "grounding")) {
      lines.add(
          arguments(
              named(part + " with a value", sealed("exchange", line -> line.put(part, "78,000"))),
              part + ": not on a sealed line"));
      lines.add(
          arguments(
              named(part + " null", sealed("exchange", line -> line.putNull(part))),
              part + ": not on a sealed line"));
    }
    lines.add(
        arguments(
            named(
                "the first call's arguments",
                sealed("exchange", line -> tool(line, 0).putObject("args").put("entity", "hr.x"))),
            "tools[0].args: not on a sealed line"));
    lines.add(
        arguments(
            named(
                "the first call's arguments null",
                sealed("exchange", line -> tool(line, 0).putNull("args"))),
            "tools[0].args: not on a sealed line"));
    lines.add(
        arguments(
            named(
                "the third call's arguments",
                sealed("failed-call-between-two", line -> tool(line, 2).putObject("args"))),
            "tools[2].args: not on a sealed line"));
    // A line of the door seals its one call's arguments as an exchange seals each call's
    lines.add(
        arguments(
            named(
                "a tool_call line's arguments",
                sealed(
                    "tool-call",
                    line -> tool(line, 0).putObject("args").put("entity", "hr.compensation"))),
            "tools[0].args: not on a sealed line"));
    lines.add(
        arguments(
            named(
                "the arguments of a call the door refused",
                sealed(
                    "refusal-door",
                    line -> tool(line, 0).putObject("args").put("entity", "hr.compensation"))),
            "tools[0].args: not on a sealed line"));
    return lines.stream();
  }

  @ParameterizedTest
  @MethodSource("textLeftOnASealedLine")
  void givenASealedLineThatStillCarriesText_whenParsed_thenRefusedInEitherInstall(
      String line, String detail) {
    // Act / Assert: a development install takes sealed lines too, with the same checks, so a line
    // marked sealed never stores clear text under that mark. The field is named, its value is not
    for (AuditText install : AuditText.values()) {
      assertRefused(catchThrowable(() -> AuditLine.parse(line, install)), detail);
    }
  }

  static Stream<Arguments> malformedSeals() {
    return Stream.of(
        malformed("no sealed", line -> line.remove("sealed"), "sealed: an object is required"),
        malformed(
            "sealed a string",
            line -> line.put("sealed", "What is my gross salary?"),
            "sealed: an object is required"),
        malformed("v 2", line -> seal(line).put("v", 2), "sealed: v must be 1"),
        malformed("v \"1\"", line -> seal(line).put("v", "1"), "sealed: v must be 1"),
        malformed("no v", line -> seal(line).remove("v"), "sealed: v must be 1"),
        malformed(
            "a key id with a capital",
            line -> seal(line).put("key_id", "pk_00000000000000A1"),
            "sealed: key_id must be pk_ and 16 hex digits"),
        malformed(
            "a key id of 17 digits",
            line -> seal(line).put("key_id", "pk_00000000000000a11"),
            "sealed: key_id must be pk_ and 16 hex digits"),
        malformed(
            "no key id",
            line -> seal(line).remove("key_id"),
            "sealed: key_id must be pk_ and 16 hex digits"),
        malformed(
            "no wrapped key",
            line -> seal(line).remove("wrapped_key"),
            "sealed: wrapped_key must be a non-blank string"),
        malformed(
            "a blank wrapped key",
            line -> seal(line).put("wrapped_key", " "),
            "sealed: wrapped_key must be a non-blank string"),
        malformed(
            "a wrapped key that is no string",
            line -> seal(line).put("wrapped_key", 7),
            "sealed: wrapped_key must be a non-blank string"),
        malformed(
            "no parts", line -> seal(line).remove("parts"), "sealed: parts must be an object"),
        malformed(
            "parts an array",
            line -> seal(line).putArray("parts"),
            "sealed: parts must be an object"),
        malformed(
            "no parts.tools",
            line -> parts(line).remove("tools"),
            "sealed: parts.tools must be an array as long as tools"),
        malformed(
            "parts.tools an object",
            line -> parts(line).putObject("tools"),
            "sealed: parts.tools must be an array as long as tools"),
        malformed(
            "parts.tools shorter than tools",
            line -> parts(line).putArray("tools"),
            "sealed: parts.tools must be an array as long as tools"),
        malformed(
            "parts.tools longer than tools",
            line -> ((ArrayNode) parts(line).path("tools")).addNull(),
            "sealed: parts.tools must be an array as long as tools"),
        malformed(
            "no tools beside a tool's part",
            line -> line.remove("tools"),
            "sealed: parts.tools must be an array as long as tools"),
        // No tool entry to look for arguments in, so no count of calls the seal could match
        malformed(
            "tools an object holding arguments",
            line -> line.putObject("tools").putObject("args").put("entity", "hr.compensation"),
            "sealed: parts.tools must be an array as long as tools"),
        malformed(
            "a tool's part that is text",
            line -> parts(line).putArray("tools").add("{\"entity\":\"hr.compensation\"}"),
            "sealed: parts.tools[0] must be null or an object"),
        malformed(
            "a part that is text",
            line -> parts(line).put("question", "What is my gross salary?"),
            "sealed: parts.question must be an object"),
        malformed(
            "a part that is null",
            line -> parts(line).putNull("answer"),
            "sealed: parts.answer must be an object"));
  }

  private static Arguments malformed(String name, Consumer<ObjectNode> change, String detail) {
    return arguments(named(name, sealed("exchange", change)), detail);
  }

  @ParameterizedTest
  @MethodSource("malformedSeals")
  void givenASealedLineWhoseSealIsMalformed_whenParsed_thenRefusedInEitherInstall(
      String line, String detail) {
    // Act / Assert
    for (AuditText install : AuditText.values()) {
      assertRefused(catchThrowable(() -> AuditLine.parse(line, install)), detail);
    }
  }

  static Stream<Arguments> linesOfTheFourEvents() {
    List<Arguments> lines = new ArrayList<>();
    // Written before the model is called, a request line has no outcome yet
    lines.add(
        verdict("a request line", SealedLines.sealed("gateway-request"), "taken, outcome null"));
    lines.add(
        verdict(
            "a request line with an outcome",
            sealed("gateway-request", line -> line.put("outcome", "answered")),
            "400 outcome: none on a gateway_request"));
    lines.add(
        verdict(
            "a request line with a null outcome",
            sealed("gateway-request", line -> line.putNull("outcome")),
            "400 outcome: none on a gateway_request"));
    for (String outcome : List.of("answered", "upstream_error", "cut", "aborted", "timeout")) {
      lines.add(
          verdict(
              "an answer line, " + outcome,
              SealedLines.sealed("gateway-answer", Map.of("outcome", outcome)),
              "taken, outcome " + outcome));
    }
    lines.add(
        verdict(
            "an answer line, dont_know",
            SealedLines.sealed("gateway-answer", Map.of("outcome", "dont_know")),
            "400 outcome: answered, upstream_error, cut, aborted or timeout"));
    lines.add(
        verdict(
            "an answer line without an outcome",
            sealed("gateway-answer", line -> line.remove("outcome")),
            "400 outcome: answered, upstream_error, cut, aborted or timeout"));
    // An airlock's outcomes are as they were
    lines.add(
        verdict(
            "an exchange, upstream_error",
            SealedLines.sealed("exchange", Map.of("outcome", "upstream_error")),
            "400 outcome: answered, dont_know, refused or error"));
    lines.add(
        verdict(
            "a refusal, cut",
            SealedLines.sealed("refusal", Map.of("outcome", "cut")),
            "400 outcome: answered, dont_know, refused or error"));
    lines.add(
        verdict(
            "an exchange without an outcome",
            sealed("exchange", line -> line.remove("outcome")),
            "400 outcome: answered, dont_know, refused or error"));
    lines.add(
        verdict(
            "a line without an event",
            sealed("exchange", line -> line.remove("event")),
            "400 event: exchange, refusal, tool_call, gateway_request or gateway_answer"));
    lines.add(
        verdict(
            "an event no pod writes",
            SealedLines.sealed("gateway-answer", Map.of("event", "gateway_reply")),
            "400 event: exchange, refusal, tool_call, gateway_request or gateway_answer"));
    // Sealed in everything but the request left beside its part
    lines.add(
        verdict(
            "a request in clear",
            sealed(
                "gateway-request",
                line ->
                    line.set(
                        "request",
                        JSON.readTree(SealedLines.clear("gateway-request")).path("request"))),
            "400 request: not on a sealed line"));
    lines.add(
        verdict(
            "a request null",
            sealed("gateway-request", line -> line.putNull("request")),
            "400 request: not on a sealed line"));
    lines.add(
        verdict(
            "a request part that is text",
            sealed("gateway-request", line -> parts(line).put("request", "{\"model\":\"qwen\"}")),
            "400 sealed: parts.request must be an object"));
    // Each of a gateway's lines seals its own part and no other: a line whose seal says otherwise
    // is no line a pod writes
    lines.add(
        verdict(
            "a request line without its request part",
            sealed("gateway-request", line -> parts(line).remove("request")),
            "400 sealed: parts.request is required on a gateway_request"));
    lines.add(
        verdict(
            "an answer line without its answer part, as answer_too_large writes it",
            sealed("gateway-answer", line -> parts(line).remove("answer")),
            "taken, outcome answered"));
    for (String part : List.of("question", "answer", "grounding")) {
      lines.add(
          verdict(
              "a request line with a " + part + " part",
              sealed("gateway-request", line -> parts(line).set(part, parts(line).get("request"))),
              "400 sealed: parts." + part + ": none on a gateway_request"));
    }
    for (String part : List.of("question", "grounding", "request")) {
      lines.add(
          verdict(
              "an answer line with a " + part + " part",
              sealed("gateway-answer", line -> parts(line).set(part, parts(line).get("answer"))),
              "400 sealed: parts." + part + ": none on a gateway_answer"));
    }
    return lines.stream();
  }

  private static Arguments verdict(String name, String line, String verdict) {
    return arguments(named(name, line), verdict);
  }

  @ParameterizedTest
  @MethodSource("linesOfTheFourEvents")
  void givenALineOfAnEvent_whenParsed_thenTakenWithTheOutcomeItsEventHasOrRefused(
      String line, String expected) {
    // Arrange / Act
    String verdict;
    try {
      verdict = "taken, outcome " + AuditLine.parse(line, AuditText.SEALED).columns().outcome();
    } catch (AuditException refused) {
      verdict = refused.getStatus().value() + " " + refused.getMessage();
    }

    // Assert
    assertThat(verdict).isEqualTo(expected);
  }

  @Test
  void givenASealedLineWithoutAToolsKey_whenParsed_thenTakenWithNoToolPart() {
    // Arrange: the refusal called no tool; its parts.tools is [], which no tools at all needs too
    String line = sealed("refusal", l -> l.remove("tools"));

    // Act
    AuditLine parsed = AuditLine.parse(line, AuditText.SEALED);

    // Assert
    assertThat(JSON.readTree(parsed.body()).has("tools")).isFalse();
  }

  /** What became of a line: taken, with its mode and the question its body holds, or refused. */
  record Outcome(String textMode, String question, String refusal) {

    static Outcome taken(String textMode, String question) {
      return new Outcome(textMode, question, null);
    }

    static Outcome refused(String detail) {
      return new Outcome(null, null, "400 " + detail);
    }
  }

  static Stream<Arguments> installsAndLines() {
    String question = JSON.readTree(SealedLines.clear("exchange")).path("question").asString();
    String seal = JSON.readTree(SealedLines.sealed("exchange")).path("sealed").toString();
    return Stream.of(
        arguments(
            AuditText.SEALED,
            named("a sealed line", SealedLines.sealed("exchange")),
            Outcome.taken("sealed", null)),
        arguments(
            AuditText.SEALED,
            named("a clear line", clearLine(line -> {})),
            Outcome.refused("text: sealed is required")),
        arguments(
            AuditText.CLEAR,
            named("a clear line", clearLine(line -> {})),
            Outcome.taken("clear", question)),
        // Written before a switch to clear, by a pod that buffered it: kept
        arguments(
            AuditText.CLEAR,
            named("a sealed line", SealedLines.sealed("exchange")),
            Outcome.taken("sealed", null)),
        arguments(
            AuditText.CLEAR,
            named(
                "a clear line holding a seal",
                clearLine(line -> line.set("sealed", JSON.readTree(seal)))),
            Outcome.refused("sealed: not on a clear line")),
        // A key alone, as on a sealed line: its value null included
        arguments(
            AuditText.CLEAR,
            named("a clear line holding sealed null", clearLine(line -> line.putNull("sealed"))),
            Outcome.refused("sealed: not on a clear line")),
        // Sealed in everything but the word: clear lines carry no seal
        arguments(
            AuditText.CLEAR,
            named(
                "a sealed line saying clear",
                SealedLines.sealed("exchange", Map.of("text", "clear"))),
            Outcome.refused("sealed: not on a clear line")),
        // A line that does not say which it is is neither: as a pod from before sealing wrote it
        arguments(
            AuditText.CLEAR,
            named("a line without text", SealedLines.clear("exchange")),
            Outcome.refused("text: sealed or clear is required")),
        arguments(
            AuditText.CLEAR,
            named("a line saying Clear", clearLine(line -> line.put("text", "Clear"))),
            Outcome.refused("text: sealed or clear is required")),
        arguments(
            AuditText.CLEAR,
            named("a line whose text is null", clearLine(line -> line.putNull("text"))),
            Outcome.refused("text: sealed or clear is required")));
  }

  @ParameterizedTest
  @MethodSource("installsAndLines")
  void givenAnInstallAndALine_whenParsed_thenTakenOrRefused(
      AuditText install, String line, Outcome expected) {
    // Act
    Outcome outcome;
    try {
      AuditLine parsed = AuditLine.parse(line, install);
      JsonNode question = JSON.readTree(parsed.body()).path("question");
      outcome =
          Outcome.taken(
              parsed.columns().textMode(), question.isString() ? question.asString() : null);
    } catch (AuditException refused) {
      outcome = new Outcome(null, null, refused.getStatus().value() + " " + refused.getMessage());
    }

    // Assert
    assertThat(outcome).isEqualTo(expected);
  }

  static Stream<Arguments> gatewayLinesInClear() {
    List<Arguments> lines = new ArrayList<>();
    // A sealing install takes none: its gateways seal, as its airlocks do
    for (String caseId : List.of("gateway-request", "gateway-answer")) {
      lines.add(
          arguments(
              AuditText.SEALED,
              named(caseId + " in clear", clearGateway(caseId, line -> {})),
              "400 text: sealed is required"));
    }
    // A development install takes them as its gateways write them: the line's own text in place
    lines.add(
        arguments(
            AuditText.CLEAR,
            named("a request line", clearGateway("gateway-request", line -> {})),
            "taken, clear, qwen, its request kept"));
    lines.add(
        arguments(
            AuditText.CLEAR,
            named("an answer line", clearGateway("gateway-answer", line -> {})),
            "taken, clear, qwen, its answer kept"));
    lines.add(
        arguments(
            AuditText.CLEAR,
            named(
                "an answer line that delivered nothing, as answer_too_large writes it",
                clearGateway("gateway-answer", line -> line.putNull("answer"))),
            "taken, clear, qwen, its answer kept"));
    // Each of a gateway's lines holds its own text and no other, as its seal holds its own part
    lines.add(
        arguments(
            AuditText.CLEAR,
            named(
                "a request line without its request",
                clearGateway("gateway-request", line -> line.remove("request"))),
            "400 request: required on a gateway_request"));
    lines.add(
        arguments(
            AuditText.CLEAR,
            named(
                "a request line whose request is null",
                clearGateway("gateway-request", line -> line.putNull("request"))),
            "400 request: required on a gateway_request"));
    for (String field : List.of("question", "answer", "grounding")) {
      lines.add(
          arguments(
              AuditText.CLEAR,
              named(
                  "a request line holding " + field,
                  clearGateway("gateway-request", line -> line.put(field, "an exchange's text"))),
              "400 " + field + ": none on a gateway_request"));
    }
    for (String field : List.of("question", "grounding", "request")) {
      lines.add(
          arguments(
              AuditText.CLEAR,
              named(
                  "an answer line holding " + field,
                  clearGateway("gateway-answer", line -> line.putNull(field))),
              "400 " + field + ": none on a gateway_answer"));
    }
    return lines.stream();
  }

  @ParameterizedTest(name = "{0}: {1}")
  @MethodSource("gatewayLinesInClear")
  void givenAGatewayLineInClear_whenParsedInAnInstall_thenTakenAsWrittenOrRefused(
      AuditText install, String line, String expected) {
    // Act
    String verdict;
    try {
      AuditLine parsed = AuditLine.parse(line, install);
      String text = parsed.columns().event().equals("gateway_request") ? "request" : "answer";
      boolean kept = JSON.readTree(parsed.body()).path(text).equals(JSON.readTree(line).path(text));
      verdict =
          "taken, %s, %s, its %s %s"
              .formatted(
                  parsed.columns().textMode(),
                  parsed.columns().modelId(),
                  text,
                  kept ? "kept" : "changed");
    } catch (AuditException refused) {
      verdict = refused.getStatus().value() + " " + refused.getMessage();
    }

    // Assert
    assertThat(verdict).isEqualTo(expected);
  }

  private static void assertRefused(Throwable thrown, String detail) {
    assertThat(thrown).isInstanceOf(AuditException.class).hasMessage(detail);
    assertThat(((AuditException) thrown).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  /** The exchange as a pod of a development install writes it, after {@code change}. */
  private static String clearLine(Consumer<ObjectNode> change) {
    ObjectNode line = (ObjectNode) JSON.readTree(SealedLines.clearMarked("exchange", Map.of()));
    change.accept(line);
    return JSON.writeValueAsString(line);
  }

  /** The case's sealed line after {@code change}. */
  private static String sealed(String caseId, Consumer<ObjectNode> change) {
    ObjectNode line = (ObjectNode) JSON.readTree(SealedLines.sealed(caseId));
    change.accept(line);
    return JSON.writeValueAsString(line);
  }

  /** A gateway's line as a pod of a development install writes it, after {@code change}. */
  private static String clearGateway(String caseId, Consumer<ObjectNode> change) {
    ObjectNode line = (ObjectNode) JSON.readTree(SealedLines.clearMarked(caseId, Map.of()));
    change.accept(line);
    return JSON.writeValueAsString(line);
  }

  private static ObjectNode tool(ObjectNode line, int call) {
    return (ObjectNode) line.path("tools").path(call);
  }

  private static ObjectNode seal(ObjectNode line) {
    return (ObjectNode) line.path("sealed");
  }

  private static ObjectNode parts(ObjectNode line) {
    return (ObjectNode) seal(line).path("parts");
  }

  private static Path conformance(String file) {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return Path.of(cases, "audit", file);
  }
}
