package com.reportix.aisolate.airlock.infrastructure.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a pod refuses to start with (Decision 21): a connector's pod without its tool server's
 * variables, or with another tool server's id, or with an answer bound below one byte; any other
 * pod given a tool server's secret, which no other pod holds (design section 5.1). Each problem
 * names its variable, and never a value but the two ids that differ.
 */
class ConnectorConfigTest {

  /** The tool server's secret, recognisable in any message. */
  private static final String SECRET = "connector-client-secret-7Qm2vX9pLw4Rt8Zk";

  private static final String URL = "https://archive.internal.example/mcp";

  private static final String AUDIENCE = "archive-api";

  private static final List<String> OWN = List.of("aisolate");

  private static final AirlockDefinition CONNECTOR =
      version(new AirlockVersionDocument.Connector("archive"));

  private static final AirlockDefinition CHAT = version(null);

  @Test
  void givenAConnectorsPodWithEveryVariable_whenChecked_thenNoProblem() {
    // Act: no client id, so the pod's one audience names the exchange's client
    List<String> problems = ConnectorConfig.problems(List.of(CONNECTOR), every(null, 262_144), OWN);

    // Assert
    assertThat(problems).isEmpty();
  }

  static Stream<Arguments> withoutAVariable() {
    return Stream.of(
        without(
            "AISOLATE_CONNECTOR_TOOL_SERVER",
            new ConnectorProperties("", URL, AUDIENCE, null, SECRET, null, 262_144)),
        without(
            "AISOLATE_CONNECTOR_URL",
            new ConnectorProperties("archive", "", AUDIENCE, null, SECRET, null, 262_144)),
        without(
            "AISOLATE_CONNECTOR_AUDIENCE",
            new ConnectorProperties("archive", URL, null, null, SECRET, null, 262_144)),
        without(
            "AISOLATE_CONNECTOR_CLIENT_SECRET",
            new ConnectorProperties("archive", URL, AUDIENCE, null, " ", null, 262_144)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("withoutAVariable")
  void givenAConnectorsPodWithoutAVariable_whenChecked_thenTheProblemNamesIt(
      String variable, ConnectorProperties properties) {
    // Act
    List<String> problems = ConnectorConfig.problems(List.of(CONNECTOR), properties, OWN);

    // Assert: the variable, and none of the values given
    assertThat(problems)
        .singleElement()
        .satisfies(problem ->
            assertThat(problem)
                .startsWith(variable + " ")
                .doesNotContain(SECRET)
                .doesNotContain(URL)
                .doesNotContain(AUDIENCE));
  }

  @Test
  void givenAToolServerOtherThanTheBlocks_whenChecked_thenBothIdsNamed() {
    // Arrange: the tool server its version does not take its tools from
    ConnectorProperties properties =
        new ConnectorProperties("ledger", URL, AUDIENCE, null, SECRET, null, 262_144);

    // Act
    List<String> problems = ConnectorConfig.problems(List.of(CONNECTOR), properties, OWN);

    // Assert
    assertThat(problems)
        .singleElement()
        .satisfies(problem ->
            assertThat(problem)
                .startsWith("AISOLATE_CONNECTOR_TOOL_SERVER ")
                .contains("\"ledger\"")
                .contains("\"archive\"")
                .doesNotContain(SECRET));
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  void givenAMaxAnswerBytesBelowOne_whenChecked_thenRefused(long maxAnswerBytes) {
    // Act
    List<String> problems =
        ConnectorConfig.problems(List.of(CONNECTOR), every(null, maxAnswerBytes), OWN);

    // Assert
    assertThat(problems)
        .singleElement()
        .satisfies(problem ->
            assertThat(problem)
                .startsWith("AISOLATE_CONNECTOR_MAX_ANSWER_BYTES ")
                .doesNotContain(String.valueOf(maxAnswerBytes)));
  }

  @Test
  void givenNoClientIdAndTwoAudiences_whenChecked_thenTheClientIdIsRequired() {
    // Arrange: a pod accepting two audiences cannot tell which one is the exchange's client
    List<String> audiences = List.of("aisolate", "aisolate-reports");

    // Act
    List<String> problems =
        ConnectorConfig.problems(List.of(CONNECTOR), every(null, 262_144), audiences);
    List<String> named =
        ConnectorConfig.problems(List.of(CONNECTOR), every("aisolate", 262_144), audiences);

    // Assert
    assertThat(problems)
        .singleElement()
        .satisfies(problem ->
            assertThat(problem)
                .startsWith("AISOLATE_CONNECTOR_CLIENT_ID ")
                .doesNotContain("aisolate-reports"));
    assertThat(named).isEmpty();
  }

  @Test
  void givenAChatVersionsPodGivenTheSecret_whenChecked_thenRefused() {
    // Arrange: the secret alone, as a misrendered pod would be given it
    ConnectorProperties properties =
        new ConnectorProperties(null, null, null, null, SECRET, null, 262_144);

    // Act
    List<String> problems = ConnectorConfig.problems(List.of(CHAT), properties, OWN);
    List<String> without =
        ConnectorConfig.problems(
            List.of(CHAT), new ConnectorProperties(null, null, null, null, "", null, 262_144), OWN);

    // Assert: no other pod holds a tool server's secret
    assertThat(problems)
        .singleElement()
        .satisfies(problem ->
            assertThat(problem)
                .startsWith("AISOLATE_CONNECTOR_CLIENT_SECRET ")
                .doesNotContain(SECRET));
    assertThat(without).isEmpty();
  }

  @Test
  void givenTheProperties_whenPrinted_thenNoSecret() {
    // Act
    String printed = every("aisolate", 262_144).toString();

    // Assert: what a log line could hold of them, the secret's presence alone
    assertThat(printed).doesNotContain(SECRET).contains("archive").contains(URL);
  }

  private static ConnectorProperties every(String clientId, long maxAnswerBytes) {
    return new ConnectorProperties(
        "archive", URL, AUDIENCE, clientId, SECRET, null, maxAnswerBytes);
  }

  /** A row: the variable left out, empty or unset as the pod reads it, and the rest given. */
  private static Arguments without(String variable, ConnectorProperties properties) {
    return arguments(named(variable, variable), properties);
  }

  /** archive's v1: a connector of its tool server archive, or a chat version without a block. */
  private static AirlockDefinition version(AirlockVersionDocument.Connector connector) {
    return new AirlockDefinition(
        "archive",
        "v1",
        "",
        "3f1c0a9e2b7d",
        "records",
        "Archive",
        new AirlockDocument.Access(List.of("employee"), List.of()),
        connector == null ? "qwen" : null,
        List.of("search_minutes"),
        List.of(),
        List.of(),
        null,
        new AirlockDefinition.HandlerSelection(null, null, null, null),
        false,
        null,
        null,
        connector);
  }
}
