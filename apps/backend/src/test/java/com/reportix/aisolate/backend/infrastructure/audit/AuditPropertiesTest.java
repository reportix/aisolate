package com.reportix.aisolate.backend.infrastructure.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.config.AuditText;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * Whether the install seals its audit text, at start, from the variable an operator sets: only
 * {@code clear} itself makes a development install, unset or empty is sealed, and a value that is
 * neither mode stops the start rather than being read as one. It does not prove the line of
 * application.properties that names the variable: Spring's relaxed binding reads {@code
 * AISOLATE_AUDIT_TEXT} as {@code aisolate.audit.text} without it.
 */
class AuditPropertiesTest {

  @Configuration
  @EnableConfigurationProperties(AuditProperties.class)
  static class Settings {}

  /**
   * A backend of the audit settings alone, with these environment variables ({@code NAME=value}) in
   * place of the machine's, so one exported in a developer's shell changes nothing.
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
      nullValues = "UNSET",
      value = {"UNSET, SEALED", "'', SEALED", "sealed, SEALED", "clear, CLEAR"})
  void givenTheVariableUnsetEmptyOrAMode_whenStarted_thenThatMode(String value, AuditText mode) {
    // Arrange
    ApplicationContextRunner backend =
        value == null ? backend() : backend("AISOLATE_AUDIT_TEXT=" + value);

    // Act / Assert
    backend.run(
        started -> assertThat(started.getBean(AuditProperties.class).textMode()).isEqualTo(mode));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Clear", "CLEAR", " clear", "plain"})
  void givenAnyOtherValue_whenStarted_thenRefusedWithTheSentence(String value) {
    // Arrange
    ApplicationContextRunner backend = backend("AISOLATE_AUDIT_TEXT=" + value);

    // Act / Assert
    backend.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("AISOLATE_AUDIT_TEXT must be sealed or clear, not \"" + value + "\""));
  }
}
