package com.reportix.aisolate.airlock.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition.HandlerSelection;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationLoader;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The one mapping of a version, fed the documents the way the documents catalog feeds them. */
class AirlockDefinitionTest {

  private static Configuration parse(String documents) {
    return ConfigurationLoader.parse(Map.of("documents.yaml", documents));
  }

  @Test
  void givenSmallestVersion_whenMapped_thenItsAirlockAndSpaceAndTheFixedDefaults() {
    // Arrange: the smallest version a document may carry, no code, no data source
    Configuration configuration =
        parse(
            """
            apiVersion: aisolate.dev/v1
            kind: Space
            metadata: {name: hr-acme}
            spec:
              access: {roles: [employee]}
              llms: [{id: granite, provider: ollama, url: http://localhost:11434, model: m}]
            ---
            apiVersion: aisolate.dev/v1
            kind: Airlock
            metadata: {name: hr-app}
            spec:
              space: hr-acme
              displayName: HR app
              access: {roles: [employee], callers: ["*"]}
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: hr-app-v1}
            spec:
              airlock: hr-app
              version: v1
              llm: granite
              prompt: p
            """);

    // Act
    AirlockDefinition airlock =
        AirlockDefinition.from(configuration, configuration.airlockVersions().get("hr-app-v1"));

    // Assert
    assertThat(airlock.id()).isEqualTo("hr-app");
    assertThat(airlock.version()).isEqualTo("v1");
    assertThat(airlock.description()).isEmpty();
    assertThat(airlock.revision()).isEqualTo(configuration.revision());
    assertThat(airlock.spaceId()).isEqualTo("hr-acme");
    assertThat(airlock.name()).isEqualTo("HR app");
    assertThat(airlock.model()).isEqualTo("ollama");
    assertThat(airlock.systemPrompt()).isEqualTo("p");
    assertThat(airlock.tools()).isEmpty();
    assertThat(airlock.borrowed()).isEmpty();
    assertThat(airlock.dataSources()).isEmpty();
    assertThat(airlock.handlers()).isEqualTo(new HandlerSelection(null, null, null, null));
    assertThat(airlock.gateway()).isNull();
  }

  @Test
  void givenAGateway_whenMapped_thenItsModelsAndClientsAndNothingAChatVersionRuns() {
    // Arrange: a gateway of a global model and the space's, whose airlock keeps conversations and
    // reads a data source, and a chat version beside it
    Configuration configuration =
        parse(
            """
            apiVersion: aisolate.dev/v1
            kind: Global
            metadata: {name: aisolate}
            spec:
              llms: [{id: gpt, provider: openai, url: https://api.openai.example/v1, model: gpt-4o-mini}]
            ---
            apiVersion: aisolate.dev/v1
            kind: Space
            metadata: {name: hr-acme}
            spec:
              access: {roles: [employee]}
              llms: [{id: granite, provider: ollama, url: http://localhost:11434, model: m}]
            ---
            apiVersion: aisolate.dev/v1
            kind: Airlock
            metadata: {name: models}
            spec:
              space: hr-acme
              displayName: Models
              access: {roles: [analyst], callers: ["*"], clients: [reporting]}
              conversations: {keep: true}
              dataSources:
                - {id: payroll, url: "jdbc:postgresql://db.example.com:5432/payroll", secretRef: s4}
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: models-v1}
            spec:
              airlock: models
              version: v1
              description: The models, for the reporting tools.
              gateway:
                models: [granite, gpt]
                onBehalfOf: [reporting]
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: models-chat}
            spec:
              airlock: models
              version: chat
              llm: granite
              prompt: p
            """);

    // Act
    AirlockDefinition gateway =
        AirlockDefinition.from(configuration, configuration.airlockVersions().get("models-v1"));
    AirlockDefinition chat =
        AirlockDefinition.from(configuration, configuration.airlockVersions().get("models-chat"));

    // Assert: its airlock's identity and admission, its models as written, in their order; no
    // model that answers, prompt, tool, data source, handler or conversation of its own
    assertThat(gateway.id()).isEqualTo("models");
    assertThat(gateway.version()).isEqualTo("v1");
    assertThat(gateway.description()).isEqualTo("The models, for the reporting tools.");
    assertThat(gateway.revision()).isEqualTo(configuration.revision());
    assertThat(gateway.spaceId()).isEqualTo("hr-acme");
    assertThat(gateway.name()).isEqualTo("Models");
    assertThat(gateway.access().roles()).containsExactly("employee", "analyst");
    assertThat(gateway.access().clients()).containsExactly("reporting");
    assertThat(gateway.gateway())
        .isEqualTo(
            new AirlockVersionDocument.Gateway(List.of("granite", "gpt"), List.of("reporting")));
    assertThat(gateway.model()).isNull();
    assertThat(gateway.systemPrompt()).isNull();
    assertThat(gateway.tools()).isEmpty();
    assertThat(gateway.borrowed()).isEmpty();
    assertThat(gateway.dataSources()).isEmpty();
    assertThat(gateway.handlers()).isEqualTo(new HandlerSelection(null, null, null, null));
    assertThat(gateway.keepsConversations()).isFalse();
    assertThat(gateway.testers()).isNull();
    assertThat(gateway.connector()).isNull();
    assertThat(gateway.chat()).isFalse();
    // The chat version beside it is mapped as before
    assertThat(chat.gateway()).isNull();
    assertThat(chat.model()).isEqualTo("ollama");
    assertThat(chat.dataSources()).containsExactly("payroll");
    assertThat(chat.keepsConversations()).isTrue();
    assertThat(chat.connector()).isNull();
    assertThat(chat.chat()).isTrue();
  }

