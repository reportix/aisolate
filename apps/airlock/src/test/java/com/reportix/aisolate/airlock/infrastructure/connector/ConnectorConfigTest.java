package com.reportix.aisolate.airlock.infrastructure.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.connector.ConnectorEntry;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.DiscoveredAirlock;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.env.MapPropertySource;

/**
 * What a pod refuses to start with (Decision 21): a connector's pod without its tool server's
 * variables, or with another tool server's id, or with an answer bound below one byte; any other
 * pod given one of a tool server's variables, which only a connector's pod is given, its secret
 * above all (design section 5.1). Each problem names its variable, and never a value but the two
 * ids that differ; and the check stops the pod's start.
 */
class ConnectorConfigTest {

  /** The tool server's secret, recognisable in any message. */
  private static final String SECRET = "connector-client-secret-7Qm2vX9pLw4Rt8Zk";

  private static final String URL = "https://archive.internal.example/mcp";

  private static final String AUDIENCE = "archive-api";

  private static final String CLIENT_ID = "archive-exchange";

  private static final String TOKEN_URI =
      "https://login.internal.example/realms/users/protocol/openid-connect/token";

  private static final List<String> OWN = List.of("aisolate");

  private static final AirlockDefinition CONNECTOR =
      version(new AirlockVersionDocument.Connector("archive"));

  private static final AirlockDefinition CHAT = version(null);

  /**
   * A chat version's pod as it starts: the variables bound through the pod's {@code
   * application.properties}, its documents serving the chat version, its one audience.
   */
  private final ApplicationContextRunner pod =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(ChatPod.class, ConnectorConfig.class);

  @Configuration
  @EnableConfigurationProperties(ConnectorProperties.class)
  static class ChatPod {

    @Bean
    AirlockCatalog airlocks() {
      return new AirlockCatalog() {
        @Override
        public Optional<AirlockDefinition> findAirlock(String id, String version) {
          return Optional.empty();
        }

        @Override
        public List<DiscoveredAirlock> listAirlocks() {
          return List.of();
        }

        @Override
        public List<AirlockDefinition> served() {
          return List.of(CHAT);
        }

        @Override
        public String revision() {
          return null;
        }
      };
    }

    @Bean
    OAuth2ResourceServerProperties resourceServer() {
      OAuth2ResourceServerProperties resourceServer = new OAuth2ResourceServerProperties();
      resourceServer.getJwt().setAudiences(OWN);
      return resourceServer;
    }
  }

  @Test
  void givenAConnectorsPodWithEveryVariable_whenChecked_thenNoProblem() {
    // Act: no client id, so the pod's one audience names the exchange's client
    List<String> problems = ConnectorConfig.problems(List.of(CONNECTOR), every(null, 262_144), OWN);

    // Assert
    assertThat(shown(problems)).isEmpty();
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
    assertThat(shown(problems)).singleElement().asString().startsWith(variable + " ");
    assertThat(problems.getFirst().contains(SECRET)).as("the secret in the problem").isFalse();
    assertThat(problems.getFirst().contains(URL)).as("the address in the problem").isFalse();
    assertThat(problems.getFirst().contains(AUDIENCE)).as("the audience in the problem").isFalse();
  }

