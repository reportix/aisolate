package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.identity.TracingConfig;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingConnectionDetails;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.Transport;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Traces leave the pod only for an endpoint the controller rendered; blank means none. Each start
 * names an instance of its own in its spans' resource, which no setting replaces.
 */
class TracingConfigTest {

  private final ApplicationContextRunner context =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(OtlpTracingAutoConfiguration.class))
          .withUserConfiguration(TracingConfig.class);

  /**
   * Boot's resource and tracer provider as a pod builds them, the spans kept in memory. Every span
   * is sampled, as the pods' properties set it: Boot's default keeps one in ten.
   */
  private final ApplicationContextRunner exporting =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  OpenTelemetrySdkAutoConfiguration.class,
                  OpenTelemetryTracingAutoConfiguration.class))
          .withPropertyValues("management.tracing.sampling.probability=1.0")
          .withUserConfiguration(TracingConfig.class, InMemorySpans.class);

  @Configuration(proxyBeanMethods = false)
  static class InMemorySpans {
    @Bean
    InMemorySpanExporter spans() {
      return InMemorySpanExporter.create();
    }
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = " ")
  void givenNoOrBlankEndpoint_whenStarted_thenNoOtlpExporter(String endpoint) {
    // Arrange
    ApplicationContextRunner blank =
        endpoint == null
            ? context
            : context.withSystemProperties(TracingConfig.ENDPOINT + "=" + endpoint);

    // Act / Assert: the pod starts and keeps its spans
    blank.run(started -> {
      assertThat(started).hasNotFailed();
      assertThat(started).doesNotHaveBean(OtlpHttpSpanExporter.class);
    });
  }

  @ParameterizedTest
  @CsvSource({
    "http://tempo.aisolate-monitoring.svc:4318,"
        + " http://tempo.aisolate-monitoring.svc:4318/v1/traces",
    "http://tempo:4318/, http://tempo:4318/v1/traces",
    "http://tempo:4318/v1/traces, http://tempo:4318/v1/traces"
  })
  void givenEndpoint_whenStarted_thenOneOtlpExporterToItsTracesPath(
      String endpoint, String traces) {
    // Arrange
    ApplicationContextRunner set =
        context.withSystemProperties(TracingConfig.ENDPOINT + "=" + endpoint);

    // Act / Assert
    set.run(started -> {
      assertThat(started).hasSingleBean(OtlpHttpSpanExporter.class);
      assertThat(started.getBean(OtlpTracingConnectionDetails.class).getUrl(Transport.HTTP))
          .isEqualTo(traces);
    });
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "fixed")
  void givenTwoStarts_whenEachExportsASpan_thenEachNamesARandomInstanceOfItsOwn(String configured) {
    // Arrange
    ApplicationContextRunner pod =
        configured == null
            ? exporting
            : exporting.withPropertyValues(
                "management.opentelemetry.resource-attributes.service.instance.id=" + configured);
    List<String> inBootsResource = new ArrayList<>();
    List<String> instances = new ArrayList<>();
    ContextConsumer<AssertableApplicationContext> start =
        started -> {
          inBootsResource.add(started.getBean(Resource.class).getAttribute(TracingConfig.INSTANCE));
          instances.add(instanceOfOneSpan(started));
        };

    // Act
    pod.run(start);
    pod.run(start);

    // Assert: Boot's own resource names what was configured, and the spans' random id wins over it
    assertThat(inBootsResource).containsExactly(configured, configured);
    assertThat(instances).hasSize(2).doesNotContainNull().doesNotHaveDuplicates();
    assertThat(instances)
        .allSatisfy(id -> {
          assertThat(id).isNotEqualTo(configured);
          assertThat(UUID.fromString(id).version()).isEqualTo(4);
        });
  }

  /** The instance the resource of one span names, as the exporter receives it. */
  private static String instanceOfOneSpan(ApplicationContext started) {
    SdkTracerProvider tracerProvider = started.getBean(SdkTracerProvider.class);
    tracerProvider.get("test").spanBuilder("one").startSpan().end();
    assertThat(tracerProvider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess())
        .as("flushed within 10 s")
        .isTrue();
    return started
        .getBean(InMemorySpanExporter.class)
        .getFinishedSpanItems()
        .getFirst()
        .getResource()
        .getAttribute(TracingConfig.INSTANCE);
  }
}