  @Test
  void givenAConnector_whenMapped_thenNoModelDataSourceBorrowedToolOrConversationAndItsBlock() {
    // Arrange: a connector of its airlock's tool server, whose airlock keeps conversations and
    // reads a data source, its space with a model of its own, and a chat version beside it
    Configuration configuration =
        parse(
            """
            apiVersion: aisolate.dev/v1
            kind: Space
            metadata: {name: records}
            spec:
              access: {roles: [employee]}
              llms: [{id: granite, provider: ollama, url: http://localhost:11434, model: m}]
              dataSources:
                - {id: minutes, url: "jdbc:postgresql://db.example.com:5432/minutes", secretRef: s1}
            ---
            apiVersion: aisolate.dev/v1
            kind: Airlock
            metadata: {name: archive}
            spec:
              space: records
              displayName: Archive
              access: {roles: [analyst], callers: ["*"], toolCallers: [agents]}
              conversations: {keep: true}
              dataSources:
                - {id: board, url: "jdbc:postgresql://db.example.com:5432/board", secretRef: s2}
              toolServers:
                - {id: archive, url: "https://archive.internal.example/mcp", audience: archive-api, secretRef: s3}
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: archive-v1}
            spec:
              airlock: archive
              version: v1
              description: The board's minutes, to lend.
              connector: {toolServer: archive}
              tools: [search_minutes, read_minutes]
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: archive-chat}
            spec:
              airlock: archive
              version: chat
              llm: granite
              prompt: p
            """);

    // Act
    AirlockDefinition connector =
        AirlockDefinition.from(configuration, configuration.airlockVersions().get("archive-v1"));
    AirlockDefinition chat =
        AirlockDefinition.from(configuration, configuration.airlockVersions().get("archive-chat"));

    // Assert: its airlock's identity and admission, its block, its tools as listed, in their
    // order; no model, prompt, data source, borrowed tool, handler or conversation of its own
    assertThat(connector.id()).isEqualTo("archive");
    assertThat(connector.version()).isEqualTo("v1");
    assertThat(connector.description()).isEqualTo("The board's minutes, to lend.");
    assertThat(connector.revision()).isEqualTo(configuration.revision());
    assertThat(connector.spaceId()).isEqualTo("records");
    assertThat(connector.name()).isEqualTo("Archive");
    assertThat(connector.access().roles()).containsExactly("employee", "analyst");
    assertThat(connector.access().toolCallers()).containsExactly("agents");
    assertThat(connector.connector()).isEqualTo(new AirlockVersionDocument.Connector("archive"));
    assertThat(connector.chat()).isFalse();
    assertThat(connector.gateway()).isNull();
    assertThat(connector.model()).isNull();
    assertThat(connector.systemPrompt()).isNull();
    assertThat(connector.tools()).containsExactly("search_minutes", "read_minutes");
    assertThat(connector.borrowed()).isEmpty();
    assertThat(connector.dataSources()).isEmpty();
    assertThat(connector.handlers()).isEqualTo(new HandlerSelection(null, null, null, null));
    assertThat(connector.keepsConversations()).isFalse();
    assertThat(connector.testers()).isNull();
    // The chat version beside it is mapped as before
    assertThat(chat.connector()).isNull();
    assertThat(chat.chat()).isTrue();
    assertThat(chat.model()).isEqualTo("ollama");
    assertThat(chat.dataSources()).containsExactly("board", "minutes");
    assertThat(chat.keepsConversations()).isTrue();
  }

