package com.reportix.aisolate.backend.infrastructure.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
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
 * The openings' four settings at start, through the backend's own application.properties and the
 * environment variables an operator sets: three of the four are named apart from their properties
 * ({@code _MAX_DAYS} is not {@code max-days}), so only that file's lines bind them.
 */
class OpeningConfigTest {

  @Configuration
  @EnableConfigurationProperties(OpeningProperties.class)
  static class Settings {}

  /**
   * A backend of the openings' settings alone, with these environment variables ({@code
   * NAME=value}) in place of the machine's, so one exported in a developer's shell changes nothing.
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
        .withUserConfiguration(OpeningConfig.class, Settings.class);
  }

  @Test
  void givenNoSetting_whenStarted_thenTheDesignsDefaults() {
    // Arrange
    ApplicationContextRunner backend = backend();

    // Act / Assert
    backend.run(started ->
        assertThat(started.getBean(OpeningProperties.class))
            .isEqualTo(new OpeningProperties(2, 31, 8, 7)));
  }

  @Test
  void givenEachVariable_whenStarted_thenItsSetting() {
    // Arrange: four values apart from each other and from the defaults
    ApplicationContextRunner backend =
        backend(
            "AISOLATE_AUDIT_OPENINGS_APPROVALS=1",
            "AISOLATE_AUDIT_OPENINGS_MAX_DAYS=10",
            "AISOLATE_AUDIT_OPENINGS_HOURS=2",
            "AISOLATE_AUDIT_OPENINGS_LAPSE_DAYS=3");

    // Act / Assert
    backend.run(started ->
        assertThat(started.getBean(OpeningProperties.class))
            .isEqualTo(new OpeningProperties(1, 10, 2, 3)));
  }

  // 1 opens a request without a second person, 2 asks one; no third person is asked for.
  @ParameterizedTest
  @ValueSource(ints = {0, 3, -1})
  void givenAnApprovalsOtherThanOneOrTwo_whenStarted_thenRefused(int approvals) {
    // Arrange
    ApplicationContextRunner backend = backend("AISOLATE_AUDIT_OPENINGS_APPROVALS=" + approvals);

    // Act / Assert
    backend.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("AISOLATE_AUDIT_OPENINGS_APPROVALS"));
  }

  // 0 would let no request be made, keep no opening open or lapse every request at once.
  @ParameterizedTest
  @CsvSource({
    "AISOLATE_AUDIT_OPENINGS_MAX_DAYS,   0",
    "AISOLATE_AUDIT_OPENINGS_HOURS,      0",
    "AISOLATE_AUDIT_OPENINGS_LAPSE_DAYS, -1"
  })
  void givenAMaxDaysHoursOrLapseDaysBelowOne_whenStarted_thenRefused(
      String variable, String value) {
    // Arrange
    ApplicationContextRunner backend = backend(variable + "=" + value);

    // Act / Assert
    backend.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(variable));
  }

  // The lapse is counted back from now in the database: much beyond a hundred years the instant
  // falls before the earliest PostgreSQL holds, and the job and the lists would fail on every run.
  @ParameterizedTest
  @ValueSource(ints = {36_501, Integer.MAX_VALUE})
  void givenALapseDaysAboveAHundredYears_whenStarted_thenRefusedNamingTheRange(int lapseDays) {
    // Arrange
    ApplicationContextRunner backend = backend("AISOLATE_AUDIT_OPENINGS_LAPSE_DAYS=" + lapseDays);

    // Act / Assert
    backend.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("AISOLATE_AUDIT_OPENINGS_LAPSE_DAYS must be from 1 to 36500"));
  }

  @Test
  void givenALapseDaysOfAHundredYears_whenStarted_thenItsSetting() {
    // Arrange
    ApplicationContextRunner backend = backend("AISOLATE_AUDIT_OPENINGS_LAPSE_DAYS=36500");

    // Act / Assert
    backend.run(started ->
        assertThat(started.getBean(OpeningProperties.class).lapseDays()).isEqualTo(36_500));
  }
}
