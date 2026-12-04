package com.reportix.aisolate.airlock.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.support.Observations;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.observation.ChatModelObservationDocumentation;
import org.springframework.ai.chat.observation.DefaultChatModelObservationConvention;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * The two roots a request to a version opens, an exchange's and a gateway's: each is tagged with
 * the version it asked, admission describes it, and Spring AI's model calls inside it are counted
 * by its airlock and version.
 */
class ExchangeTracingTest {

  private final List<Observation.Context> stopped = new ArrayList<>();
  private final ObservationRegistry registry = Observations.recording(stopped);
  private final ExchangeTracing tracing = new ExchangeTracing(registry);

  {
    registry.observationConfig().observationFilter(ExchangeTracing.MODEL_CALLS_BY_AIRLOCK);
  }

  /** How a request opens its root, by kind of version. */
  interface Root {
    <T> T open(ExchangeTracing tracing, Supplier<T> body);
  }

  static Stream<Arguments> roots() {
    return Stream.of(
        arguments(
            named(
                "an exchange",
                (Root)
                    new Root() {
                      @Override
                      public <T> T open(ExchangeTracing tracing, Supplier<T> body) {
                        return tracing.exchange("hr-acme", "acme-hr", "v1", body::get);
                      }
                    }),
            "aisolate.trace.exchange",
            "exchange hr-acme/acme-hr"),
        arguments(
            named(
                "a gateway",
                (Root)
                    new Root() {
                      @Override
                      public <T> T open(ExchangeTracing tracing, Supplier<T> body) {
                        return tracing.gateway("hr-acme", "acme-hr", "v1", body::get);
                      }
                    }),
            "aisolate.trace.gateway",
            "gateway hr-acme/acme-hr"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("roots")
  void givenAModelCallInsideARoot_whenItStops_thenItsMetersCarryTheRootsAirlockAndVersion(
      Root root, String name, String spanName) {
    // Act: admission describes the root, then the model is called, as a provider's client observes
    // it
    root.open(
        tracing,
        () -> {
          tracing.admission(admission -> {
            admission.asked(
                TestAirlocks.acmeHr("7b2280eab4b5", null, List.of(), TestAirlocks.NO_HANDLERS),
                "reporting");
            return null;
          });
          return callTheModel();
        });

    // Assert: the call tagged by the root it ran in; the root named and tagged as an exchange is
    Observation.Context call =
        stopped.stream()
            .filter(ChatModelObservationContext.class::isInstance)
            .findFirst()
            .orElseThrow();
    assertThat(call.getLowCardinalityKeyValue("airlock"))
        .isEqualTo(KeyValue.of("airlock", "acme-hr"));
    assertThat(call.getLowCardinalityKeyValue("version")).isEqualTo(KeyValue.of("version", "v1"));
    Observation.Context opened =
        stopped.stream().filter(c -> name.equals(c.getName())).findFirst().orElseThrow();
    assertThat(opened.getContextualName()).isEqualTo(spanName);
    assertThat(opened.getHighCardinalityKeyValues())
        .extracting(KeyValue::getKey, KeyValue::getValue)
        .contains(
            tuple("aisolate.space", "hr-acme"),
            tuple("aisolate.airlock", "acme-hr"),
            tuple("aisolate.version", "v1"),
            tuple("aisolate.revision", "7b2280eab4b5"),
            tuple("aisolate.client", "reporting"));
  }

  @Test
  void givenAModelCallOutsideAnyRoot_whenItStops_thenItsMetersSayNone() {
    // Act
    callTheModel();

    // Assert: every series of a meter needs the same tags
    Observation.Context call = stopped.getFirst();
    assertThat(call.getLowCardinalityKeyValue("airlock")).isEqualTo(KeyValue.of("airlock", "none"));
    assertThat(call.getLowCardinalityKeyValue("version")).isEqualTo(KeyValue.of("version", "none"));
  }

  /** One model call, observed as Spring AI's providers observe theirs. */
  private Object callTheModel() {
    ChatModelObservationContext context =
        ChatModelObservationContext.builder().prompt(new Prompt("x")).provider("ollama").build();
    return ChatModelObservationDocumentation.CHAT_MODEL_OPERATION
        .observation(null, new DefaultChatModelObservationConvention(), () -> context, registry)
        .observe(() -> null);
  }
}