  @Test
  void givenLlmAndDataSourcesOnSpaceAirlockAndVersion_whenMapped_thenResolvedAndAccessInherited() {
    // Arrange: the main LLM on the version; data sources on the space and the airlock, hr-documents
    // twice; the space lists employee, the airlock founder and employee again
    Configuration configuration =
        parse(
            """
            apiVersion: aisolate.dev/v1
            kind: Space
            metadata: {name: hr-acme}
            spec:
              access: {roles: [employee]}
              llms: [{id: granite, provider: ollama, url: http://ollama.example.com:11434, model: granite4.1:8b}]
              dataSources:
                - {id: acme_hr, url: "jdbc:postgresql://db.example.com:5432/acme_hr", secretRef: s1}
                - {id: hr-documents, url: "jdbc:postgresql://db.example.com:5432/acme_hr", secretRef: s2}
            ---
            apiVersion: aisolate.dev/v1
            kind: Airlock
            metadata: {name: hr-app}
            spec:
              space: hr-acme
              displayName: HR app
              access: {roles: [founder, employee], callers: [acme-chat]}
              dataSources:
                - {id: hr-documents, url: "jdbc:postgresql://docs.example.com:5432/documents", secretRef: s3}
                - {id: payroll, url: "jdbc:postgresql://db.example.com:5432/payroll", secretRef: s4}
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: hr-app-pilot}
            spec:
              airlock: hr-app
              version: pilot
              description: The pilot.
              preLLM:
                contextPreparator: {handlers: [HandbookPreparator]}
                conversationMemory: {handlers: [SessionMemory]}
              llm: qwen
              prompt: p
              tools: [export_payslips]
              postLLM:
                answerVerifier: {handlers: [SalaryVerifier]}
              llms: [{id: qwen, provider: ollama, url: http://ollama.example.com:11434, model: qwen3.6:27b-q4_K_M}]
              jar: {digest: "sha256:9f2c", tools: [read_records, export_payslips]}
            """);

    // Act
    AirlockDefinition airlock =
        AirlockDefinition.from(configuration, configuration.airlockVersions().get("hr-app-pilot"));

    // Assert: the version's own provider, each data source id once, sorted, the space's roles then
    // the airlock's, each once, the airlock's callers, the version's tools and handlers from its
    // jar
    assertThat(airlock.version()).isEqualTo("pilot");
    assertThat(airlock.description()).isEqualTo("The pilot.");
    assertThat(airlock.model()).isEqualTo("ollama");
    assertThat(airlock.dataSources()).containsExactly("acme_hr", "hr-documents", "payroll");
    assertThat(airlock.access().roles()).containsExactly("employee", "founder");
    assertThat(airlock.access().callers()).containsExactly("acme-chat");
    assertThat(airlock.tools()).containsExactly("export_payslips");
    assertThat(airlock.handlers())
        .isEqualTo(
            new HandlerSelection(
                "sha256:9f2c",
                List.of("HandbookPreparator"),
                List.of("SessionMemory"),
                List.of("SalaryVerifier")));
  }

  @Test
  void givenAVersionThatBorrows_whenMapped_thenItsOwnToolsApartFromThoseItBorrows() {
    // Arrange: tools of its own code, and two hr-contracts and budget lend it, in between
    Configuration configuration =
        parse(
            """
            apiVersion: aisolate.dev/v1
            kind: Space
            metadata: {name: planning}
            spec:
              access: {roles: [employee]}
              llms: [{id: granite, provider: ollama, url: http://localhost:11434, model: m}]
            ---
            apiVersion: aisolate.dev/v1
            kind: Airlock
            metadata: {name: workforce-cost}
            spec:
              space: planning
              access: {callers: ["*"]}
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: workforce-cost-v1}
            spec:
              airlock: workforce-cost
              version: v1
              llm: granite
              prompt: p
              tools: [read_records, hr-contracts/read_headcount, estimate_cost, budget/read_budget]
              jar: {digest: "sha256:9f2c", tools: [read_records, estimate_cost]}
            """);

    // Act
    AirlockDefinition airlock =
        AirlockDefinition.from(
            configuration, configuration.airlockVersions().get("workforce-cost-v1"));

    // Assert: a borrowed name is the lending airlock's tool, never one the pod takes for its own;
    // each list in spec.tools order
    assertThat(airlock.tools()).containsExactly("read_records", "estimate_cost");
    assertThat(airlock.borrowed())
        .containsExactly(
            new BorrowedTool("hr-contracts", "read_headcount"),
            new BorrowedTool("budget", "read_budget"));
  }

  @Test
  void givenAnAirlockThatKeepsConversations_whenMapped_thenTheDefinitionSaysSo() {
    // Arrange
    Configuration configuration = parse(oneVersion("conversations: {keep: true}"));

    // Act
    AirlockDefinition airlock =
        AirlockDefinition.from(configuration, configuration.airlockVersions().get("hr-v1"));

    // Assert
    assertThat(airlock.keepsConversations()).isTrue();
  }

  @Test
  void givenAnAirlockThatNamesNoConversations_whenMapped_thenTheDefinitionKeepsNone() {
    // Arrange: every airlock written before the setting
    Configuration configuration = parse(oneVersion(""));

    // Act
    AirlockDefinition airlock =
        AirlockDefinition.from(configuration, configuration.airlockVersions().get("hr-v1"));

    // Assert: off unless said
    assertThat(airlock.keepsConversations()).isFalse();
  }

  /** One version of one airlock, whose spec ends with {@code airlockSetting}. */
  private static String oneVersion(String airlockSetting) {
    return """
    apiVersion: aisolate.dev/v1
    kind: Space
    metadata: {name: acme}
    spec:
      access: {roles: [employee]}
      llms: [{id: granite, provider: ollama, url: http://localhost:11434, model: m}]
    ---
    apiVersion: aisolate.dev/v1
    kind: Airlock
    metadata: {name: hr}
    spec:
      space: acme
      access: {roles: [employee], callers: ["*"]}
      %s
    ---
    apiVersion: aisolate.dev/v1
    kind: AirlockVersion
    metadata: {name: hr-v1}
    spec:
      airlock: hr
      version: v1
      llm: granite
      prompt: p
    """
        .formatted(airlockSetting);
  }
}
