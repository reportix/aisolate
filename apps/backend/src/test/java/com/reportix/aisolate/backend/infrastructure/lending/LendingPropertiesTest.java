package com.reportix.aisolate.backend.infrastructure.lending;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/** The lending's limit as the backend binds it at its start. */
class LendingPropertiesTest {

  @Configuration
  @EnableConfigurationProperties(LendingProperties.class)
  static class Settings {}

  /**
   * A backend of the lending's setting alone, read as the backend reads it at its start: through
   * its own application.properties, with these environment variables in place of the machine's,
   * where one exported in a developer's shell would change the answer. The chart sets the variable.
   */
  private static ApplicationContextRunner backend(Map<String, Object> variables) {
    String environment = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
    return new ApplicationContextRunner()
        .withInitializer(context ->
            context
                .getEnvironment()
                .getPropertySources()
                .replace(environment, new SystemEnvironmentPropertySource(environment, variables)))
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(Settings.class);
  }

  @Test
  void givenNoVariable_whenBound_thenEightAirlocks() {
    // Arrange
    ApplicationContextRunner backend = backend(Map.of());

    // Act / Assert: platform.lending.maxAirlocks' own default, which the controller reads too
    backend.run(
        started -> assertThat(started.getBean(LendingProperties.class).maxAirlocks()).isEqualTo(8));
  }

  @Test
  void givenZero_whenBound_thenTheBackendDoesNotStart() {
    // Arrange: 0 would refuse every borrowed tool, and a negative limit would read as none
    ApplicationContextRunner backend = backend(Map.of("AISOLATE_LENDING_MAX_AIRLOCKS", "0"));

    // Act / Assert
    backend.run(started ->
        assertThat(started)
            .getFailure()
            .rootCause()
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("aisolate.lending.max-airlocks: at least 1, not 0"));
  }
}
