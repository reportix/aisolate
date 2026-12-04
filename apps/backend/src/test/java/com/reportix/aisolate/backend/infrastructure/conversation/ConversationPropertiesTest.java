package com.reportix.aisolate.backend.infrastructure.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class ConversationPropertiesTest {

  /** The five bounds' environment variables, as an operator sets them. */
  private static final List<String> VARIABLES =
      List.of(
          "AISOLATE_CONVERSATIONS_RETENTION_DAYS",
          "AISOLATE_CONVERSATIONS_MAX_RETENTION_DAYS",
          "AISOLATE_CONVERSATIONS_MAX_EXCHANGES",
          "AISOLATE_CONVERSATIONS_MAX_PER_PERSON",
          "AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES");

  @Configuration
  @EnableConfigurationProperties(ConversationProperties.class)
  static class Settings {}

  /**
   * A backend of the conversations' settings alone, read as the backend reads them at its start:
   * through its own application.properties, with these environment variables ({@code NAME=value})
   * in place of the machine's, where one exported in a developer's shell would make "the install's
   * values" untrue.
   */
  private static ApplicationContextRunner backend(String... variables) {
    String environment = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
    Map<String, Object> given =
        Arrays.stream(variables)
            .map(variable -> variable.split("=", 2))
            .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    return new ApplicationContextRunner()
        .withInitializer(context ->
            context
                .getEnvironment()
                .getPropertySources()
                .replace(environment, new SystemEnvironmentPropertySource(environment, given)))
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(Settings.class);
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "none",
      value = {
        // the install's days, the airlock's days, the days in force
        "30, none, 30",
        "30, 7, 7",
        "30, 365, 90",
        "120, none, 90"
      })
  void givenTheInstallsValues_whenAnAirlockNamesNone_thenThirtyDays(
      int retentionDays, Integer airlockDays, int expected) {
    // Arrange: the cap is 90 days, on an airlock's days and on the install's own
    ConversationProperties properties =
        new ConversationProperties(retentionDays, 90, 200, 500, 262_144);

    // Act
    int inForce = properties.retentionInForce(airlockDays);

    // Assert
    assertThat(inForce).isEqualTo(expected);
  }

  @Test
  void givenNoVariable_whenBound_thenTheInstallsBounds() {
    // Arrange
    ApplicationContextRunner backend = backend();

    // Act / Assert
    backend.run(started ->
        assertThat(started.getBean(ConversationProperties.class))
            .isEqualTo(new ConversationProperties(30, 90, 200, 500, 262_144)));
  }

  static List<String> variables() {
    return VARIABLES;
  }

  @ParameterizedTest
  @MethodSource("variables")
  void givenAValueBelowOne_whenBound_thenRefusedByItsVariable(String variable) {
    // Arrange
    ApplicationContextRunner backend = backend(variable + "=0");
    String[] others =
        VARIABLES.stream().filter(other -> !other.equals(variable)).toArray(String[]::new);

    // Act / Assert: the backend does not start, and the reason names that variable and no other
    backend.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(variable)
            .hasMessageNotContainingAny(others));
  }

  @Test
  void givenAnAnswerLimitAboveSixteenMebibytes_whenBound_thenRefused() {
    // Arrange: the append reads twice the limit beyond its 1 MiB, so the limit bounds what one
    // request may hold
    ApplicationContextRunner above = backend("AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES=16777217");
    ApplicationContextRunner atTheCap = backend("AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES=16777216");

    // Act / Assert
    above.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES"));
    atTheCap.run(started ->
        assertThat(started.getBean(ConversationProperties.class).maxAnswerBytes())
            .isEqualTo(16_777_216));
  }
}
