package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

/**
 * A gateway's limits and its audit buffer, from the variables the controller renders as plain
 * numbers of bytes, through the pod's {@code application.properties}.
 */
class AirlockPropertiesTest {

  @Configuration
  @EnableConfigurationProperties(AirlockProperties.class)
  static class Bound {}

  private final ApplicationContextRunner pod =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(Bound.class);

  @Test
  void givenNoVariables_whenBound_thenTheDefaults() {
    // Act / Assert: a chat version's pod, which the controller gives none of them
    pod.run(started -> {
      AirlockProperties properties = started.getBean(AirlockProperties.class);
      assertThat(properties.gateway().maxRequestBytes()).isEqualTo(1_048_576);
      assertThat(properties.gateway().maxAnswerBytes()).isEqualTo(1_048_576);
      assertThat(properties.audit().bufferMax()).isEqualTo(DataSize.ofMegabytes(64));
    });
  }

  @Test
  void givenAGatewaysVariables_whenBound_thenEachInBytes() {
    // Arrange: as the controller renders a gateway's pod
    ApplicationContextRunner gateway =
        pod.withPropertyValues(
            "AISOLATE_GATEWAY_MAX_REQUEST_BYTES=2097152",
            "AISOLATE_GATEWAY_MAX_ANSWER_BYTES=524288",
            "AISOLATE_AUDIT_BUFFER_MAX=268435456");

    // Act / Assert: a plain number is bytes
    gateway.run(started -> {
      AirlockProperties properties = started.getBean(AirlockProperties.class);
      assertThat(properties.gateway().maxRequestBytes()).isEqualTo(2_097_152);
      assertThat(properties.gateway().maxAnswerBytes()).isEqualTo(524_288);
      assertThat(properties.audit().bufferMax()).isEqualTo(DataSize.ofMegabytes(256));
    });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"AISOLATE_GATEWAY_MAX_REQUEST_BYTES=0", "AISOLATE_GATEWAY_MAX_ANSWER_BYTES=-1"})
  void givenALimitBelowOneByte_whenBound_thenTheStartIsRefused(String variable) {
    // Act / Assert: such a gateway would refuse every request or cut every answer
    pod.withPropertyValues(variable)
        .run(started ->
            assertThat(started)
                .getFailure()
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be at least 1"));
  }
}