  @Test
  void givenAToolServerOtherThanTheBlocks_whenChecked_thenBothIdsNamed() {
    // Arrange: the tool server its version does not take its tools from
    ConnectorProperties properties =
        new ConnectorProperties("ledger", URL, AUDIENCE, null, SECRET, null, 262_144);

    // Act
    List<String> problems = ConnectorConfig.problems(List.of(CONNECTOR), properties, OWN);

    // Assert
    assertThat(shown(problems))
        .singleElement()
        .asString()
        .startsWith("AISOLATE_CONNECTOR_TOOL_SERVER ")
        .contains("\"ledger\"")
        .contains("\"archive\"");
    assertThat(problems.getFirst().contains(SECRET)).as("the secret in the problem").isFalse();
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  void givenAMaxAnswerBytesBelowOne_whenChecked_thenRefused(long maxAnswerBytes) {
    // Act
    List<String> problems =
        ConnectorConfig.problems(List.of(CONNECTOR), every(null, maxAnswerBytes), OWN);

    // Assert
    assertThat(shown(problems))
        .singleElement()
        .asString()
        .startsWith("AISOLATE_CONNECTOR_MAX_ANSWER_BYTES ")
        .doesNotContain(String.valueOf(maxAnswerBytes));
  }

  @ParameterizedTest
  @ValueSource(strings = {"aisolate", "aisolate-reports"})
  void givenTheToolServersAudienceOneThePodAccepts_whenChecked_thenRefusedNamingTheVariables(
      String audience) {
    // Arrange: every token exchanged for it would name an audience an airlock takes, which the
    // exchange refuses, so every call would fail
    List<String> audiences = List.of("aisolate", "aisolate-reports");
    ConnectorProperties properties =
        new ConnectorProperties("archive", URL, audience, CLIENT_ID, SECRET, null, 262_144);

    // Act
    List<String> problems = ConnectorConfig.problems(List.of(CONNECTOR), properties, audiences);

    // Assert: the variables, and no value
    assertThat(shown(problems))
        .singleElement()
        .asString()
        .startsWith("AISOLATE_CONNECTOR_AUDIENCE ")
        .contains("spring.security.oauth2.resourceserver.jwt.audiences");
    assertThat(problems.getFirst().contains(SECRET)).as("the secret in the problem").isFalse();
    assertThat(problems.getFirst().contains(audience)).as("the audience in the problem").isFalse();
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
    assertThat(shown(problems))
        .singleElement()
        .asString()
        .startsWith("AISOLATE_CONNECTOR_CLIENT_ID ")
        .doesNotContain("aisolate-reports");
    assertThat(shown(named)).isEmpty();
  }

  static Stream<Arguments> aConnectorsVariable() {
    return Stream.of(
        given(
            "AISOLATE_CONNECTOR_TOOL_SERVER",
            "archive",
            new ConnectorProperties("archive", null, null, null, null, null, 262_144)),
        given(
            "AISOLATE_CONNECTOR_URL",
            URL,
            new ConnectorProperties(null, URL, null, null, null, null, 262_144)),
        given(
            "AISOLATE_CONNECTOR_AUDIENCE",
            AUDIENCE,
            new ConnectorProperties(null, null, AUDIENCE, null, null, null, 262_144)),
        given(
            "AISOLATE_CONNECTOR_CLIENT_ID",
            CLIENT_ID,
            new ConnectorProperties(null, null, null, CLIENT_ID, null, null, 262_144)),
        given(
            "AISOLATE_CONNECTOR_CLIENT_SECRET",
            SECRET,
            new ConnectorProperties(null, null, null, null, SECRET, null, 262_144)),
        given(
            "AISOLATE_CONNECTOR_TOKEN_URI",
            TOKEN_URI,
            new ConnectorProperties(null, null, null, null, null, TOKEN_URI, 262_144)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("aConnectorsVariable")
  void givenAChatVersionsPodGivenAConnectorsVariable_whenChecked_thenRefusedNamingItAndNoValue(
      String variable, String value, ConnectorProperties properties) {
    // Act: one variable alone, as a misrendered pod would be given it
    List<String> problems = ConnectorConfig.problems(List.of(CHAT), properties, OWN);

    // Assert: no pod but a connector's is given a tool server's variables, so no other pod builds
    // a connector's entry, and none holds its secret
    assertThat(shown(problems))
        .singleElement()
        .asString()
        .startsWith(variable + " is given to a pod that serves no");
    assertThat(problems.getFirst().contains(value))
        .as("the variable's value in the problem")
        .isFalse();
  }

  @Test
  void givenAChatVersionsPodGivenNoneOfTheConnectorsVariables_whenChecked_thenNoProblem() {
    // Act: as the controller renders a chat version's pod, the answer's bound at its default
    List<String> problems =
        ConnectorConfig.problems(
            List.of(CHAT), new ConnectorProperties(null, null, null, null, "", null, 262_144), OWN);

    // Assert
    assertThat(shown(problems)).isEmpty();
  }

  @Test
  void
      givenAChatVersionsPodGivenAToolServerAndItsSecret_whenItStarts_thenTheStartStopsNamingBoth() {
    // Arrange
    ApplicationContextRunner chat =
        pod.withInitializer(
            variables(
                Map.of(
                    "AISOLATE_CONNECTOR_TOOL_SERVER",
                    "archive",
                    "AISOLATE_CONNECTOR_CLIENT_SECRET",
                    SECRET)));

    // Act / Assert: the check runs as the pod starts, before anything of a connector is made
    chat.run(started -> {
      assertThat(started).hasFailed();
      Throwable cause = NestedExceptionUtils.getMostSpecificCause(started.getStartupFailure());
      assertThat(cause instanceof IllegalStateException)
          .as("the start check's IllegalStateException, not %s", cause.getClass().getName())
          .isTrue();
      assertThat(shown(String.valueOf(cause.getMessage())))
          .startsWith("AISOLATE_CONNECTOR_TOOL_SERVER is given to a pod that serves no connector")
          .contains(
              "; AISOLATE_CONNECTOR_CLIENT_SECRET is given to a pod that serves no connector");
      StringWriter trace = new StringWriter();
      started.getStartupFailure().printStackTrace(new PrintWriter(trace));
      assertThat(trace.toString().contains(SECRET)).as("the secret in the failure").isFalse();
    });
  }

  @Test
  void givenAChatVersionsPodWithoutThem_whenItStarts_thenItStartsWithNoConnectorsEntry() {
    // Act / Assert
    pod.run(started -> assertThat(started).hasNotFailed().doesNotHaveBean(ConnectorEntry.class));
  }

  @Test
  void givenTheProperties_whenPrinted_thenNoSecret() {
    // Act
    String printed = every("aisolate", 262_144).toString();

    // Assert: what a log line could hold of them, the secret's presence alone
    assertThat(printed.contains(SECRET)).as("the secret in the printed properties").isFalse();
    assertThat(shown(printed)).contains("archive").contains(URL);
  }

  /**
   * The problems as a failed assertion may print them: the secret, should one hold it, replaced, so
   * that a test failing because the secret leaked does not print it. Its absence is asserted apart,
   * as a boolean.
   */
  private static List<String> shown(List<String> problems) {
    return problems.stream().map(ConnectorConfigTest::shown).toList();
  }

  private static String shown(String text) {
    return text.replace(SECRET, "<the secret>");
  }

  private static ConnectorProperties every(String clientId, long maxAnswerBytes) {
    return new ConnectorProperties(
        "archive", URL, AUDIENCE, clientId, SECRET, null, maxAnswerBytes);
  }

  /** A row: the variable given, its value, and the rest unset as the pod reads them. */
  private static Arguments given(String variable, String value, ConnectorProperties properties) {
    return arguments(named(variable, variable), value, properties);
  }

  private static ApplicationContextInitializer<ConfigurableApplicationContext> variables(
      Map<String, Object> variables) {
    return context ->
        context
            .getEnvironment()
            .getPropertySources()
            .addFirst(new MapPropertySource("controller", variables));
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
