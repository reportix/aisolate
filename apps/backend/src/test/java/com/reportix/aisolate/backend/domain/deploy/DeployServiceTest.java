package com.reportix.aisolate.backend.domain.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.ConversationsFormDTO;
import com.reportix.aisolate.backend.domain.airlock.DataSourceFormDTO;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.airlock.LlmFormDTO;
import com.reportix.aisolate.backend.domain.airlock.ToolServerFormDTO;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.Metadata;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

class DeployServiceTest {

  private static final YAMLMapper YAML = new YAMLMapper();

  /** The project's code: two tools, a context preparator and a verifier. */
  private static final JarInspector.Contents CODE =
      new JarInspector.Contents(
          "sha256:ab",
          10,
          List.of(
              new JarInspector.Tool("read_records", "", "hr-acme-tools", "acme_hr", null),
              new JarInspector.Tool("aggregate_records", "", "hr-acme-tools", "acme_hr", null)),
          List.of(
              new JarInspector.Handler(
                  "HrDocumentsContextPreparator", "context_prep", 1, null, List.of()),
              new JarInspector.Handler("SalaryVerifier", "verifier", 1, null, List.of())),
          List.of(),
          "java");

  /** The version as the scan reads it, listing these tools, context preparators and verifiers. */
  private static JsonNode version(String tools, String preparators, String verifiers) {
    return YAML.readTree(
        """
        apiVersion: aisolate.dev/v1
        kind: AirlockVersion
        metadata: {name: hr-assistant-v1}
        spec:
          airlock: hr-assistant
          version: v1
          preLLM:
            contextPreparator: {handlers: [%s]}
          llm: granite
          prompt: You are the HR assistant.
          tools: [%s]
          postLLM:
            answerVerifier: {handlers: [%s]}
        """
            .formatted(preparators, tools, verifiers));
  }

  @Test
  void givenVerifierListedNowhere_whenWarnings_thenOneWarning() {
    // Arrange
    JsonNode version =
        version("read_records, aggregate_records", "HrDocumentsContextPreparator", "");

    // Act
    List<String> warnings = DeployService.warnings(version, CODE);

    // Assert
    assertThat(warnings)
        .containsExactly(
            "verifier SalaryVerifier of this project is listed nowhere and runs nowhere");
  }

  @Test
  void givenToolAndPreparatorListedNowhere_whenWarnings_thenOneWarningEach() {
    // Arrange
    JsonNode version = version("read_records", "", "SalaryVerifier");

    // Act
    List<String> warnings = DeployService.warnings(version, CODE);

    // Assert
    assertThat(warnings)
        .containsExactly(
            "tool aggregate_records of this project is not in tools, so the model cannot call it",
            "context preparator HrDocumentsContextPreparator of this project is listed nowhere and"
                + " runs nowhere");
  }

  @Test
  void givenAVersionSeeingABedrockModel_whenDeployed_thenANoticeSaysWhereItsRequestsGo() {
    // Arrange: Bedrock models on every level but the version's; the airlock's nova replaces the
    // install's whole, so that one is no Bedrock model any more
    String url = "https://bedrock-runtime.eu-central-1.amazonaws.com";
    String profile =
        "arn:aws:bedrock:eu-central-1:123456789012:inference-profile/eu.amazon.nova-micro-v1:0";
    GlobalDocument global =
        new GlobalDocument(
            new Metadata("aisolate"),
            new GlobalDocument.Spec(
                List.of(
                    new Llm(
                        "claude",
                        "bedrock",
                        url,
                        "anthropic.claude-haiku-4-5-20251001-v1:0",
                        "aisolate-llm-claude-ab12cd"),
                    new Llm(
                        "nova", "bedrock", url, "global.amazon.nova-2-lite-v1:0", "aisolate-llm-x"),
                    new Llm("granite", "ollama", "http://ollama:11434", "granite4.1:8b")),
                List.of()));
    Space space =
        new Space(
            "acme",
            "Acme",
            "",
            List.of(),
            List.of(),
            List.of(),
            List.of(
                LlmFormDTO.of(
                    new Llm(
                        "haiku",
                        "bedrock",
                        url,
                        "eu.anthropic.claude-haiku-4-5-20251001-v1:0",
                        "acme-llm-haiku-ab12cd"))),
            List.of(),
            "seed",
            null,
            null,
            null,
            null);
    Airlock airlock =
        new Airlock(
            "hr",
            "acme",
            1,
            1,
            "seed",
            null,
            null,
            null,
            STORED
                .form()
                .withLlms(
                    List.of(
                        LlmFormDTO.of(
                            new Llm(
                                "custom", "bedrock", url, profile, "acme-hr-llm-custom-ab12cd")),
                        LlmFormDTO.of(
                            new Llm("nova", "ollama", "http://ollama:11434", "nova:latest")))));
    AirlockVersionDocument version =
        new AirlockVersionDocument(
            new Metadata("hr-v1"),
            new AirlockVersionDocument.Spec(
                "hr",
                "v1",
                null,
                null,
                "qwen",
                "You are the HR assistant.",
                List.of(),
                null,
                List.of(new Llm("qwen", "ollama", "http://ollama:11434", "qwen3.6:27b")),
                null,
                null,
                null));

    // Act
    List<String> notices = DeployService.notices(version, global, space, airlock);

    // Assert: one line per Bedrock model the version sees, by id
    assertThat(notices)
        .containsExactly(
            "model claude: anthropic.claude-haiku-4-5-20251001-v1:0 is a model id: requests are"
                + " processed in the Region of its URL, eu-central-1.",
            "model custom: "
                + profile
                + " is no model id or profile AIsolate can place: AWS decides where requests are"
                + " processed.",
            "model haiku: eu.anthropic.claude-haiku-4-5-20251001-v1:0 is a geography profile:"
                + " requests are processed in one of the Regions of its geography, eu.");
  }

