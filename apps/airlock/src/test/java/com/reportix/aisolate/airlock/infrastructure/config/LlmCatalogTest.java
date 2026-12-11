package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.airlock.DocumentsAirlockCatalog;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationLoader;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.web.client.RestClient;

/**
 * The catalogue the controller rendered into the pod's env, read with or without a main model: a
 * gateway's pod is given its models alone and no {@code AISOLATE_LLM}, and a connector's no model
 * at all, so the pod reads one without a main model exactly when the one version it serves is a
 * gateway or a connector ({@link ChatConfig#catalogOf}). A chat version's pod still refuses to
 * start without it.
 */
class LlmCatalogTest {

  /**
   * A gateway of a global model and the space's, a chat version beside it in its airlock; and a
   * connector, of an airlock of its own.
   */
  private static final Configuration DOCUMENTS =
      ConfigurationLoader.parse(
          Map.of(
              "documents.yaml",
              """
              apiVersion: aisolate.dev/v1
              kind: Global
              metadata: {name: aisolate}
              spec:
                llms: [{id: gpt, provider: openai, url: https://api.openai.example/v1, model: gpt-4o-mini}]
              ---
              apiVersion: aisolate.dev/v1
              kind: Space
              metadata: {name: acme}
              spec:
                access: {roles: [employee]}
                llms: [{id: granite, provider: ollama, url: http://localhost:11434, model: granite4.1:8b}]
              ---
              apiVersion: aisolate.dev/v1
              kind: Airlock
              metadata: {name: models}
              spec:
                space: acme
                access: {roles: [employee], callers: ["*"]}
              ---
              apiVersion: aisolate.dev/v1
              kind: AirlockVersion
              metadata: {name: models-v1}
              spec:
                airlock: models
                version: v1
                gateway: {models: [granite, gpt]}
              ---
              apiVersion: aisolate.dev/v1
              kind: AirlockVersion
              metadata: {name: models-chat}
              spec:
                airlock: models
                version: chat
                llm: granite
                prompt: p
              ---
              apiVersion: aisolate.dev/v1
              kind: Airlock
              metadata: {name: archive}
              spec:
                space: acme
                access: {roles: [employee], callers: ["*"]}
                toolServers:
                  - {id: archive, url: "https://archive.internal.example/mcp", audience: archive-api, secretRef: acme-archive-ts-archive-k3x9pa}
              ---
              apiVersion: aisolate.dev/v1
              kind: AirlockVersion
              metadata: {name: archive-v1}
              spec:
                airlock: archive
                version: v1
                connector: {toolServer: archive}
                tools: [search_minutes]
              """));

  /** The two models as the controller renders a gateway's: in id order, no AISOLATE_LLM. */
  private static Map<String, String> gatewayEnv() {
    Map<String, String> env = new HashMap<>();
    env.put("AISOLATE_LLM_0_ID", "gpt");
    env.put("AISOLATE_LLM_0_PROVIDER", "openai");
    env.put("AISOLATE_LLM_0_URL", "https://api.openai.example/v1");
    env.put("AISOLATE_LLM_0_MODEL", "gpt-4o-mini");
    env.put("AISOLATE_LLM_0_API_KEY", "sk-test");
    env.put("AISOLATE_LLM_1_ID", "granite");
    env.put("AISOLATE_LLM_1_PROVIDER", "ollama");
    env.put("AISOLATE_LLM_1_URL", "http://localhost:11434");
    env.put("AISOLATE_LLM_1_MODEL", "granite4.1:8b");
    return env;
  }

  private static List<AirlockDefinition> served(String version) {
    return new DocumentsAirlockCatalog(DOCUMENTS, "models", version).served();
  }

  @Test
  void givenNoMainModel_whenReadWithoutOne_thenItsModelsAndNoMain() {
    // Arrange
    Map<String, String> env = gatewayEnv();

    // Act
    LlmCatalog catalog = LlmCatalog.read(env::get, false);

    // Assert
    assertThat(catalog.main()).isNull();
    assertThat(catalog.entries())
        .extracting(LlmCatalog.Entry::id, LlmCatalog.Entry::provider, LlmCatalog.Entry::model)
        .containsExactly(
            tuple("gpt", "openai", "gpt-4o-mini"), tuple("granite", "ollama", "granite4.1:8b"));
  }

