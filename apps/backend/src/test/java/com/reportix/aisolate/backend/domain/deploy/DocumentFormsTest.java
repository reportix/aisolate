package com.reportix.aisolate.backend.domain.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.ConversationsFormDTO;
import com.reportix.aisolate.backend.domain.airlock.DataSourceFormDTO;
import com.reportix.aisolate.backend.domain.airlock.Documents;
import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.airlock.LlmFormDTO;
import com.reportix.aisolate.backend.domain.airlock.ToolServerFormDTO;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.builder.Effective;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.Metadata;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

class DocumentFormsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The install defines granite; the space and the airlock no model of their own. */
  private static final GlobalDocument GLOBAL =
      new GlobalDocument(
          new Metadata("aisolate"),
          new GlobalDocument.Spec(
              List.of(new Llm("granite", "ollama", "http://ollama:11434", "granite4.1:8b")),
              List.of()));

  /** The stored space: its developer and roles. */
  private static final Space SPACE =
      new Space(
          "hr-acme",
          "HR Acme",
          "",
          List.of("jasmine@example.com"),
          List.of(),
          List.of("ceo"),
          List.of(),
          List.of(),
          "seed",
          null,
          null,
          null,
          null);

  /** The stored airlock, from the AIsolate UI: who may ask it, and who may call its tools. */
  private static final AirlockFormDTO STORED_FORM =
      new AirlockFormDTO(
          "hr-assistant",
          "HR assistant",
          "From the UI.",
          List.of("employee"),
          List.of("*"),
          List.of("acme-batch"),
          List.of("hr-agent"),
          null,
          null,
          null,
          null,
          null);

  private static final Airlock AIRLOCK = stored(STORED_FORM);

  /** What the stored airlock lends before a deploy: v1's read_records to planning's budget. */
  private static final LendingFormDTO STORED_LENDING =
      new LendingFormDTO(
          "v1",
          List.of(new LendingFormDTO.Borrower("planning", "budget", List.of("read_records"))));

  /** The stored airlock with this form. */
  private static Airlock stored(AirlockFormDTO form) {
    return new Airlock("hr-assistant", "hr-acme", 1, 0, "seed", null, null, null, form);
  }

  /** What the project's jar carries: the tools and handlers the file lists. */
  private static final JarInspector.Contents CODE =
      new JarInspector.Contents(
          "sha256:ab",
          10,
          List.of(new JarInspector.Tool("read_records", "", "hr-acme-tools", "acme_hr", null)),
          List.of(
              new JarInspector.Handler(
                  "HrDocumentsContextPreparator", "context_prep", 1, null, List.of()),
              new JarInspector.Handler("SessionMemory", "memory", 1, null, List.of()),
              new JarInspector.Handler("SalaryVerifier", "verifier", 1, null, List.of())),
          List.of(),
          "java");

  private static final Map<String, String> VARIABLES =
      Map.of("HR_USERNAME", "reader", "HR_PASSWORD", "s3cret", "DOCS_PASSWORD", "d0cs");

  /** The airlock's document: its data sources with their logins from the variables. */
  private static final String AIRLOCK_DOCUMENT =
      """
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: hr-assistant}
      spec:
        dataSources:
          - id: acme_hr
            url: jdbc:postgresql://acme-db:5432/acme_hr
            username: ${HR_USERNAME}
            password: ${HR_PASSWORD}
          - id: hr-documents
            url: jdbc:postgresql://acme-db:5432/acme_hr
            username: preparator
            password: ${DOCS_PASSWORD}
      ---
      """;

  /** The version's document: what runs, with a model of its own whose URL reads a variable. */
  private static final String VERSION_DOCUMENT =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: hr-assistant-v1}
      spec:
        airlock: hr-assistant
        version: v1
        description: First version.
        preLLM:
          contextPreparator:
            handlers: [HrDocumentsContextPreparator]
          conversationMemory:
            handlers: [SessionMemory]
        llm: qwen
        prompt: You are the HR assistant.
        tools: [read_records]
        llms:
          - {id: qwen, provider: ollama, url: "${LLM_URL:-http://ollama:11434}", model: "qwen3.6:27b-q4_K_M"}
        postLLM:
          answerVerifier:
            handlers: [SalaryVerifier]
      """;

  private static final String PROJECT = AIRLOCK_DOCUMENT + VERSION_DOCUMENT;

  private static final String SPACE_DOCUMENT =
      """
      apiVersion: aisolate.dev/v1
      kind: Space
      metadata: {name: hr-acme}
      spec:
        access: {roles: [ceo]}
      ---
      """;

  /** The deploy's steps without the database: scan, then the strict parse into the form. */
  private static VersionFormDTO parse(String yaml) {
    return DocumentForms.toForm(
        DocumentForms.parse(DocumentForms.scan(yaml, VARIABLES), CODE, GLOBAL, SPACE, AIRLOCK));
  }

  private static List<String> refusal(String yaml) {
    return catchThrowableOfType(InvalidFormException.class, () -> parse(yaml)).getErrors();
  }

  @Test
  void givenProjectFile_whenScannedAndParsed_thenTheVersionLandsAndTheAirlockGetsTheLogins() {
    // Arrange
    DocumentForms.Project project = DocumentForms.scan(PROJECT, VARIABLES);

    // Act
    AirlockVersionDocument document = DocumentForms.parse(project, CODE, GLOBAL, SPACE, AIRLOCK);
    VersionFormDTO form = DocumentForms.toForm(document);
    AirlockFormDTO airlock = DocumentForms.toAirlockForm(project, SPACE, AIRLOCK);

    // Assert: the version is named by its airlock and label; the Secret names are the server's
    assertThat(project.name()).isEqualTo("hr-assistant-v1");
    assertThat(project.airlock()).isEqualTo("hr-assistant");
    assertThat(project.version()).isEqualTo("v1");
    assertThat(form.version()).isEqualTo("v1");
    assertThat(form.description()).isEqualTo("First version.");
    assertThat(form.contextPreparators()).containsExactly("HrDocumentsContextPreparator");
    assertThat(form.memoryHandlers()).containsExactly("SessionMemory");
    assertThat(form.llm()).isEqualTo("qwen");
    assertThat(form.llms())
        .containsExactly(
            LlmFormDTO.of(new Llm("qwen", "ollama", "http://ollama:11434", "qwen3.6:27b-q4_K_M")));
    assertThat(form.prompt()).isEqualTo("You are the HR assistant.");
    assertThat(form.tools()).containsExactly("read_records");
    assertThat(form.verifiers()).containsExactly("SalaryVerifier");
    assertThat(document.spec().jar().digest()).isEqualTo("sha256:ab");
    // Who may ask is the stored airlock's, the file says nothing of it
    assertThat(airlock.roles()).containsExactly("employee");
    assertThat(airlock.callers()).containsExactly("*");
    assertThat(airlock.clients()).containsExactly("acme-batch");
    assertThat(airlock.toolCallers()).containsExactly("hr-agent");
    assertThat(airlock.dataSources())
        .containsExactly(
            new DataSourceFormDTO(
                "acme_hr", "jdbc:postgresql://acme-db:5432/acme_hr", "", "reader", "s3cret"),
            new DataSourceFormDTO(
                "hr-documents",
                "jdbc:postgresql://acme-db:5432/acme_hr",
                "",
                "preparator",
                "d0cs"));
    String airlockDocument = project.airlockDocument().toString();
    assertThat(airlockDocument.contains("s3cret")).as("the password in the document").isFalse();
    assertThat(airlockDocument.contains("d0cs")).as("the other password in the document").isFalse();
  }

  static Stream<Arguments> givenNotOneVersionAndAtMostItsAirlock_whenScan_thenRefused() {
    return Stream.of(
        // A misspelt kind takes the same branch
        arguments(named("a Space", SPACE_DOCUMENT + PROJECT)),
        arguments(named("none", null)),
        arguments(named("an Airlock alone", AIRLOCK_DOCUMENT)),
        arguments(named("two versions", VERSION_DOCUMENT + "---\n" + VERSION_DOCUMENT)),
        arguments(named("two airlocks", AIRLOCK_DOCUMENT + PROJECT)));
  }

  @ParameterizedTest
  @MethodSource
  void givenNotOneVersionAndAtMostItsAirlock_whenScan_thenRefused(String yaml) {
    // Arrange

    // Act
    List<String> errors = refusal(yaml);

    // Assert
    assertThat(errors)
        .containsExactly(
            "aisolate.yaml: a project is one AirlockVersion and at most its Airlock; the Space is"
                + " defined in the AIsolate UI");
  }

  static Stream<Arguments> givenFieldNotTheProjectsToWrite_whenScan_thenRefused() {
    return Stream.of(
        arguments(
            named(
                "a space on the airlock",
                PROJECT.replace(
                    "spec:\n  dataSources:", "spec:\n  space: hr-acme\n  dataSources:")),
            "aisolate.yaml: Airlock hr-assistant: spec.space is AISOLATE_SPACE's to set; leave it"
                + " out"),
        arguments(
            named(
                "a data source Secret name",
                PROJECT.replace(
                    "    - id: hr-documents\n",
                    "    - id: hr-documents\n      secretRef: other\n")),
            "aisolate.yaml: Airlock hr-assistant: spec.dataSources[1].secretRef is AIsolate's to"
                + " set; give username and password"),
        arguments(
            named(
                "a model Secret name on the version",
                PROJECT.replace(
                    "  llms:\n    - {id: qwen,", "  llms:\n    - {id: qwen, secretRef: other,")),
            "aisolate.yaml: AirlockVersion hr-assistant-v1: spec.llms[0].secretRef is AIsolate's"
                + " to set; give the model's API key in the AIsolate UI"),
        // A Bedrock model has access keys, not an API key
        arguments(
            named(
                "a Bedrock model Secret name on the airlock",
                PROJECT.replace(
                    "spec:\n  dataSources:",
                    "spec:\n  llms:\n    - {id: nova, provider: bedrock, url:"
                        + " \"https://bedrock-runtime.eu-central-1.amazonaws.com\", model:"
                        + " \"eu.amazon.nova-micro-v1:0\", secretRef: other}\n  dataSources:")),
            "aisolate.yaml: Airlock hr-assistant: spec.llms[0].secretRef is AIsolate's to set; give"
                + " the model's access keys in the AIsolate UI"),
        arguments(
            named(
                "a jar",
                PROJECT.replace(
                    "  version: v1\n", "  version: v1\n  jar: {digest: \"sha256:cd\"}\n")),
            "aisolate.yaml: AirlockVersion hr-assistant-v1: spec.jar is the deploy's to set"),
        // A deploy brings code, which a gateway never runs
        arguments(
            named(
                "a gateway block",
                PROJECT.replace(
                    "  version: v1\n", "  version: v1\n  gateway: {models: [granite]}\n")),
            "aisolate.yaml: AirlockVersion hr-assistant-v1: spec.gateway: a gateway takes no code;"
                + " create it in the AIsolate UI or through the API"),
        // The key alone makes a gateway, to the loader as here
        arguments(
            named(
                "an empty gateway block",
                PROJECT.replace("  version: v1\n", "  version: v1\n  gateway:\n")),
            "aisolate.yaml: AirlockVersion hr-assistant-v1: spec.gateway: a gateway takes no code;"
                + " create it in the AIsolate UI or through the API"),
        arguments(
            named(
                "an airlock of another name",
                PROJECT.replace("metadata: {name: hr-assistant}", "metadata: {name: other}")),
            "aisolate.yaml: Airlock other: metadata.name must be the AirlockVersion's spec.airlock,"
                + " hr-assistant"),
        // The loader would skip it as another group's, and the deploy find no version
        arguments(
            named(
                "another API group",
                VERSION_DOCUMENT.replace(
                    "apiVersion: aisolate.dev/v1", "apiVersion: aisolate.io/v1")),
            "aisolate.yaml: AirlockVersion hr-assistant-v1: apiVersion aisolate.io/v1 is not"
                + " aisolate.dev/v1"),
        arguments(
            named("no airlock", VERSION_DOCUMENT.replace("  airlock: hr-assistant\n", "")),
            "aisolate.yaml: AirlockVersion hr-assistant-v1: spec.airlock is required"),
        arguments(
            named(
                "a key written twice",
                PROJECT.replace("  llm: qwen\n", "  llm: qwen\n  llm: granite\n")),
            "aisolate.yaml: Duplicate Object property \"llm\""));
  }

  @ParameterizedTest
  @MethodSource
  void givenFieldNotTheProjectsToWrite_whenScan_thenRefused(String yaml, String expected) {
    // Arrange

    // Act
    List<String> errors = refusal(yaml);

    // Assert
    assertThat(errors).containsExactly(expected);
  }

  static Stream<Arguments> givenAProjectVersionWithAConnectorBlock_whenScanned_thenRefused() {
    return Stream.of(
        arguments(named("a block", "{toolServer: archive}")),
        // The key alone makes a connector, to the loader as here
        arguments(named("an empty block", "{}")),
        arguments(named("the key alone", "")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenAProjectVersionWithAConnectorBlock_whenScanned_thenRefused(String block) {
    // Arrange
    String yaml = PROJECT.replace("  version: v1\n", "  version: v1\n  connector: " + block + "\n");

    // Act
    InvalidFormException thrown =
        catchThrowableOfType(InvalidFormException.class, () -> DocumentForms.scan(yaml, VARIABLES));

    // Assert: a deploy brings code, which a connector never runs
    assertThat(thrown).isNotNull();
    assertThat(thrown.getErrors())
        .containsExactly(
            "aisolate.yaml: AirlockVersion hr-assistant-v1: spec.connector: a connector takes no"
                + " code; create it in the AIsolate UI or through the API");
  }

  static Stream<Arguments>
      givenAProjectAirlockWithToolServers_whenScanned_thenRefusedAndNothingDropped() {
    return Stream.of(
        arguments(
            named(
                "a tool server",
                "[{id: archive, url: \"https://archive.internal.example/mcp\", audience:"
                    + " archive-api}]")),
        // Were it read, each would withdraw every tool server the airlock defines: the key alone is
        // refused
        arguments(named("no tool server", "[]")),
        arguments(named("the key alone", "")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenAProjectAirlockWithToolServers_whenScanned_thenRefusedAndNothingDropped(String block) {
    // Arrange
    String yaml =
        PROJECT.replace(
            "spec:\n  dataSources:", "spec:\n  toolServers: " + block + "\n  dataSources:");

    // Act
    InvalidFormException thrown =
        catchThrowableOfType(InvalidFormException.class, () -> DocumentForms.scan(yaml, VARIABLES));

    // Assert: refused before any form, so no airlock is saved without the tool servers it wrote
    assertThat(thrown).isNotNull();
    assertThat(thrown.getErrors())
        .containsExactly(
            "aisolate.yaml: Airlock hr-assistant: spec.toolServers: a deploy does not write an"
                + " airlock's tool servers");
  }

  @Test
  void givenAirlockDocumentWritingSomeFields_whenToAirlockForm_thenTheyReplaceAndTheRestStays() {
    // Arrange: the stored airlock lists employee and acme-batch; the file writes a name and roles
    String yaml =
        PROJECT.replace(
            "spec:\n  dataSources:",
            "spec:\n  displayName: HR\n  access: {roles: [founder]}\n  dataSources:");

    // Act
    AirlockFormDTO form =
        DocumentForms.toAirlockForm(DocumentForms.scan(yaml, VARIABLES), SPACE, AIRLOCK);

    // Assert: the callers, clients and tool callers the file leaves out stay
    assertThat(form.name()).isEqualTo("HR");
    assertThat(form.description()).isEqualTo("From the UI.");
    assertThat(form.roles()).containsExactly("founder");
    assertThat(form.callers()).containsExactly("*");
    assertThat(form.clients()).containsExactly("acme-batch");
    assertThat(form.toolCallers()).containsExactly("hr-agent");
  }

  @ParameterizedTest
  @CsvSource({"'{clients: [acme-etl]}', acme-etl", "'{clients: []}', ''"})
  void givenAirlockDocumentWritingClients_whenToAirlockForm_thenTheyReplaceTheStoredOnes(
      String access, String expected) {
    // Arrange: an empty list is written too, so it replaces the stored acme-batch
    String yaml =
        PROJECT.replace("spec:\n  dataSources:", "spec:\n  access: " + access + "\n  dataSources:");

    // Act
    AirlockFormDTO form =
        DocumentForms.toAirlockForm(DocumentForms.scan(yaml, VARIABLES), SPACE, AIRLOCK);

    // Assert
    assertThat(form.clients()).isEqualTo(expected.isEmpty() ? List.of() : List.of(expected));
    assertThat(form.roles()).containsExactly("employee");
  }

  @ParameterizedTest
  @CsvSource({"'{toolCallers: [agents]}', agents", "'{toolCallers: []}', ''"})
  void givenAirlockDocumentWritingToolCallers_whenToAirlockForm_thenTheyReplaceTheStoredOnes(
      String access, String expected) {
    // Arrange: an empty list is written too, so it closes the door the stored hr-agent had
    String yaml =
        PROJECT.replace("spec:\n  dataSources:", "spec:\n  access: " + access + "\n  dataSources:");

    // Act
    AirlockFormDTO form =
        DocumentForms.toAirlockForm(DocumentForms.scan(yaml, VARIABLES), SPACE, AIRLOCK);

    // Assert: the rest of who may ask is the stored airlock's
    assertThat(form.toolCallers()).isEqualTo(expected.isEmpty() ? List.of() : List.of(expected));
    assertThat(form.clients()).containsExactly("acme-batch");
    assertThat(form.roles()).containsExactly("employee");
  }

  @Test
  void givenANewAirlockWritingToolCallers_whenToAirlockForm_thenItStartsWithThem() {
    // Arrange: the deploy creates the airlock, so there is no stored list to keep
    String yaml =
        PROJECT.replace(
            "spec:\n  dataSources:", "spec:\n  access: {toolCallers: [agents]}\n  dataSources:");

    // Act
    AirlockFormDTO form =
        DocumentForms.toAirlockForm(DocumentForms.scan(yaml, VARIABLES), SPACE, null);

    // Assert
    assertThat(form.toolCallers()).containsExactly("agents");
  }

  @Test
  void givenAWildcardToolCaller_whenToAirlockForm_thenTheLoaderRefusesItInItsWords() {
    // Arrange
    String yaml =
        PROJECT.replace(
            "spec:\n  dataSources:", "spec:\n  access: {toolCallers: ['*']}\n  dataSources:");

    // Act
    Throwable thrown =
        catchThrowable(
            () -> DocumentForms.toAirlockForm(DocumentForms.scan(yaml, VARIABLES), SPACE, AIRLOCK));

    // Assert
    assertThat(((InvalidFormException) thrown).getErrors())
        .containsExactly(
            "aisolate.yaml: Airlock hr-assistant: spec.access.toolCallers * is no wildcard: list"
                + " each client id");
  }

  static Stream<Arguments>
      givenAProjectAirlockWithALendingBlock_whenToAirlockForm_thenTheFormHoldsIt() {
    return Stream.of(
        arguments(
            named(
                "a lending",
                "{version: v1, to: [{space: hr-acme, airlock: hr-contracts, tools:"
                    + " [read_records]}]}"),
            new LendingFormDTO(
                "v1",
                List.of(
                    new LendingFormDTO.Borrower(
                        "hr-acme", "hr-contracts", List.of("read_records"))))),
        // Written, the block replaces the stored one whole: each of these withdraws every entry
        arguments(
            named("no borrowing airlock", "{version: v1, to: []}"),
            new LendingFormDTO("v1", List.of())),
        arguments(named("an empty block", "{}"), new LendingFormDTO(null, List.of())),
        arguments(named("the key alone", ""), null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenAProjectAirlockWithALendingBlock_whenToAirlockForm_thenTheFormHoldsIt(
      String block, LendingFormDTO expected) {
    // Arrange: the stored airlock lends; the file writes the key
    String yaml =
        PROJECT.replace("spec:\n  dataSources:", "spec:\n  lending: " + block + "\n  dataSources:");
    DocumentForms.Project project = DocumentForms.scan(yaml, VARIABLES);
    Airlock stored = stored(STORED_FORM.withLending(STORED_LENDING));

    // Act
    AirlockFormDTO form = DocumentForms.toAirlockForm(project, SPACE, stored);

    // Assert: what the file wrote, never the stored block beside it
    assertThat(form.lending()).isEqualTo(expected);
  }

  @Test
  void givenAProjectAirlockWithoutLending_whenToAirlockForm_thenTheStoredOneIsKept() {
    // Arrange: the file's Airlock writes only what the stored airlock already says, and no lending
    String yaml =
        """
        apiVersion: aisolate.dev/v1
        kind: Airlock
        metadata: {name: hr-assistant}
        spec:
          description: From the UI.
        ---
        """
            + VERSION_DOCUMENT;
    Airlock stored = stored(STORED_FORM.withLending(STORED_LENDING));

    // Act
    AirlockFormDTO form =
        DocumentForms.toAirlockForm(DocumentForms.scan(yaml, VARIABLES), SPACE, stored);

    // Assert: kept, and the deploy reads the airlock as unchanged, so it saves nothing over it: a
    // deploy never withdraws a lending it was not asked to
    assertThat(form.lending()).isEqualTo(STORED_LENDING);
    assertThat(DeployService.changes(stored, form)).isFalse();
  }

  @Test
  void givenAStoredToolServer_whenAProjectsAirlockIsDeployed_thenItIsKeptAndNothingChanges() {
    // Arrange: the AIsolate UI defined a tool server and gave it its Secret; the file's Airlock
    // writes only what the stored airlock already says, and a deploy writes no tool server
    String yaml =
        """
        apiVersion: aisolate.dev/v1
        kind: Airlock
        metadata: {name: hr-assistant}
        spec:
          description: From the UI.
        ---
        """
            + VERSION_DOCUMENT;
    ToolServerFormDTO archive =
        new ToolServerFormDTO(
            "archive",
            "https://archive.internal.example/mcp",
            "archive-api",
            null,
            "hr-acme-hr-assistant-ts-archive-k3x9pa",
            null);
    Airlock stored = stored(STORED_FORM.withToolServers(List.of(archive)));

    // Act
    AirlockFormDTO form =
        DocumentForms.toAirlockForm(DocumentForms.scan(yaml, VARIABLES), SPACE, stored);

    // Assert: kept with the Secret it names, and the airlock reads as unchanged, so the deploy
    // saves nothing over it
    assertThat(form.toolServers()).containsExactly(archive);
    assertThat(form.toolServers().getFirst().secretRef())
        .isEqualTo("hr-acme-hr-assistant-ts-archive-k3x9pa");
    assertThat(DeployService.changes(stored, form)).isFalse();
  }

  @Test
  void
      givenAProjectAirlockWithAWildcardLentTool_whenToAirlockForm_thenTheLoaderRefusesItInItsWords() {
    // Arrange
    String yaml =
        PROJECT.replace(
            "spec:\n  dataSources:",
            "spec:\n  lending: {version: v1, to: [{space: hr-acme, airlock: hr-contracts, tools:"
                + " ['*']}]}\n  dataSources:");
    DocumentForms.Project project = DocumentForms.scan(yaml, VARIABLES);

    // Act
    InvalidFormException thrown =
        catchThrowableOfType(
            InvalidFormException.class, () -> DocumentForms.toAirlockForm(project, SPACE, AIRLOCK));

    // Assert: the loader's refusal, in its words, as for a wildcard tool caller
    assertThat(thrown).isNotNull();
    assertThat(thrown.getErrors())
        .containsExactly(
            "aisolate.yaml: Airlock hr-assistant: spec.lending.to[0].tools * is no wildcard: list"
                + " each tool");
  }

  @Test
  void givenAProjectVersionThatBorrows_whenToForm_thenItsToolsAreKeptAsWritten() {
    // Arrange: read_records is the code's, hr-contracts/read_headcount another airlock's
    String yaml =
        PROJECT.replace(
            "  tools: [read_records]\n", "  tools: [read_records, hr-contracts/read_headcount]\n");
    DocumentForms.Project project = DocumentForms.scan(yaml, VARIABLES);

    // Act: the form, the definition stored from it, and the document the cluster is given
    VersionFormDTO form =
        DocumentForms.toForm(DocumentForms.parse(project, CODE, GLOBAL, SPACE, AIRLOCK));
    AirlockVersionRepository.Row stored =
        new AirlockVersionRepository.Row(
            "hr-assistant",
            "hr-acme",
            "v1",
            "First version.",
            1,
            "jasmine",
            null,
            null,
            null,
            JSON.readTree(form.toDefinitionJson(JSON)),
            CODE,
            false,
            null);
    AirlockVersionDocument rendered =
        Documents.toAirlockVersion(Effective.of(stored, other -> null).orElseThrow(), stored);

    // Assert
    assertThat(form.tools()).containsExactly("read_records", "hr-contracts/read_headcount");
    assertThat(VersionFormDTO.from(stored, JSON).tools())
        .containsExactly("read_records", "hr-contracts/read_headcount");
    assertThat(rendered.spec().tools())
        .containsExactly("read_records", "hr-contracts/read_headcount");
  }

  @Test
  void givenAFileWithoutConversations_whenDeployed_thenTheStoredSettingStays() {
    // Arrange: the AIsolate UI set the airlock to keep conversations; the file's Airlock names none
    ConversationsFormDTO kept = new ConversationsFormDTO(true, 30);
    Airlock stored = stored(STORED_FORM.withConversations(kept));

    // Act
    AirlockFormDTO form =
        DocumentForms.toAirlockForm(DocumentForms.scan(PROJECT, VARIABLES), SPACE, stored);

    // Assert: a deploy that says nothing of conversations neither stops nor starts keeping them
    assertThat(form.conversations()).isEqualTo(kept);
  }

  static Stream<Arguments> givenAFileThatSetsKeep_whenDeployed_thenTheFormKeeps() {
    ConversationsFormDTO kept = new ConversationsFormDTO(true, 30);
    return Stream.of(
        arguments("{keep: true}", ConversationsFormDTO.OFF, new ConversationsFormDTO(true, null)),
        arguments(
            "{keep: true, retentionDays: 45}",
            ConversationsFormDTO.OFF,
            new ConversationsFormDTO(true, 45)),
        // Written, it replaces the stored one whole: the days are not carried over
        arguments("{keep: false}", kept, new ConversationsFormDTO(false, null)),
        // Written empty, it says no keep: only keep: true keeps
        arguments("{}", kept, ConversationsFormDTO.OFF));
  }

  @ParameterizedTest
  @MethodSource
  void givenAFileThatSetsKeep_whenDeployed_thenTheFormKeeps(
      String written, ConversationsFormDTO before, ConversationsFormDTO expected) {
    // Arrange
    String yaml =
        PROJECT.replace(
            "spec:\n  dataSources:", "spec:\n  conversations: " + written + "\n  dataSources:");
    Airlock stored = stored(STORED_FORM.withConversations(before));

    // Act
    AirlockFormDTO form =
        DocumentForms.toAirlockForm(DocumentForms.scan(yaml, VARIABLES), SPACE, stored);

    // Assert
    assertThat(form.conversations()).isEqualTo(expected);
  }

  @Test
  void givenNoStoredAirlock_whenToAirlockForm_thenItsIdNamesItAndTheLoginLands() {
    // Arrange: the callers stay empty for the create to default to *
    DocumentForms.Project project = DocumentForms.scan(PROJECT, VARIABLES);

    // Act
    AirlockFormDTO form = DocumentForms.toAirlockForm(project, SPACE, null);

    // Assert
    assertThat(form.id()).isEqualTo("hr-assistant");
    assertThat(form.name()).isEqualTo("hr-assistant");
    assertThat(form.roles()).isEmpty();
    assertThat(form.callers()).isEmpty();
    assertThat(form.dataSources().getFirst().password()).isEqualTo("s3cret");
    // An airlock a deploy creates keeps no conversations unless its file says so
    assertThat(form.conversations()).isEqualTo(ConversationsFormDTO.OFF);
    // and has no tool server: a deploy writes none
    assertThat(form.toolServers()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "hr-acme-hr-assistant-llm-claude-ab12cd|hr-acme-hr-assistant-llm-claude-ab12cd",
        // The admin has not given the model its keys in the AIsolate UI: the loader's own rule
        "''|aisolate.yaml: Airlock hr-assistant: spec.llms[0].secretRef is required: a Bedrock"
            + " model's access keys are in its Secret, so it is defined on AIsolate, a space or an"
            + " airlock"
      })
  void
      givenAirlockDocumentListingABedrockModel_whenToAirlockForm_thenTheStoredSecretKeptElseRefused(
          String storedRef, String expected) {
    // Arrange: the stored airlock's model of that id, with its Secret, or no such model
    String url = "https://bedrock-runtime.eu-central-1.amazonaws.com";
    String model = "eu.anthropic.claude-haiku-4-5-20251001-v1:0";
    Airlock stored =
        new Airlock(
            "hr-assistant",
            "hr-acme",
            1,
            0,
            "seed",
            null,
            null,
            null,
            STORED_FORM.withLlms(
                storedRef.isEmpty()
                    ? List.of()
                    : List.of(LlmFormDTO.of(new Llm("claude", "bedrock", url, model, storedRef)))));
    DocumentForms.Project project =
        DocumentForms.scan(
            PROJECT.replace(
                "spec:\n  dataSources:",
                "spec:\n  llms:\n    - {id: claude, provider: bedrock, url: \""
                    + url
                    + "\", model: \""
                    + model
                    + "\"}\n  dataSources:"),
            VARIABLES);

    // Act: the model's Secret as the form keeps it, or the refusal
    List<String> outcome;
    try {
      outcome =
          DocumentForms.toAirlockForm(project, SPACE, stored).llms().stream()
              .map(LlmFormDTO::secretRef)
              .toList();
    } catch (InvalidFormException refused) {
      outcome = refused.getErrors();
    }

    // Assert: a kept Secret is the save's to check against the model's URL and provider
    assertThat(outcome).containsExactly(expected);
  }

  static Stream<Arguments> givenDocumentWithAnUnknownField_whenParsed_thenTheLoaderRefusesIt() {
    return Stream.of(
        arguments(
            "Airlock",
            PROJECT.replace("spec:\n  dataSources:", "spec:\n  colour: blue\n  dataSources:"),
            "colour"),
        arguments(
            "AirlockVersion",
            PROJECT.replace("  version: v1\n", "  version: v1\n  colour: blue\n"),
            "colour"),
        // A version holds no credential, so no data source: the loader knows no such field
        arguments(
            "AirlockVersion",
            PROJECT.replace("  version: v1\n", "  version: v1\n  dataSources: []\n"),
            "dataSources"));
  }

  @ParameterizedTest
  @MethodSource
  void givenDocumentWithAnUnknownField_whenParsed_thenTheLoaderRefusesIt(
      String kind, String yaml, String field) {
    // Arrange
    DocumentForms.Project project = DocumentForms.scan(yaml, VARIABLES);

    // Act
    Throwable thrown =
        catchThrowable(() -> {
          if (kind.equals("Airlock")) {
            DocumentForms.toAirlockForm(project, SPACE, AIRLOCK);
          } else {
            DocumentForms.parse(project, CODE, GLOBAL, SPACE, AIRLOCK);
          }
        });

    // Assert
    assertThat(((InvalidFormException) thrown).getErrors())
        .singleElement()
        .asString()
        .startsWith("aisolate.yaml: " + kind + " hr-assistant")
        .contains(field);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        // granite is the install's; the file's own llms are the version's
        "llm: qwen|llm: granite|''",
        "llm: qwen|llm: gemma|aisolate.yaml: AirlockVersion hr-assistant-v1: llm: no model named"
            + " gemma in this airlock's space or globally",
        "'  llm: qwen\n'|''|aisolate.yaml: AirlockVersion hr-assistant-v1: llm: name the model"
            + " that answers, for example granite",
        "model: \"qwen3.6:27b-q4_K_M\"|model: ' '|aisolate.yaml: AirlockVersion hr-assistant-v1:"
            + " spec.llms[0].model is required",
        // A Bedrock model's keys are in its Secret, which a version never names
        "provider: ollama, url: \"${LLM_URL:-http://ollama:11434}\", model:"
            + " \"qwen3.6:27b-q4_K_M\"|provider: bedrock, url:"
            + " \"https://bedrock-runtime.eu-central-1.amazonaws.com\", model:"
            + " \"eu.anthropic.claude-haiku-4-5-20251001-v1:0\"|aisolate.yaml: AirlockVersion"
            + " hr-assistant-v1: llms[0].provider: a version's model takes no credential, and a"
            + " Bedrock model needs its access keys; define it on its airlock"
      })
  void givenMainLlm_whenParsed_thenItResolvesOrIsRefusedOnItsField(
      String from, String to, String expected) {
    // Arrange
    String yaml = PROJECT.replace(from, to);

    // Act
    Throwable thrown = catchThrowable(() -> parse(yaml));

    // Assert
    if (expected.isEmpty()) {
      assertThat(thrown).isNull();
    } else {
      assertThat(((InvalidFormException) thrown).getErrors()).containsExactly(expected);
    }
  }

  @Test
  void givenUnsetVariable_whenScan_thenRefusedByNameAndNoValueEchoed() {
    // Arrange
    Map<String, String> variables = Map.of("HR_USERNAME", "reader", "DOCS_PASSWORD", "d0cs");

    // Act
    InvalidFormException thrown =
        catchThrowableOfType(
            InvalidFormException.class, () -> DocumentForms.scan(PROJECT, variables));

    // Assert
    assertThat(thrown.getErrors()).containsExactly("variable HR_PASSWORD is not set");
  }

  @Test
  void givenVariablesThatAreNoObjectOfStrings_whenRead_thenRefusedWithoutEcho() {
    // Arrange: one catch for every shape; this one would echo a value
    String variables = "not json hunter2";

    // Act
    InvalidFormException thrown =
        catchThrowableOfType(
            InvalidFormException.class, () -> DocumentForms.readVariables(variables));

    // Assert
    assertThat(thrown.getErrors()).containsExactly("variables: a JSON object of names to values");
  }
}