  static Stream<Arguments>
      givenAMemoryHandlerAndAnAirlockThatKeepsNone_whenDeployed_thenTheNoticeSaysSo() {
    String prefix =
        "conversationMemory: Airlock hr keeps no conversations (spec.conversations.keep),";
    return Stream.of(
        arguments(
            List.of("SessionMemory"),
            false,
            List.of(prefix + " so SessionMemory will remember nothing")),
        arguments(
            List.of("SessionMemory", "TopicMemory"),
            false,
            List.of(prefix + " so SessionMemory, TopicMemory will remember nothing")),
        arguments(List.of("SessionMemory"), true, List.of()),
        arguments(List.of(), false, List.of()));
  }

  @ParameterizedTest
  @MethodSource
  void givenAMemoryHandlerAndAnAirlockThatKeepsNone_whenDeployed_thenTheNoticeSaysSo(
      List<String> memoryHandlers, boolean keep, List<String> expected) {
    // Arrange: no Bedrock model anywhere, so no other notice
    GlobalDocument global =
        new GlobalDocument(
            new Metadata("aisolate"),
            new GlobalDocument.Spec(
                List.of(new Llm("granite", "ollama", "http://ollama:11434", "granite4.1:8b")),
                List.of()));
    Space space =
        new Space(
            "acme", "Acme", "", List.of(), List.of(), List.of(), List.of(), List.of(), "seed", null,
            null, null, null);
    Airlock airlock =
        new Airlock(
            "hr",
            "acme",
            1,
            1,
            "seed",
            null,
            null,
            null,
            STORED.form().withConversations(new ConversationsFormDTO(keep, null)));
    AirlockVersionDocument version =
        new AirlockVersionDocument(
            new Metadata("hr-v1"),
            new AirlockVersionDocument.Spec(
                "hr",
                "v1",
                null,
                new AirlockVersionDocument.PreLlm(
                    null, new AirlockVersionDocument.ConversationMemory(memoryHandlers)),
                "granite",
                "You are the HR assistant.",
                List.of(),
                null,
                List.of(),
                null,
                null,
                null));

    // Act
    List<String> notices = DeployService.notices(version, global, space, airlock);

    // Assert: the handlers would run and recall nothing, which the deploy alone can say
    assertThat(notices).isEqualTo(expected);
  }

  /**
   * The airlock as stored: one role, any caller, one agent that may call its tools, one data source
   * and one tool server, each with its Secret.
   */
  private static final Airlock STORED =
      new Airlock(
          "hr",
          "acme",
          1,
          1,
          "seed",
          null,
          null,
          null,
          new AirlockFormDTO(
              "hr",
              "HR",
              "Pay and leave.",
              List.of("employee"),
              List.of("*"),
              null,
              List.of("hr-agent"),
              List.of(),
              List.of(
                  new DataSourceFormDTO(
                      "hr", "jdbc:postgresql://db:5432/hr", "acme-hr-ds-hr-ab12cd", null, null)),
              null,
              null,
              List.of(
                  new ToolServerFormDTO(
                      "archive",
                      "https://archive.internal.example/mcp",
                      "archive-api",
                      null,
                      "acme-hr-ts-archive-k3x9pa",
                      null))));