  static Stream<Arguments> catalogues() {
    Map<String, String> unknownMain = gatewayEnv();
    unknownMain.put("AISOLATE_LLM", "nova");
    return Stream.of(
        arguments(named("no main, one required", gatewayEnv()), true, "AISOLATE_LLM is blank"),
        arguments(
            named("a main naming no model, none required", unknownMain),
            false,
            "AISOLATE_LLM nova is none of the AISOLATE_LLM_<i>_ID"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("catalogues")
  void givenACatalogueThePodCannotServe_whenRead_thenTheStartIsRefused(
      Map<String, String> env, boolean mainRequired, String refusal) {
    // Act
    Throwable thrown = catchThrowable(() -> LlmCatalog.read(env::get, mainRequired));

    // Assert: a main model the env names is still one of its models, required or not
    assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessage(refusal);
  }

  @Test
  void givenAPodServingAGateway_whenItsCatalogueIsRead_thenItsModelsWithoutAMainModel() {
    // Arrange
    List<AirlockDefinition> gateway = served("v1");
    Map<String, String> env = gatewayEnv();

    // Act: as ChatConfig reads it, and connects its clients
    LlmCatalog catalog = ChatConfig.catalogOf(gateway, env::get);
    Llms llms =
        Llms.connect(
            catalog,
            RestClient.builder(),
            ObservationRegistry.NOOP,
            new RetryTemplate(RetryPolicy.builder().maxRetries(0).build()),
            Duration.ofSeconds(10));

    // Assert: a client per model, none of them the one that answers an exchange
    assertThat(catalog.main()).isNull();
    assertThat(llms.main()).isNull();
    assertThat(llms.byId()).containsOnlyKeys("gpt", "granite");
  }

  @Test
  void givenAPodServingAConnector_whenItsCatalogIsRead_thenNoMainModelIsRequiredAndNoneGiven() {
    // Arrange: the controller gives a connector's pod no model variable at all
    List<AirlockDefinition> connector =
        new DocumentsAirlockCatalog(DOCUMENTS, "archive", "v1").served();
    Map<String, String> env = Map.of();

    // Act: as ChatConfig reads it, and connects its clients
    LlmCatalog catalog = ChatConfig.catalogOf(connector, env::get);
    Llms llms =
        Llms.connect(
            catalog,
            RestClient.builder(),
            ObservationRegistry.NOOP,
            new RetryTemplate(RetryPolicy.builder().maxRetries(0).build()),
            Duration.ofSeconds(10));

    // Assert: it answers no exchange and forwards to no model, so it has no client
    assertThat(catalog.main()).isNull();
    assertThat(catalog.entries()).isEmpty();
    assertThat(llms.main()).isNull();
    assertThat(llms.byId()).isEmpty();
  }

  static Stream<Arguments> podsThatCannotStart() {
    Map<String, String> lostModel = gatewayEnv();
    lostModel.keySet().removeIf(key -> key.startsWith("AISOLATE_LLM_1_"));
    return Stream.of(
        arguments(
            named("a chat version's, without AISOLATE_LLM", served("chat")),
            gatewayEnv(),
            "AISOLATE_LLM is blank"),
        arguments(
            named("one serving a chat version and a gateway, without AISOLATE_LLM", served(null)),
            gatewayEnv(),
            "AISOLATE_LLM is blank"),
        arguments(
            named("a gateway's, without one of its models", served("v1")),
            lostModel,
            "gateway model granite is none of the AISOLATE_LLM_<i>_ID"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("podsThatCannotStart")
  void givenAPodWhoseCatalogueItCouldNotHaveBeenGiven_whenRead_thenTheStartIsRefused(
      List<AirlockDefinition> served, Map<String, String> env, String refusal) {
    // Act
    Throwable thrown = catchThrowable(() -> ChatConfig.catalogOf(served, env::get));

    // Assert: a main model is waived for a gateway's pod and a connector's alone, and a gateway's
    // pod has each of its models, as a chat version's has its main one
    assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessage(refusal);
  }
}
