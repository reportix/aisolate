package com.reportix.aisolate.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * A connector's block where its airlock is unknown: the loader has told that already, so the
 * block's tool server is not looked up, and every other sentence of the block is still told. The
 * conformance cases load whole directories, where the airlock is always known.
 */
class ConnectorRulesTest {

  private static final YAMLMapper YAML = YAMLMapper.builder().build();

  /** A connector of the tool server minutes, beside every field a connector may not have. */
  private static final AirlockVersionDocument CONNECTOR =
      YAML.readValue(
          """
          apiVersion: aisolate.dev/v1
          kind: AirlockVersion
          metadata: {name: archive-v1}
          spec:
            airlock: archive
            version: v1
            connector: {toolServer: minutes}
            llm: granite
            llms: [{id: granite, provider: ollama, url: 'http://ollama.svc:11434', model: granite}]
            prompt: Answer from the minutes.
            preLLM: {contextPreparator: {handlers: [MinutesContext]}}
            postLLM: {answerVerifier: {handlers: [MinutesCheck]}}
            jar: {digest: 'sha256:0000', tools: [search_minutes]}
            draft: {testers: [eric@example.com]}
            gateway: {models: [granite]}
            tools: [search_minutes, budget/read_budget]
          """,
          AirlockVersionDocument.class);

  /** The sentences of every field beside the block, and of the borrowed tool, in their order. */
  private static final List<String> BESIDE_THE_BLOCK =
      List.of(
          "connector: a connector has no llm",
          "connector: a connector has no llms",
          "connector: a connector has no prompt",
          "connector: a connector has no preLLM",
          "connector: a connector has no postLLM",
          "connector: a connector has no jar",
          "connector: a connector has no draft",
          "connector: a connector has no gateway",
          "tools: budget/read_budget is a borrowed tool: a connector borrows nothing");

  static Stream<Arguments> airlocks() {
    List<String> lookedUp = new ArrayList<>();
    lookedUp.add("connector.toolServer minutes is no tool server of this airlock");
    lookedUp.addAll(BESIDE_THE_BLOCK);
    return Stream.of(
        // null: the airlock is unknown, or has no spec, which the loader has told already
        arguments(named("an unknown airlock", null), BESIDE_THE_BLOCK),
        // The same version against an airlock that is known and defines another tool server: the
        // one sentence the unknown airlock leaves out is told, so it is the lookup alone that is
        // skipped there
        arguments(
            named(
                "an airlock without that tool server",
                List.of(
                    new AirlockDocument.ToolServer(
                        "archive",
                        "https://archive.internal.example/mcp",
                        "archive-api",
                        null,
                        "records-archive-ts-archive-k3x9pa"))),
            lookedUp));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("airlocks")
  void
      givenAConnectorBesideEveryFieldItMayNotHave_whenChecked_thenItsToolServerIsLookedUpOnlyInAKnownAirlock(
          List<AirlockDocument.ToolServer> toolServers, List<String> expected) {
    // Arrange: CONNECTOR, whose tool server minutes neither airlock defines

    // Act
    List<String> problems = ConnectorRules.connectorProblems(CONNECTOR, toolServers);

    // Assert
    assertThat(problems).containsExactlyElementsOf(expected);
  }
}