  @ParameterizedTest
  @CsvSource({
    "HR,Pay and leave.,'',false",
    "HR,Pay leave and contracts.,'',true",
    "People,Pay and leave.,'',true",
    "HR,Pay and leave.,s3cret,true"
  })
  void givenFormFromTheFile_whenChanges_thenTrueOnlyWhenASaveWouldDiffer(
      String name, String description, String password, boolean expected) {
    // Arrange: the file's rows carry no Secret name; the stored one is kept, so it is no change
    AirlockFormDTO form =
        STORED
            .form()
            .withName(name)
            .withDescription(description)
            .withDataSources(
                List.of(
                    new DataSourceFormDTO(
                        "hr",
                        "jdbc:postgresql://db:5432/hr",
                        null,
                        password.isEmpty() ? null : "reader",
                        password.isEmpty() ? null : password)));

    // Act
    boolean changes = DeployService.changes(STORED, form);

    // Assert
    assertThat(changes).isEqualTo(expected);
  }

  static Stream<Arguments> givenToolServersFromTheForm_whenChanges_thenATypedSecretAloneChanges() {
    ToolServerFormDTO stored = STORED.toolServers().getFirst();
    return Stream.of(
        arguments(named("the stored row", stored), false),
        arguments(named("the row without its Secret's name", stored.withSecretRef("")), false),
        arguments(
            named(
                "a typed client secret",
                new ToolServerFormDTO(
                    stored.id(),
                    stored.url(),
                    stored.audience(),
                    stored.clientId(),
                    null,
                    "s3cret-Value-7")),
            true));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenToolServersFromTheForm_whenChanges_thenATypedSecretAloneChanges(
      ToolServerFormDTO row, boolean expected) {
    // Arrange: a row without a Secret name keeps the stored one, as a data source's does
    AirlockFormDTO form = STORED.form().withToolServers(List.of(row));

    // Act
    boolean changes = DeployService.changes(STORED, form);

    // Assert: a typed secret is always a change, as a typed password is
    assertThat(changes).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"hr-agent,false", "'',true", "hr-agent;ledger-agent,true", "ledger-agent,true"})
  void givenToolCallersFromTheFile_whenChanges_thenTrueWhenTheListDiffers(
      String toolCallers, boolean expected) {
    // Arrange: the deploy reports the airlock updated exactly when it saves it
    AirlockFormDTO form =
        STORED
            .form()
            .withToolCallers(toolCallers.isEmpty() ? List.of() : List.of(toolCallers.split(";")));

    // Act
    boolean changes = DeployService.changes(STORED, form);

    // Assert
    assertThat(changes).isEqualTo(expected);
  }

  static Stream<Arguments> givenOnlyTheLendingChanges_whenCompared_thenTheAirlockChanges() {
    LendingFormDTO lends =
        new LendingFormDTO(
            "v1",
            List.of(
                new LendingFormDTO.Borrower(
                    "planning", "workforce-cost", List.of("read_records"))));
    return Stream.of(
        arguments(named("a lending made", null), lends),
        arguments(named("a lending removed", lends), null),
        arguments(named("every entry withdrawn", lends), new LendingFormDTO("v1", List.of())),
        arguments(named("the version moved", lends), new LendingFormDTO("v2", lends.to())),
        arguments(
            named("a tool added", lends),
            new LendingFormDTO(
                "v1",
                List.of(
                    new LendingFormDTO.Borrower(
                        "planning",
                        "workforce-cost",
                        List.of("read_records", "aggregate_records"))))),
        arguments(
            named("another borrower", lends),
            new LendingFormDTO(
                "v1",
                List.of(
                    new LendingFormDTO.Borrower(
                        "sales", "workforce-cost", List.of("read_records"))))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenOnlyTheLendingChanges_whenCompared_thenTheAirlockChanges(
      LendingFormDTO stored, LendingFormDTO wanted) {
    // Arrange: everything else the file writes is what the airlock already holds
    Airlock airlock =
        new Airlock(
            STORED.id(),
            STORED.spaceId(),
            STORED.revision(),
            STORED.versions(),
            STORED.createdBy(),
            STORED.createdByName(),
            STORED.createdAt(),
            STORED.updatedAt(),
            STORED.form().withLending(stored));

    // Act
    boolean changes = DeployService.changes(airlock, STORED.form().withLending(wanted));

    // Assert: saved, so the block reaches the airlock and the deploy reports it updated
    assertThat(changes).isTrue();
  }
}
