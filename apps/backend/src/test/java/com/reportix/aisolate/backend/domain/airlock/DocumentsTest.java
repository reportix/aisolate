package com.reportix.aisolate.backend.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.DataSource;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.Metadata;
import com.reportix.aisolate.config.SpaceDocument;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

class DocumentsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final YAMLMapper YAML = new YAMLMapper();
  private static final String DB = "jdbc:postgresql://db:5432/hr";

  private static final Llm GRANITE =
      new Llm("granite", "ollama", "http://ollama:11434", "granite4.1:8b");
  private static final Llm NOMIC =
      new Llm("nomic", "ollama", "http://ollama:11434", "nomic-embed-text");

  private static final GlobalDocument GLOBAL =
      new GlobalDocument(
          new Metadata("aisolate"),
          new GlobalDocument.Spec(
              List.of(GRANITE), List.of(new DataSource("audit", DB, "aisolate-ds-audit-e5f6a7"))));

  private static final Space SPACE =
      new Space(
          "hr-space",
          "HR",
          "People data.",
          List.of("nora@example.com"),
          List.of("guest@example.com"),
          List.of("ceo", "hr"),
          List.of(LlmFormDTO.of(NOMIC)),
          List.of(new DataSourceFormDTO("acme_hr", DB, "hr-space-ds-acme-hr-a1b2c3", null, null)),
          "jasmine",
          null,
          null,
          null,
          null);

  /** A stored airlock of hr-space, its form flat as the row holds it. */
  private static Airlock airlock(AirlockFormDTO form, int versions) {
    return new Airlock(form.id(), "hr-space", 5, versions, "jasmine", null, null, null, form);
  }

  /** A stored airlock of hr-space that names its callers and what it keeps of conversations. */
  private static Airlock airlock(ConversationsFormDTO conversations) {
    return airlock(
        new AirlockFormDTO(
            "hr-contracts",
            "HR contracts",
            "",
            List.of(),
            List.of("*"),
            null,
            null,
            null,
            null,
            conversations,
            null,
            null),
        1);
  }

  /** The spec of the airlock's document as the cluster and its pods read it. */
  private static JsonNode renderedSpec(Airlock airlock) {
    return YAML.readTree(ConfigurationLoader.toYaml(List.of(Documents.toAirlock(airlock))))
        .path("spec");
  }

  /** A stored version of hr-app, its definition flat as the row holds it. */
  private static AirlockVersionRepository.Row version(
      String version, String definition, JarInspector.Contents jar) {
    return new AirlockVersionRepository.Row(
        "hr-app",
        "hr-space",
        version,
        "Version " + version + ".",
        2,
        "jasmine",
        null,
        null,
        null,
        JSON.readTree(definition),
        jar,
        false,
        null);
  }

  @Test
  void
      givenSpaceAirlocksAndVersions_whenToDocuments_thenRefsLlmsAndDataSourcesResolveAndJarOnTheDeployedVersion() {
    // Arrange: hr-app has a deployed v1 and a v2 saved in the UI; hr-idle has no version yet
    JarInspector.Contents jar =
        new JarInspector.Contents(
            "sha256:ab",
            10,
            List.of(
                new JarInspector.Tool("read_records", "", "hr-tools", "acme_hr", null),
                new JarInspector.Tool("aggregate_records", "", "hr-tools", "acme_hr", null)),
            List.of(new JarInspector.Handler("SalaryVerifier", "verifier", 1, null, List.of())),
            List.of(new JarInspector.RuleSet("hr.compensation", 2)),
            "java");
    AirlockFormDTO app =
        new AirlockFormDTO(
            "hr-app",
            "HR app",
            "",
            List.of("employee"),
            List.of("acme-chat"),
            List.of("acme-batch"),
            List.of("hr-agent"),
            List.of(
                LlmFormDTO.of(
                    new Llm("granite", "ollama", "http://ollama-hr:11434", "granite4.1:8b"))),
            List.of(
                new DataSourceFormDTO(
                    "acme_hr", DB, "hr-space-hr-app-ds-acme-hr-b2c3d4", null, null),
                new DataSourceFormDTO(
                    "hr-documents", DB, "hr-space-hr-app-ds-hr-documents-d4e5f6", null, null)),
            null,
            null,
            null);
    AirlockFormDTO idle =
        new AirlockFormDTO(
            "hr-idle",
            "HR idle",
            "",
            List.of(),
            List.of("*"),
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    String deployed =
        """
        {"llm":"granite","prompt":"p","tools":["read_records"],"verifiers":["SalaryVerifier"],
         "context_preparators":[],"memory_handlers":[],"llms":[]}
        """;
    String drafted =
        """
        {"llm":"qwen","prompt":"q","tools":[],"verifiers":[],"context_preparators":[],
         "memory_handlers":[],
         "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"qwen3"}]}
        """;

    // Act
    List<Object> documents = new ArrayList<>();
    documents.add(GLOBAL);
    documents.addAll(
        Documents.toDocuments(
            SPACE,
            List.of(airlock(app, 2), airlock(idle, 0)),
            List.of(version("v1", deployed, jar), version("v2", drafted, null))));
    Configuration configuration =
        ConfigurationLoader.parse(Map.of("documents.yaml", ConfigurationLoader.toYaml(documents)));

    // Assert: the loader accepts the four kinds, an airlock without a version included
    assertThat(configuration.global()).isEqualTo(GLOBAL);
    SpaceDocument.Spec space = configuration.spaces().get("hr-space").spec();
    assertThat(space.displayName()).isEqualTo("HR");
    // The roles ask; developers are the UI's and never reach the cluster.
    assertThat(space.access()).isEqualTo(new SpaceDocument.Access(List.of("ceo", "hr")));
    assertThat(space.llms()).containsExactly(NOMIC);
    assertThat(space.dataSources())
        .containsExactly(new DataSource("acme_hr", DB, "hr-space-ds-acme-hr-a1b2c3"));
    AirlockDocument airlock = configuration.airlocks().get("hr-app");
    assertThat(airlock.spec().space()).isEqualTo("hr-space");
    assertThat(airlock.spec().access())
        .isEqualTo(
            new AirlockDocument.Access(
                List.of("employee"),
                List.of("acme-chat"),
                List.of("acme-batch"),
                List.of("hr-agent")));
    AirlockVersionDocument v1 = configuration.airlockVersions().get("hr-app-v1");
    assertThat(v1.spec().airlock()).isEqualTo("hr-app");
    assertThat(v1.spec().version()).isEqualTo("v1");
    assertThat(v1.spec().description()).isEqualTo("Version v1.");
    assertThat(v1.spec().llm()).isEqualTo("granite");
    assertThat(v1.spec().prompt()).isEqualTo("p");
    assertThat(v1.tools()).containsExactly("read_records");
    assertThat(v1.verifierHandlers()).containsExactly("SalaryVerifier");
    assertThat(v1.spec().jar())
        .isEqualTo(
            new AirlockVersionDocument.Jar(
                "sha256:ab", List.of("read_records", "aggregate_records"), null));
    // The airlock's granite replaces the global one; v2's qwen is its own, keyless
    assertThat(configuration.mainLlmOf("hr-app-v1").url()).isEqualTo("http://ollama-hr:11434");
    assertThat(configuration.llmsOf("hr-app-v1"))
        .extracting(Llm::id)
        .containsExactly("granite", "nomic");
    assertThat(configuration.mainLlmOf("hr-app-v2").id()).isEqualTo("qwen");
    assertThat(configuration.mainLlmOf("hr-app-v2").secretRef()).isNull();
    assertThat(configuration.airlockVersions().get("hr-app-v2").hasCode()).isFalse();
    assertThat(configuration.dataSourcesOf("hr-app-v1"))
        .containsExactly(
            new DataSource("acme_hr", DB, "hr-space-hr-app-ds-acme-hr-b2c3d4"),
            new DataSource("audit", DB, "aisolate-ds-audit-e5f6a7"),
            new DataSource("hr-documents", DB, "hr-space-hr-app-ds-hr-documents-d4e5f6"));
    AirlockDocument idleDocument = configuration.airlocks().get("hr-idle");
    assertThat(idleDocument.spec().access())
        .isEqualTo(new AirlockDocument.Access(List.of(), List.of("*")));
    assertThat(idleDocument.spec().llms()).isEmpty();
    assertThat(configuration.versionsOf("hr-idle")).isEmpty();
  }

  @Test
  void givenAnAirlockThatKeepsNone_whenRendered_thenTheDocumentHasNoConversations() {
    // Arrange: as every airlock stored before the setting reads
    Airlock stored = airlock(ConversationsFormDTO.OFF);

    // Act
    JsonNode spec = renderedSpec(stored);

    // Assert: an upgrade changes no stored airlock's document, so no pod restarts for it
    assertThat(spec.has("displayName")).isTrue();
    assertThat(spec.has("conversations")).isFalse();
  }

  @Test
  void givenKeepAndThirtyDays_whenRendered_thenSpecConversations() {
    // Arrange
    Airlock stored = airlock(new ConversationsFormDTO(true, 30));

    // Act
    JsonNode spec = renderedSpec(stored);

    // Assert
    assertThat(spec.path("conversations"))
        .isEqualTo(JSON.readTree("{\"keep\":true,\"retentionDays\":30}"));
  }

  @Test
  void givenDaysWithoutKeep_whenRendered_thenTheDocumentKeepsNone() {
    // Arrange: for how long is not whether
    Airlock stored = airlock(new ConversationsFormDTO(false, 30));

    // Act
    AirlockDocument document = Documents.toAirlock(stored);

    // Assert: the pods read of their airlock what the backend's row says, never more
    assertThat(document.keepsConversations()).isFalse();
    assertThat(document.spec().conversations())
        .isEqualTo(new AirlockDocument.Conversations(false, 30));
  }

  @Test
  void givenAnAirlockThatLends_whenItsDocumentIsMade_thenSpecLendingAsStored() {
    // Arrange: v2's two tools lent to workforce-cost, one of them to budget, in that order
    LendingFormDTO lending =
        new LendingFormDTO(
            "v2",
            List.of(
                new LendingFormDTO.Borrower(
                    "planning", "workforce-cost", List.of("read_payroll", "read_contract_terms")),
                new LendingFormDTO.Borrower("finance", "budget", List.of("read_payroll"))));
    Airlock stored = airlock(airlock(ConversationsFormDTO.OFF).form().withLending(lending), 1);

    // Act
    AirlockDocument document = Documents.toAirlock(stored);
    JsonNode spec = renderedSpec(stored);

    // Assert: the controller reads the block the backend stored, its order and its tools' order
    assertThat(document.spec().lending()).isEqualTo(lending.toDocument());
    assertThat(spec.path("lending"))
        .isEqualTo(
            JSON.readTree(
                """
                {"version":"v2","to":[
                  {"space":"planning","airlock":"workforce-cost",
                   "tools":["read_payroll","read_contract_terms"]},
                  {"space":"finance","airlock":"budget","tools":["read_payroll"]}]}
                """));
  }

  @Test
  void givenAnAirlockThatLendsNothing_whenItsDocumentIsMade_thenNoLendingKey() {
    // Arrange: as every airlock stored before the block reads
    Airlock stored = airlock(ConversationsFormDTO.OFF);

    // Act
    JsonNode spec = renderedSpec(stored);
    String revision = revisionWith(Documents.toAirlock(stored));

    // Assert: no key, so the document, and the revision its pods are served by, stay as they were
    // before the block: an upgrade restarts nothing for it
    assertThat(stored.form().lending()).isNull();
    assertThat(spec.has("displayName")).isTrue();
    assertThat(spec.has("lending")).isFalse();
    assertThat(revision)
        .isEqualTo(
            revisionWith(
                new AirlockDocument(
                    new Metadata("hr-contracts"),
                    new AirlockDocument.Spec(
                        "hr-space",
                        "HR contracts",
                        "",
                        new AirlockDocument.Access(List.of(), List.of("*")),
                        List.of(),
                        List.of()))));
  }

  @Test
  void givenNoToolServer_whenRendered_thenNoToolServersKey() {
    // Arrange: as every airlock stored before tool servers reads, and every one that defines none
    Airlock stored = airlock(ConversationsFormDTO.OFF);

    // Act
    AirlockDocument document = Documents.toAirlock(stored);
    JsonNode spec = renderedSpec(stored);

    // Assert: no key, not an empty list, so no stored airlock's document, nor the revision its
    // pods are served by, changes for them
    assertThat(stored.form().toolServers()).isEmpty();
    assertThat(document.spec().toolServers()).isNull();
    assertThat(spec.has("displayName")).isTrue();
    assertThat(spec.has("toolServers")).isFalse();
  }

  @Test
  void givenOne_whenRendered_thenTheEntryWithoutAClientIdWhenNone() {
    // Arrange: AIsolate's own client, so no client id; a secret typed in the same save
    ToolServerFormDTO archive =
        new ToolServerFormDTO(
            "archive",
            "https://archive.internal.example/mcp",
            "archive-api",
            "",
            "hr-space-hr-contracts-ts-archive-k3x9pa",
            "s3cret-Value-7");
    Airlock stored =
        airlock(airlock(ConversationsFormDTO.OFF).form().withToolServers(List.of(archive)), 1);

    // Act
    AirlockDocument document = Documents.toAirlock(stored);
    String yaml = ConfigurationLoader.toYaml(List.of(document));
    JsonNode spec = YAML.readTree(yaml).path("spec");

    // Assert: the document names the Secret and never holds the secret; the loader reads it back
    assertThat(document.spec().toolServers())
        .containsExactly(
            new AirlockDocument.ToolServer(
                "archive",
                "https://archive.internal.example/mcp",
                "archive-api",
                null,
                "hr-space-hr-contracts-ts-archive-k3x9pa"));
    assertThat(spec.path("toolServers"))
        .isEqualTo(
            JSON.readTree(
                """
                [{"id":"archive","url":"https://archive.internal.example/mcp",
                  "audience":"archive-api","secretRef":"hr-space-hr-contracts-ts-archive-k3x9pa"}]
                """));
    assertThat(yaml.contains("s3cret-Value-7")).as("the client secret in the document").isFalse();
    assertThat(yaml.contains("clientSecret")).as("clientSecret in the document").isFalse();
    assertThat(yaml.contains("clientId")).as("clientId in the document").isFalse();
    assertThat(
            ConfigurationLoader.parse(
                    Map.of(
                        "documents.yaml",
                        ConfigurationLoader.toYaml(
                            List.of(GLOBAL, Documents.toSpace(SPACE), document))))
                .airlocks()
                .get("hr-contracts")
                .toolServers())
        .isEqualTo(document.spec().toolServers());
  }

  /** The revision of the Global, the space and this airlock, as the loader hashes them. */
  private static String revisionWith(AirlockDocument airlock) {
    return ConfigurationLoader.parse(
            Map.of(
                "served.yaml",
                ConfigurationLoader.toYaml(List.of(GLOBAL, Documents.toSpace(SPACE), airlock))))
        .revision();
  }

  @Test
  void givenAGateway_whenToDocuments_thenItsDocumentHoldsItsBlockAndNothingOfAChatVersion() {
    // Arrange: models of hr-models offers AIsolate's granite and the space's nomic, and lets
    // reporting name the person it asks for; a gateway's form holds blanks where a chat version's
    // has its fields
    String definition =
        """
        {"llm":"","prompt":"","tools":[],"context_preparators":[],"memory_handlers":[],
         "verifiers":[],"llms":[],
         "gateway":{"models":["granite","nomic"],"on_behalf_of":["reporting"]}}
        """;
    AirlockFormDTO form =
        new AirlockFormDTO(
            "hr-models",
            "HR models",
            "",
            List.of(),
            List.of("*"),
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    AirlockVersionRepository.Row row =
        new AirlockVersionRepository.Row(
            "hr-models",
            "hr-space",
            "models",
            "The models our systems call.",
            1,
            "jasmine",
            null,
            null,
            null,
            JSON.readTree(definition),
            null,
            false,
            null);

    // Act
    List<Object> documents = new ArrayList<>();
    documents.add(GLOBAL);
    documents.addAll(Documents.toDocuments(SPACE, List.of(airlock(form, 1)), List.of(row)));
    Configuration configuration =
        ConfigurationLoader.parse(Map.of("documents.yaml", ConfigurationLoader.toYaml(documents)));
    JsonNode spec =
        YAML.readTree(ConfigurationLoader.toYaml(List.of(documents.getLast()))).path("spec");

    // Assert: the loader takes it as a gateway; no llm, prompt, handler or tool beside the block
    assertThat(spec.has("llm") || spec.has("prompt") || spec.has("preLLM") || spec.has("postLLM"))
        .isFalse();
    AirlockVersionDocument models = configuration.airlockVersions().get("hr-models-models");
    assertThat(models.isGateway()).isTrue();
    assertThat(models.spec().gateway())
        .isEqualTo(
            new AirlockVersionDocument.Gateway(List.of("granite", "nomic"), List.of("reporting")));
    assertThat(models.spec().llm()).isNull();
    assertThat(models.spec().prompt()).isNull();
    assertThat(models.spec().preLLM()).isNull();
    assertThat(models.spec().postLLM()).isNull();
    assertThat(models.tools()).isEmpty();
    assertThat(models.spec().jar()).isNull();
    assertThat(models.spec().draft()).isNull();
  }

  /** hr-archive of hr-space: the tool server archive, its Secret named as AIsolate names one. */
  private static Airlock archiveAirlock() {
    return airlock(
        airlock(ConversationsFormDTO.OFF)
            .form()
            .withId("hr-archive")
            .withToolServers(
                List.of(
                    new ToolServerFormDTO(
                        "archive",
                        "https://archive.internal.example/mcp",
                        "archive-api",
                        null,
                        "hr-space-hr-archive-ts-archive-k3x9pa",
                        null))),
        1);
  }

  @Test
  void givenAConnector_whenRendered_thenTheBlockAndTheToolsAlone() {
    // Arrange: v1 of hr-archive offers two of archive's tools; its form holds blanks where a chat
    // version has its fields, as every version the backend saves
    String definition =
        """
        {"llm":"","prompt":"","tools":["search_minutes","read_minute"],"context_preparators":[],
         "memory_handlers":[],"verifiers":[],"llms":[],"connector":{"tool_server":"archive"}}
        """;
    AirlockVersionRepository.Row row =
        new AirlockVersionRepository.Row(
            "hr-archive",
            "hr-space",
            "v1",
            "The council's minutes.",
            1,
            "jasmine",
            null,
            null,
            null,
            JSON.readTree(definition),
            null,
            false,
            null);

    // Act
    List<Object> documents = new ArrayList<>();
    documents.add(GLOBAL);
    documents.addAll(Documents.toDocuments(SPACE, List.of(archiveAirlock()), List.of(row)));
    Configuration configuration =
        ConfigurationLoader.parse(Map.of("documents.yaml", ConfigurationLoader.toYaml(documents)));
    JsonNode spec =
        YAML.readTree(ConfigurationLoader.toYaml(List.of(documents.getLast()))).path("spec");

    // Assert: the loader takes it as a connector; no stage, model, prompt, code, draft or gateway
    assertThat(spec.path("connector")).isEqualTo(JSON.readTree("{\"toolServer\":\"archive\"}"));
    assertThat(spec.has("llm") || spec.has("prompt") || spec.has("preLLM") || spec.has("postLLM"))
        .isFalse();
    assertThat(spec.has("jar") || spec.has("draft") || spec.has("gateway")).isFalse();
    AirlockVersionDocument v1 = configuration.airlockVersions().get("hr-archive-v1");
    assertThat(v1.isConnector()).isTrue();
    assertThat(v1.spec().connector()).isEqualTo(new AirlockVersionDocument.Connector("archive"));
    assertThat(v1.tools()).containsExactly("search_minutes", "read_minute");
    assertThat(v1.spec().llms()).isEmpty();
    assertThat(v1.spec())
        .isEqualTo(
            new AirlockVersionDocument.Spec(
                "hr-archive",
                "v1",
                "The council's minutes.",
                null,
                null,
                null,
                List.of("search_minutes", "read_minute"),
                null,
                List.of(),
                null,
                null,
                null,
                new AirlockVersionDocument.Connector("archive")));
  }

  @Test
  void givenAFormHoldingEveryField_whenAsWritten_thenTheDocumentHoldsEachAsTheFormHasIt() {
    // Arrange: a chat version's fields, a gateway's block and a connector's together, which no
    // save keeps; and code
    VersionFormDTO form =
        JSON.readValue(
            """
            {"version":"v1","description":"Every field.","context_preparators":["Prep"],
             "memory_handlers":["Memory"],"llm":"granite","prompt":"Answer.",
             "tools":["read_records","hr/read_headcount"],"verifiers":["Check"],
             "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"qwen3"}],
             "gateway":{"models":["granite"],"on_behalf_of":["reporting"]},
             "connector":{"tool_server":"archive"}}
            """,
            VersionFormDTO.class);
    JarInspector.Contents code =
        new JarInspector.Contents(
            "sha256:ab",
            10,
            List.of(new JarInspector.Tool("read_records", "", "hr-tools", null, null)),
            List.of(),
            List.of(),
            "python");

    // Act
    AirlockVersionDocument document = Documents.asWritten("hr-assistant", form, code);

    // Assert: as ConnectorRules reads a document, each field there; never a draft
    assertThat(document.name()).isEqualTo("hr-assistant-v1");
    assertThat(document.spec())
        .isEqualTo(
            new AirlockVersionDocument.Spec(
                "hr-assistant",
                "v1",
                "Every field.",
                new AirlockVersionDocument.PreLlm(
                    new AirlockVersionDocument.ContextPreparator(List.of("Prep")),
                    new AirlockVersionDocument.ConversationMemory(List.of("Memory"))),
                "granite",
                "Answer.",
                List.of("read_records", "hr/read_headcount"),
                new AirlockVersionDocument.PostLlm(
                    new AirlockVersionDocument.AnswerVerifier(List.of("Check"))),
                List.of(new Llm("qwen", "ollama", "http://ollama:11434", "qwen3")),
                new AirlockVersionDocument.Jar("sha256:ab", List.of("read_records"), "python"),
                null,
                new AirlockVersionDocument.Gateway(List.of("granite"), List.of("reporting")),
                new AirlockVersionDocument.Connector("archive")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " "})
  void givenABlankModelAndPrompt_whenAsWritten_thenNeither(String blank) {
    // Arrange: a form cannot tell a prompt written blank from none
    VersionFormDTO form =
        JSON.readValue(
            "{\"version\":\"v1\",\"llm\":\"" + blank + "\",\"prompt\":\"" + blank + "\"}",
            VersionFormDTO.class);

    // Act
    AirlockVersionDocument document = Documents.asWritten("hr-assistant", form, null);

    // Assert: and no code, no gateway, no connector
    assertThat(document.spec().llm()).isNull();
    assertThat(document.spec().prompt()).isNull();
    assertThat(document.spec().jar()).isNull();
    assertThat(document.spec().gateway()).isNull();
    assertThat(document.spec().connector()).isNull();
    assertThat(document.isChat()).isTrue();
  }

  /** hr-contracts of hr-space: where the versions built in the AIsolate UI stand below. */
  private static final Airlock CONTRACTS =
      airlock(
          new AirlockFormDTO(
              "hr-contracts",
              "HR contracts",
              "",
              List.of(),
              List.of("*"),
              null,
              null,
              null,
              null,
              null,
              null,
              null),
          2);

  private static final List<String> TESTERS = List.of("guest@example.com", "eric@example.com");

  /**
   * v1 of hr-contracts as a developer deployed it and opened it for building: its handlers, the two
   * tools it lists, a model of its own that answers, and its code under the digest given.
   */
  private static AirlockVersionRepository.Row opened(String digest) {
    return opened(digest, "qwen");
  }

  /**
   * @param itsOwn the id of the model v1 defines for itself, and answers with
   */
  private static AirlockVersionRepository.Row opened(String digest, String itsOwn) {
    String definition =
        """
        {"llm":"%1$s","prompt":"You answer about contracts.",
         "tools":["read_records","aggregate_records"],
         "context_preparators":["HandbookPreparator"],"memory_handlers":["WindowMemory"],
         "verifiers":["SalaryVerifier"],
         "llms":[{"id":"%1$s","provider":"ollama","url":"http://ollama:11434","model":"qwen3"}]}
        """
            .formatted(itsOwn);
    JarInspector.Contents code =
        new JarInspector.Contents(
            digest,
            10,
            List.of(
                new JarInspector.Tool("read_records", "", "hr-tools", "acme_hr", null),
                new JarInspector.Tool("aggregate_records", "", "hr-tools", "acme_hr", null)),
            List.of(
                new JarInspector.Handler("HandbookPreparator", "context_prep", 1, null, List.of()),
                new JarInspector.Handler("WindowMemory", "memory", 1, null, List.of()),
                new JarInspector.Handler("SalaryVerifier", "verifier", 1, null, List.of())),
            List.of(),
            "python");
    return new AirlockVersionRepository.Row(
        "hr-contracts",
        "hr-space",
        "v1",
        "Version v1.",
        4,
        "jasmine",
        null,
        null,
        null,
        JSON.readTree(definition),
        code,
        true,
        null);
  }

  /**
   * The version summer that guest built from v1 of hr-contracts: a prompt of its own, a model its
   * space sees, one of v1's two tools; no handler and no code in its row.
   *
   * @param testers as the row holds them: null once published
   * @param invalidReason null while it fits v1
   */
  private static AirlockVersionRepository.Row built(
      AirlockVersionRepository.Built.State state, List<String> testers, String invalidReason) {
    String definition =
        """
        {"llm":"granite","prompt":"You answer about summer contracts.","tools":["read_records"],
         "context_preparators":[],"memory_handlers":[],"verifiers":[],"llms":[]}
        """;
    return new AirlockVersionRepository.Row(
        "hr-contracts",
        "hr-space",
        "summer",
        "Summer contracts.",
        1,
        "guest",
        null,
        null,
        null,
        JSON.readTree(definition),
        null,
        false,
        new AirlockVersionRepository.Built(
            "v1", "guest@example.com", state, testers, invalidReason, null, null, null));
  }

  /** The documents of hr-space with v1 of hr-contracts and what was built from it, by name. */
  private static Map<String, AirlockVersionDocument> rendered(
      AirlockVersionRepository.Row opened, AirlockVersionRepository.Row built) {
    Map<String, AirlockVersionDocument> byName = new LinkedHashMap<>();
    Documents.toDocuments(SPACE, List.of(CONTRACTS), List.of(built, opened)).stream()
        .filter(AirlockVersionDocument.class::isInstance)
        .map(AirlockVersionDocument.class::cast)
        .forEach(document -> byName.put(document.name(), document));
    return byName;
  }

  /**
   * The revision of what the pods of one version are served: the Global, its space, its airlock and
   * its own document. They restart when it changes.
   */
  private static String servedRevision(AirlockVersionDocument version) {
    return ConfigurationLoader.parse(
            Map.of(
                "served.yaml",
                ConfigurationLoader.toYaml(
                    List.of(
                        GLOBAL,
                        Documents.toSpace(SPACE),
                        Documents.toAirlock(CONTRACTS),
                        version))))
        .revision();
  }

  @Test
  void givenADraft_whenRendered_thenItsOwnPromptModelToolsAndTheOpenedVersionsHandlersAndCode() {
    // Arrange
    AirlockVersionRepository.Row opened = opened("sha256:ab");
    AirlockVersionRepository.Row draft =
        built(AirlockVersionRepository.Built.State.DRAFT, TESTERS, null);

    // Act
    Map<String, AirlockVersionDocument> documents = rendered(opened, draft);

    // Assert: what its builder decides is its own
    AirlockVersionDocument followed = documents.get("hr-contracts-v1");
    AirlockVersionDocument.Spec spec = documents.get("hr-contracts-summer").spec();
    assertThat(spec.airlock()).isEqualTo("hr-contracts");
    assertThat(spec.version()).isEqualTo("summer");
    assertThat(spec.description()).isEqualTo("Summer contracts.");
    assertThat(spec.llm()).isEqualTo("granite");
    assertThat(spec.prompt()).isEqualTo("You answer about summer contracts.");
    assertThat(spec.tools()).containsExactly("read_records");
    // What runs around the model is the opened version's, read from it and copied nowhere, with
    // the models v1 defines for itself: its handlers may ask for them
    assertThat(spec.preLLM()).isEqualTo(followed.spec().preLLM());
    assertThat(spec.postLLM()).isEqualTo(followed.spec().postLLM());
    assertThat(documents.get("hr-contracts-summer").verifierHandlers())
        .containsExactly("SalaryVerifier");
    assertThat(spec.jar())
        .isEqualTo(followed.spec().jar())
        .isEqualTo(
            new AirlockVersionDocument.Jar(
                "sha256:ab", List.of("read_records", "aggregate_records"), "python"));
    assertThat(spec.llms())
        .isEqualTo(followed.spec().llms())
        .extracting(Llm::id)
        .containsExactly("qwen");
    // Only its testers may ask it
    assertThat(spec.draft()).isEqualTo(new AirlockVersionDocument.Draft(TESTERS));
    // And the loader a pod reads its documents with takes it, as a draft
    List<Object> all = new ArrayList<>();
    all.add(GLOBAL);
    all.addAll(Documents.toDocuments(SPACE, List.of(CONTRACTS), List.of(draft, opened)));
    Configuration loaded =
        ConfigurationLoader.parse(Map.of("documents.yaml", ConfigurationLoader.toYaml(all)));
    assertThat(loaded.airlockVersions().get("hr-contracts-summer").spec().draftTesters())
        .isEqualTo(TESTERS);
    assertThat(loaded.mainLlmOf("hr-contracts-summer").id()).isEqualTo("granite");
  }

  @Test
  void givenAVersionAwaitingApproval_whenRendered_thenStillWithItsTesters() {
    // Arrange
    AirlockVersionRepository.Row awaiting =
        built(AirlockVersionRepository.Built.State.AWAITING_APPROVAL, TESTERS, null);

    // Act
    Map<String, AirlockVersionDocument> documents = rendered(opened("sha256:ab"), awaiting);

    // Assert: until a reviewer approves it, it answers its testers alone
    AirlockVersionDocument.Spec spec = documents.get("hr-contracts-summer").spec();
    assertThat(spec.draft()).isEqualTo(new AirlockVersionDocument.Draft(TESTERS));
    assertThat(spec.jar().digest()).isEqualTo("sha256:ab");
  }

  @Test
  void givenAPublishedVersion_whenRendered_thenNoDraftBlock() {
    // Arrange: approved, so its row names no testers any more
    AirlockVersionRepository.Row published =
        built(AirlockVersionRepository.Built.State.PUBLISHED, null, null);

    // Act
    AirlockVersionDocument document =
        rendered(opened("sha256:ab"), published).get("hr-contracts-summer");

    // Assert: everyone its airlock admits may ask it, and it still runs v1's handlers and code
    assertThat(document.spec().draft()).isNull();
    assertThat(ConfigurationLoader.canonical(document)).doesNotContain("draft", "testers");
    assertThat(document.verifierHandlers()).containsExactly("SalaryVerifier");
    assertThat(document.spec().jar().digest()).isEqualTo("sha256:ab");
    assertThat(document.spec().prompt()).isEqualTo("You answer about summer contracts.");
  }

  // A draft whose row names no testers is a draft nobody can ask: rendered without the block it
  // would answer everyone its airlock admits.
  @Test
  void givenADraftWhoseRowNamesNoTesters_whenRendered_thenADraftNobodyCanAsk() {
    // Arrange: no step stores such a row; the table allows it
    AirlockVersionRepository.Row draft =
        built(AirlockVersionRepository.Built.State.DRAFT, null, null);

    // Act
    AirlockVersionDocument document =
        rendered(opened("sha256:ab"), draft).get("hr-contracts-summer");

    // Assert
    assertThat(document.spec().draft()).isEqualTo(new AirlockVersionDocument.Draft(List.of()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"stopped", "withdrawn"})
  void givenAVersionThatRunsNothing_whenRendered_thenNoDocument(String state) {
    // Arrange
    AirlockVersionRepository.Row built =
        built(AirlockVersionRepository.Built.State.of(state).orElseThrow(), TESTERS, null);

    // Act
    List<Object> documents =
        Documents.toDocuments(SPACE, List.of(CONTRACTS), List.of(built, opened("sha256:ab")));

    // Assert: the space, the airlock and the version it follows alone
    assertThat(documents).hasSize(3);
    assertThat(documents)
        .filteredOn(AirlockVersionDocument.class::isInstance)
        .extracting(document -> ((AirlockVersionDocument) document).name())
        .containsExactly("hr-contracts-v1");
  }

  @ParameterizedTest
  @ValueSource(strings = {"draft", "awaiting_approval", "published"})
  void givenAnInvalidVersion_whenRendered_thenNoDocument(String state) {
    // Arrange: a version that no longer fits v1, in a state that would otherwise run
    AirlockVersionRepository.Row invalid =
        built(
            AirlockVersionRepository.Built.State.of(state).orElseThrow(),
            TESTERS,
            "tools: export_payslips is not a tool v1 offers");

    // Act
    Map<String, AirlockVersionDocument> documents = rendered(opened("sha256:ab"), invalid);

    // Assert: it runs nothing until its builder repairs it
    assertThat(documents).containsOnlyKeys("hr-contracts-v1");
  }

  // The rules ship in the code: what was built must run the code its developer deployed last, and
  // its pods restart for it, which they do when the revision of what they are served changes.
  @Test
  void
      givenTheOpenedVersionRedeployed_whenRendered_thenTheBuiltDocumentHasTheNewDigestAndAnotherRevision() {
    // Arrange: the built version's row is the same before and after the deploy
    AirlockVersionRepository.Row published =
        built(AirlockVersionRepository.Built.State.PUBLISHED, null, null);
    AirlockVersionDocument before =
        rendered(opened("sha256:ab"), published).get("hr-contracts-summer");

    // Act
    AirlockVersionDocument after =
        rendered(opened("sha256:cd"), published).get("hr-contracts-summer");

    // Assert
    assertThat(before.spec().jar().digest()).isEqualTo("sha256:ab");
    assertThat(after.spec().jar().digest()).isEqualTo("sha256:cd");
    assertThat(servedRevision(after)).isNotEqualTo(servedRevision(before));
  }

  // A built version's handlers are the opened version's, and a handler may ask at run time for a
  // model its version defines for itself. Those models come with the handlers: read from the
  // version it follows at every render, so they change when its developer deploys other ones.
  @Test
  void
      givenTheOpenedVersionRedeployedWithAnotherModelOfItsOwn_whenRendered_thenTheBuiltDocumentCarriesIt() {
    // Arrange: the built version's row is the same before and after the deploy
    AirlockVersionRepository.Row published =
        built(AirlockVersionRepository.Built.State.PUBLISHED, null, null);
    AirlockVersionDocument before =
        rendered(opened("sha256:ab", "qwen"), published).get("hr-contracts-summer");

    // Act
    AirlockVersionDocument after =
        rendered(opened("sha256:ab", "nomic"), published).get("hr-contracts-summer");

    // Assert: v1's own models, while it still answers with the model its builder chose
    assertThat(before.spec().llms()).extracting(Llm::id).containsExactly("qwen");
    assertThat(after.spec().llms()).extracting(Llm::id).containsExactly("nomic");
    assertThat(after.spec().llm()).isEqualTo("granite");
    assertThat(servedRevision(after)).isNotEqualTo(servedRevision(before));
  }

  // Who develops a space and who builds in it is the backend's to know: the cluster is told the
  // roles that may ask, never a person.
  @Test
  void givenASpaceWithBuilders_whenItsDocumentIsRendered_thenItNamesNoPerson() {
    // Arrange: hr-space lists a developer and a builder, each by e-mail

    // Act
    String rendered = ConfigurationLoader.toYaml(List.of(Documents.toSpace(SPACE)));

    // Assert: the space and its roles are there, so the check below reads a whole document
    assertThat(rendered).contains("hr-space", "ceo");
    assertThat(rendered)
        .doesNotContain("nora@example.com", "guest@example.com", "@", "developers", "builders");
  }
}
