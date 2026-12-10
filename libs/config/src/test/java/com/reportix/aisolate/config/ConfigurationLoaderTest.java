package com.reportix.aisolate.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ConfigurationLoaderTest {

  private static final Path FIXTURES = Path.of("src/test/resources/documents");
  private static final String DB_URL = "jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr";
  private static final String LLM_URL = "http://ollama.aisolate.svc:11434";
  private static final String FOUNDERS_LLM_URL = "http://ollama-founders.aisolate.svc:11434";
  private static final Llm GRANITE = new Llm("granite", "ollama", LLM_URL, "granite4.1:8b");
  private static final Llm NOMIC = new Llm("nomic", "ollama", LLM_URL, "nomic-embed-text:v1.5");

  @Test
  void givenFixtureDirectory_whenLoad_thenFourKindsResolved() {
    // Arrange / Act
    Configuration configuration = ConfigurationLoader.load(FIXTURES);

    // Assert
    assertThat(configuration.global().name()).isEqualTo("aisolate");
    assertThat(configuration.global().spec().llms())
        .containsExactly(GRANITE, new Llm("nomic", "ollama", LLM_URL, "nomic-embed-text"));
    assertThat(configuration.spaces()).containsOnlyKeys("hr-acme");
    assertThat(configuration.airlocks()).containsOnlyKeys("hr-assistant", "founders-finance");
    assertThat(configuration.airlockVersions())
        .containsOnlyKeys("hr-assistant-v1", "founders-finance-v1");
    SpaceDocument space = configuration.spaces().get("hr-acme");
    assertThat(space.spec().description())
        .isEqualTo("Acme people and compensation data for the HR assistant.");
    assertThat(space.spec().access()).isEqualTo(new SpaceDocument.Access(List.of("ceo", "hr")));
    assertThat(space.spec().llms()).containsExactly(NOMIC);
    assertThat(space.spec().dataSources())
        .containsExactly(new DataSource("acme_hr", DB_URL, "hr-acme-ds-acme-hr-a1b2c3"));
    AirlockDocument airlock = configuration.airlocks().get("hr-assistant");
    assertThat(airlock.displayName()).isEqualTo("Acme HR assistant");
    assertThat(airlock.spec().space()).isEqualTo("hr-acme");
    assertThat(airlock.spec().description())
        .isEqualTo("Answers people, pay and HR document questions.");
    assertThat(airlock.spec().access())
        .isEqualTo(new AirlockDocument.Access(List.of("employee", "hr"), List.of("*")));
    assertThat(airlock.spec().llms()).isEmpty();
    assertThat(airlock.spec().dataSources())
        .containsExactly(
            new DataSource("hr-documents", DB_URL, "hr-acme-hr-assistant-ds-hr-documents-d4e5f6"));
    assertThat(configuration.airlocks().get("founders-finance").spec().llms())
        .containsExactly(new Llm("granite", "ollama", FOUNDERS_LLM_URL, "granite4.1:8b"));
    assertThat(configuration.spaceOf("hr-assistant").name()).isEqualTo("hr-acme");
    assertThat(configuration.versionsOf("hr-assistant"))
        .extracting(AirlockVersionDocument::name)
        .containsExactly("hr-assistant-v1");
    AirlockVersionDocument version = configuration.airlockVersions().get("hr-assistant-v1");
    assertThat(configuration.airlockOf(version.name()).name()).isEqualTo("hr-assistant");
    assertThat(version.spec().airlock()).isEqualTo("hr-assistant");
    assertThat(version.spec().version()).isEqualTo("v1");
    assertThat(version.spec().description())
        .isEqualTo("Pay from the tools, policies from the HR documents.");
    assertThat(version.contextPreparatorHandlers()).containsExactly("HrDocumentsContextPreparator");
    assertThat(version.memoryHandlers()).containsExactly("SessionMemory");
    assertThat(version.spec().llm()).isEqualTo("granite");
    assertThat(version.spec().prompt())
        .isEqualTo("You are the Acme HR assistant. All amounts are in EUR.\n");
    assertThat(version.tools()).containsExactly("read_records", "aggregate_records");
    assertThat(version.verifierHandlers()).containsExactly("SalaryVerifier");
    assertThat(version.spec().llms()).isEmpty();
    assertThat(version.spec().jar())
        .isEqualTo(
            new AirlockVersionDocument.Jar(
                "sha256:9f2c", List.of("read_records", "aggregate_records"), null));
    assertThat(version.hasCode()).isTrue();
    assertThat(configuration.llmsOf("hr-assistant-v1")).containsExactly(GRANITE, NOMIC);
    assertThat(configuration.mainLlmOf("hr-assistant-v1")).isEqualTo(GRANITE);
    assertThat(configuration.dataSourcesOf("hr-assistant-v1"))
        .extracting(DataSource::id)
        .containsExactly("acme_hr", "audit", "hr-documents");
    AirlockVersionDocument founders = configuration.airlockVersions().get("founders-finance-v1");
    assertThat(founders.hasCode()).isFalse();
    assertThat(founders.tools()).isEmpty();
    assertThat(configuration.llmsOf("founders-finance-v1"))
        .containsExactly(
            new Llm("granite", "ollama", FOUNDERS_LLM_URL, "granite4.1:8b"),
            NOMIC,
            new Llm("qwen", "ollama", FOUNDERS_LLM_URL, "qwen3.6:27b-q4_K_M"));
    assertThat(configuration.mainLlmOf("founders-finance-v1").id()).isEqualTo("qwen");
  }

  @ParameterizedTest
  @CsvSource({"'',false", "', language: java',false", "', language: python',true"})
  void givenAJarLanguage_whenParsed_thenPythonOnlyForPython(String language, boolean python)
      throws IOException {
    // Arrange
    Map<String, String> files = read(FIXTURES);
    files.computeIfPresent(
        "airlock-versions.yaml",
        (file, text) -> text.replace("aggregate_records]}", "aggregate_records]" + language + "}"));

    // Act
    Configuration loaded = ConfigurationLoader.parse(files);

    // Assert
    assertThat(loaded.airlockVersions().get("hr-assistant-v1").spec().jar().python())
        .isEqualTo(python);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "global.yaml|nomic-embed-text}|nomic-embed-text:v2}",
        "space.yaml|HR Acme|HR Acme!",
        "airlocks.yaml|Founders finance|Founders' finance",
        "airlock-versions.yaml|You answer the founders only.|You answer the founders.",
        "airlock-versions.yaml|aggregate_records]}|aggregate_records], language: python}",
        "airlock-versions.yaml|tools: []|'tools: []\n  draft: {testers: [eric@example.com]}'"
      })
  void givenAChangedValueInAnyKind_whenParsed_thenAnotherRevision(
      String file, String from, String to) throws IOException {
    // Arrange
    Configuration original = ConfigurationLoader.load(FIXTURES);
    Map<String, String> files = read(FIXTURES);
    files.put(file, files.get(file).replace(from, to));

    // Act
    Configuration changed = ConfigurationLoader.parse(files);

    // Assert
    assertThat(changed.revision()).isNotEqualTo(original.revision());
  }

  @Test
  void givenSameDocumentsDifferentFormatting_whenParsed_thenSameRevision() throws IOException {
    // Arrange: the same documents, other file names, quotes, comments and blank lines; a release
    // rendered by the controller and one validated in CI must agree on the revision by name
    Configuration original = ConfigurationLoader.load(FIXTURES);
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "zz-space.yaml",
        "# reformatted\n\n"
            + read(FIXTURES)
                .get("space.yaml")
                .replace("displayName: HR Acme", "displayName: \"HR Acme\""));
    files.put("a-airlocks.yaml", read(FIXTURES).get("airlocks.yaml"));
    files.put("b-global.yaml", read(FIXTURES).get("global.yaml"));
    files.put("m-versions.yaml", read(FIXTURES).get("airlock-versions.yaml"));

    // Act
    Configuration reformatted = ConfigurationLoader.parse(files);

    // Assert
    assertThat(reformatted.revision()).isEqualTo(original.revision()).matches("[0-9a-f]{12}");
  }

  @Test
  void givenDuplicateAirlockName_whenLoad_thenRejectedNamingBothFiles() throws IOException {
    // Arrange
    Map<String, String> files = read(FIXTURES);
    files.put("again.yaml", files.get("airlocks.yaml"));

    // Act / Assert
    assertThatThrownBy(() -> ConfigurationLoader.parse(files))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("hr-assistant")
        .hasMessageContaining("airlocks.yaml")
        .hasMessageContaining("again.yaml");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "kind: AirlockVersion|kind: Pipeline|unknown kind Pipeline",
        "apiVersion: aisolate.dev/v1|apiVersion: ''|apiVersion  is not aisolate.dev/v1",
        "apiVersion: aisolate.dev/v1|apiVersion: aisolate.dev/v1alpha1|apiVersion"
            + " aisolate.dev/v1alpha1 is not aisolate.dev/v1",
        "displayName: Founders finance|displayNam: Founders finance|displayNam",
        "name: hr-assistant}|name: Hr-Assistant}|metadata.name 'Hr-Assistant': use 2 to 41",
        // Kubernetes refuses the name, so every sync of its space would fail.
        "name: hr-assistant}|name: hr-assistant-}|metadata.name 'hr-assistant-': use 2 to 41",
        "space: hr-acme|space: \" \"|hr-assistant: spec.space is required",
        "airlock: hr-assistant|airlock: \" \"|hr-assistant-v1: spec.airlock is required",
        "airlock: hr-assistant|airlock: nowhere|hr-assistant-v1: spec.airlock nowhere is no"
            + " Airlock",
        "version: v1|version: \" \"|hr-assistant-v1: spec.version is required",
        "version: v1|version: V1|hr-assistant-v1: spec.version V1: 1 to 31 lowercase letters,"
            + " digits or dashes, not starting or ending with a dash",
        // metadata.name follows the label, so the trailing dash is the document's only problem
        "'name: hr-assistant-v1}\nspec:\n  airlock: hr-assistant\n  version: v1'"
            + "|'name: hr-assistant-v1-}\nspec:\n  airlock: hr-assistant\n  version: v1-'"
            + "|hr-assistant-v1-: spec.version v1-: 1 to 31 lowercase letters, digits or dashes,"
            + " not starting or ending with a dash",
        "name: hr-assistant-v1}|name: hr-assistant-v2}|hr-assistant-v2: metadata.name must be"
            + " hr-assistant-v1",
        // Who may ask is the airlock's: a version carrying it is refused
        "version: v1|'version: v1\n  access: {roles: [ceo]}'"
            + "|hr-assistant-v1: Unrecognized property \"access\"",
        // What runs is the version's: an airlock carrying it is refused
        "access: {roles: [founder], callers: [\"*\"]}|'access: {roles: [founder], callers:"
            + " [\"*\"]}\n  llm: granite'|founders-finance: Unrecognized property \"llm\"",
        // The space's roles sit in a block, the airlocks' in a flow: the block is the space's
        // alone.
        "'access:\n    roles: [ceo, hr]'|'access:\n    roles: [ceo, ceo]'"
            + "|hr-acme: spec.access.roles lists ceo twice",
        "roles: [employee, hr]|roles: [employee, employee]|hr-assistant: spec.access.roles lists"
            + " employee twice",
        "roles: [employee, hr]|roles: [employee, \" \"]|hr-assistant: spec.access.roles must not"
            + " contain a blank role",
        "callers: [\"*\"]|callers: []|hr-assistant: spec.access.callers must name at least one"
            + " calling client",
        "callers: [\"*\"]|callers: [\"*\", \" \"]|hr-assistant: spec.access.callers must not"
            + " contain a blank client",
        // Machine clients match exactly: a * would read as any client
        "callers: [\"*\"]}|callers: [\"*\"], clients: [\"*\"]}|hr-assistant:"
            + " spec.access.clients * is no wildcard: list each client id",
        "callers: [\"*\"]}|callers: [\"*\"], clients: [\" \"]}|hr-assistant:"
            + " spec.access.clients must not contain a blank client id",
        "callers: [\"*\"]}|callers: [\"*\"], clients: [\"kn ime\"]}|hr-assistant:"
            + " spec.access.clients \"kn ime\" has a space in it",
        // The versions file comes first in name order: the first provider is founders-finance-v1's
        "provider: ollama|provider: gpt|founders-finance-v1: spec.llms[0].provider gpt is not"
            + " one of [ollama, openai, bedrock]",
        "provider: ollama|provider: \" \"|founders-finance-v1: spec.llms[0].provider is required",
        "url: http://ollama.aisolate.svc:11434|url: http://ollama.aisolate.svc:11434/?apiKey=x"
            + "|Global aisolate: spec.llms[0].url carries the parameter apiKey",
        "url: http://ollama.aisolate.svc:11434|url: ollama|Global aisolate: spec.llms[0].url has"
            + " no host",
        "url: http://ollama.aisolate.svc:11434|url: \" \"|Global aisolate: spec.llms[0].url is"
            + " required",
        "- {id: nomic, provider|- {id: granite, provider|Global aisolate: spec.llms[1].id"
            + " granite is listed twice",
        "{id: qwen,|{id: Qwen,|founders-finance-v1: spec.llms[0].id Qwen: 1 to 41 lowercase"
            + " letters, digits, _ or -, starting with a letter or digit",
        "{id: qwen, |{|founders-finance-v1: spec.llms[0].id is required",
        // A document names the Secret of a key, never the key
        "model: nomic-embed-text}|model: nomic-embed-text, apiKey: x}|Unrecognized property"
            + " \"apiKey\"",
        "id: acme_hr|id: \" \"|hr-acme: spec.dataSources[0].id is required",
        "id: acme_hr|id: Acme_HR|hr-acme: spec.dataSources[0].id Acme_HR: 1 to 41"
            + " lowercase letters, digits, _ or -, starting with a letter or digit",
        "url: http://ollama-founders.aisolate.svc:11434, model: \"granite4.1:8b\"}|url:"
            + " http://ollama-founders.aisolate.svc:11434, model: \" \"}|founders-finance:"
            + " spec.llms[0].model is required",
        "handlers: [HrDocumentsContextPreparator]|handlers: [\" \"]|hr-assistant-v1:"
            + " spec.preLLM.contextPreparator.handlers must not contain a blank name",
        "handlers: [SessionMemory]|handlers: [SessionMemory, SessionMemory]|hr-assistant-v1:"
            + " spec.preLLM.conversationMemory.handlers lists SessionMemory twice",
        "handlers: [SalaryVerifier]|handlers: [\" \"]|hr-assistant-v1:"
            + " spec.postLLM.answerVerifier.handlers must not contain a blank name",
        "prompt: You answer the founders only.|prompt: \" \"|founders-finance-v1: spec.prompt"
            + " is required",
        "llm: qwen|llm: \" \"|founders-finance-v1: spec.llm is required",
        "url: http://ollama-founders.aisolate.svc:11434, model: \"qwen|url:"
            + " http://localhost:11434/?apiKey=x, model: \"qwen|founders-finance-v1:"
            + " spec.llms[0].url carries the parameter apiKey",
        "tools: [read_records, aggregate_records]|tools: [read_records, \" \"]|hr-assistant-v1:"
            + " spec.tools must not contain a blank name",
        "id: hr-documents|id: _hr-documents|hr-assistant: spec.dataSources[0].id _hr-documents:"
            + " 1 to 41 lowercase letters, digits, _ or -, starting with a letter or digit",
        "url: jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr|url: acme-db"
            + "|hr-assistant: spec.dataSources[0].url has no host",
        // A data source needs a login: a version holds none
        "tools: []|'tools: []\n"
            + "  dataSources: [{id: hr-documents, url:"
            + " \"jdbc:postgresql://db:5432/a\"}]'|founders-finance-v1: Unrecognized property"
            + " \"dataSources\"",
        "digest: \"sha256:9f2c\"|digest: \" \"|hr-assistant-v1: spec.jar.digest is required",
        "digest: \"sha256:9f2c\"|digest: \"sha256:9f2c\", language: ruby|hr-assistant-v1:"
            + " spec.jar.language ruby is not java or python",
        "tools: [read_records, aggregate_records]|tools: [read_records, export_payslips]"
            + "|hr-assistant-v1: spec.tools export_payslips is not a tool of this version's code",
        "tools: []|tools: [read_records]|founders-finance-v1: lists tools or handlers but has no"
            + " jar",
        "llm: granite|llm: gemma|hr-assistant-v1: llm gemma is no model of it, of Airlock"
            + " hr-assistant, of Space hr-acme or of AIsolate",
        // The last of two lists would load, silently
        "'    roles: [ceo, hr]'|'    roles: [ceo]\n    roles: [hr]'|Duplicate Object property"
            + " \"roles\"",
        // Never a role the token carries, so it would admit no one
        "roles: [employee, hr]|roles: [\" employee\"]|hr-assistant: spec.access.roles"
            + " \" employee\" has a space in it"
      })
  void givenBrokenDocument_whenLoad_thenProblemNamesDocumentAndField(
      String from, String to, String expected) throws IOException {
    // Arrange: one edit to the fixtures, applied to the first file that carries the text
    Map<String, String> files = edited(from, to);

    // Act / Assert
    assertThatThrownBy(() -> ConfigurationLoader.parse(files))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining(expected);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "'    roles: [ceo, hr]'|'    users: [eric@example.com]'|Space hr-acme",
        "roles: [employee, hr]|users: [eric@example.com]|Airlock hr-assistant"
      })
  void givenUsersField_whenLoad_thenRefusedAsUnknown(String from, String to, String document)
      throws IOException {
    // Arrange: a document written before roles; admitting nobody silently would hide it
    Map<String, String> files = edited(from, to);

    // Act / Assert
    assertThatThrownBy(() -> ConfigurationLoader.parse(files))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining(document + ": Unrecognized property \"users\"");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "'    roles: [ceo, hr]'|'    roles: [ceo, \"*\"]'|Space hr-acme",
        "roles: [employee, hr]|roles: [\"*\"]|Airlock hr-assistant"
      })
  void givenStarRole_whenLoad_thenRefused(String from, String to, String document)
      throws IOException {
    // Arrange: * would read as everyone, but roles match exactly
    Map<String, String> files = edited(from, to);

    // Act / Assert
    assertThatThrownBy(() -> ConfigurationLoader.parse(files))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining(
            document
                + ": spec.access.roles * is no role: list each role; only callers take * for"
                + " any");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "space.yaml|hr-acme-ds-acme-hr-a1b2c3|hr-acme",
        "airlocks.yaml|hr-acme-hr-assistant-ds-hr-documents-d4e5f6|hr-assistant"
      })
  void givenUrlWithPassword_whenLoad_thenTheProblemNeverEchoesIt(
      String file, String secretRef, String document) throws IOException {
    // Arrange: a data source URL that smuggles a password into the documents
    Map<String, String> files = read(FIXTURES);
    files.put(
        file,
        files
            .get(file)
            .replaceFirst(
                "5432/acme_hr(\\s+secretRef: " + secretRef + ")",
                "5432/acme_hr?password=hunter2$1"));

    // Act / Assert
    assertThatThrownBy(() -> ConfigurationLoader.parse(files))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining(document + ": spec.dataSources[0].url carries the parameter password")
        .hasMessageNotContaining("hunter2");
  }

  @Test
  void givenAirlockWithoutVersions_whenLoad_thenAccepted() throws IOException {
    // Arrange: the AIsolate UI creates an airlock before its first deploy
    Map<String, String> files = read(FIXTURES);
    files.put(
        "onboarding.yaml",
        "{apiVersion: aisolate.dev/v1, kind: Airlock, metadata: {name: onboarding},"
            + " spec: {space: hr-acme, displayName: Onboarding,"
            + " access: {roles: [employee], callers: [\"*\"]}}}");

    // Act
    Configuration configuration = ConfigurationLoader.parse(files);

    // Assert
    assertThat(configuration.versionsOf("onboarding")).isEmpty();
  }

  @Test
  void givenSpaceWithoutRoles_whenLoad_thenAccepted() throws IOException {
    // Arrange: the AIsolate UI creates a space by name and description, roles come afterwards
    Map<String, String> files = read(FIXTURES);
    files.put(
        "empty.yaml",
        "{apiVersion: aisolate.dev/v1, kind: Space, metadata: {name: empty-space},"
            + " spec: {displayName: Empty space, access: {roles: []}}}");

    // Act
    Configuration configuration = ConfigurationLoader.parse(files);

    // Assert
    assertThat(configuration.spaces().get("empty-space").spec().access().roles()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "[]|''",
        "[auditor]|auditor",
        // the space lists ceo: roles match exactly, so Ceo is another role
        "[Ceo]|Ceo"
      })
  void givenAirlockRolesNoneNotOnTheSpaceOrInAnotherCase_whenLoad_thenAccepted(
      String roles, String kept) throws IOException {
    // Arrange: a space's roles, then an airlock's own
    Map<String, String> files = edited("roles: [employee, hr]", "roles: " + roles);

    // Act
    Configuration configuration = ConfigurationLoader.parse(files);

    // Assert
    assertThat(configuration.airlocks().get("hr-assistant").spec().access().roles())
        .isEqualTo(kept.isEmpty() ? List.of() : List.of(kept));
  }

  @Test
  void givenAirlockWithClients_whenLoad_thenItsAccessCarriesThemAndOnlyItsDocumentsNameThem()
      throws IOException {
    // Arrange: a machine client on hr-assistant only
    Map<String, String> files = read(FIXTURES);
    files.put(
        "airlocks.yaml",
        files
            .get("airlocks.yaml")
            .replaceFirst(
                Pattern.quote("callers: [\"*\"]}"), "callers: [\"*\"], clients: [knime]}"));

    // Act
    Configuration configuration = ConfigurationLoader.parse(files);
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.of(configuration);

    // Assert
    assertThat(configuration.accessOf("hr-assistant").clients()).containsExactly("knime");
    assertThat(configuration.accessOf("founders-finance").clients()).isEmpty();
    assertThat(ConfigurationLoader.toYaml(List.of(configuration.airlocks().get("hr-assistant"))))
        .contains("clients:");
    assertThat(
            ConfigurationLoader.toYaml(List.of(configuration.airlocks().get("founders-finance"))))
        .doesNotContain("clients");
    assertThat(discovered)
        .extracting(DiscoveredAirlock::clients)
        .containsExactly(List.of("knime"), List.of());
    assertThat(DiscoveredAirlock.toJson(discovered.subList(1, 2))).doesNotContain("clients");
    assertThat(DiscoveredAirlock.fromJson(DiscoveredAirlock.toJson(discovered)))
        .isEqualTo(discovered);
  }

  @Test
  void givenOneAirlockThatKeepsConversations_whenToYaml_thenTheOtherIsWrittenAsBeforeTheSetting()
      throws IOException {
    // Arrange: hr-assistant keeps conversations; founders-finance says nothing of them
    Map<String, String> files =
        edited(
            "displayName: Acme HR assistant",
            "displayName: Acme HR assistant\n  conversations: {keep: true, retentionDays: 30}");

    // Act
    Configuration configuration = ConfigurationLoader.parse(files);
    String keeping =
        ConfigurationLoader.toYaml(List.of(configuration.airlocks().get("hr-assistant")));
    String silent =
        ConfigurationLoader.toYaml(List.of(configuration.airlocks().get("founders-finance")));

    // Assert: byte for byte, since one more key would give every airlock already deployed another
    // revision
    assertThat(keeping).endsWith("  conversations:\n    keep: true\n    retentionDays: 30\n");
    assertThat(silent)
        .isEqualTo(
            """
            ---
            apiVersion: aisolate.dev/v1
            kind: Airlock
            metadata:
              name: founders-finance
            spec:
              space: hr-acme
              displayName: Founders finance
              access:
                roles:
                - founder
                callers:
                - '*'
              llms:
              - id: granite
                provider: ollama
                url: http://ollama-founders.aisolate.svc:11434
                model: granite4.1:8b
              dataSources: []
            """);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        // Jackson takes a text or a whole number for keep
        "{keep: \"true\"}|true||",
        "{keep: 1}|true||",
        "{keep: -1}|true||",
        "{keep: \"false\"}|false||",
        "{keep: 0}|false||",
        // and a text or a fraction for the days
        "{keep: true, retentionDays: \"30\"}|true|30|",
        "{keep: true, retentionDays: 1.5}|true|1|",
        // a leading zero is no octal to it, as it is to PyYAML, which reads 24
        "{keep: true, retentionDays: 030}|true|30|",
        // YAML 1.1's words and numbers are text to it
        "{keep: yes}|||from String \"yes\": only \"true\" or \"false\" recognized",
        "{keep: on}|||from String \"on\": only \"true\" or \"false\" recognized",
        "{keep: no}|||from String \"no\": only \"true\" or \"false\" recognized",
        "{keep: off}|||from String \"off\": only \"true\" or \"false\" recognized",
        "{keep: ~}|||from String \"~\": only \"true\" or \"false\" recognized",
        "{keep: true, retentionDays: 0x1E}|||\"0x1E\": not a valid `java.lang.Integer`",
        "{keep: true, retentionDays: 1_000}|||\"1_000\": not a valid `java.lang.Integer`",
        "{keep: true, retentionDays: 1:30}|||\"1:30\": not a valid `java.lang.Integer`",
        "{keep: true, retentionDays: 99999999999}|||(99999999999) out of range of `int`"
      })
  void givenConversationsWrittenByHandAsAnotherType_whenLoad_thenReadAsJacksonCoercesOrRefused(
      String conversations, Boolean keep, Integer days, String refusal) throws IOException {
    // Arrange: but for the leading zero, the Python loader refuses what is read here and reads
    // what is refused here (conformance/README.md, conversations/setting.json), so a change of
    // this mapper's coercion must not pass unnoticed
    Map<String, String> files =
        edited(
            "displayName: Acme HR assistant",
            "displayName: Acme HR assistant\n  conversations: " + conversations);
    Configuration[] loaded = new Configuration[1];

    // Act
    Throwable thrown = catchThrowable(() -> loaded[0] = ConfigurationLoader.parse(files));

    // Assert
    if (refusal == null) {
      assertThat(thrown).isNull();
      assertThat(loaded[0].airlocks().get("hr-assistant").spec().conversations())
          .isEqualTo(new AirlockDocument.Conversations(keep, days));
    } else {
      assertThat(thrown).isInstanceOf(ConfigurationException.class).hasMessageContaining(refusal);
    }
  }

  @Test
  void givenRelease_whenDiscovered_thenEachAirlockWithItsVersionsInOrderNoPromptOrModel()
      throws IOException {
    // Arrange: two more versions of hr-assistant, listed out of order
    Map<String, String> files = read(FIXTURES);
    files.put(
        "more.yaml",
        "{apiVersion: aisolate.dev/v1, kind: AirlockVersion, metadata: {name: hr-assistant-v10},"
            + " spec: {airlock: hr-assistant, version: v10, llm: granite, prompt: hi}}\n"
            + "---\n"
            + "{apiVersion: aisolate.dev/v1, kind: AirlockVersion, metadata: {name:"
            + " hr-assistant-v2}, spec: {airlock: hr-assistant, version: v2, description: Second,"
            + " llm: granite, prompt: hi}}");
    Configuration configuration = ConfigurationLoader.parse(files);

    // Act
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.of(configuration);

    // Assert: founders-finance has no description, its version neither and no code yet
    assertThat(discovered)
        .extracting(DiscoveredAirlock::id, DiscoveredAirlock::name, DiscoveredAirlock::description)
        .containsExactly(
            tuple(
                "hr-assistant",
                "Acme HR assistant",
                "Answers people, pay and HR document questions."),
            tuple("founders-finance", "Founders finance", ""));
    assertThat(discovered.get(0).versions())
        .containsExactly(
            new DiscoveredAirlock.Version(
                "v1",
                "Pay from the tools, policies from the HR documents.",
                List.of("read_records", "aggregate_records"),
                null,
                null),
            new DiscoveredAirlock.Version("v2", "Second", List.of(), null, null),
            new DiscoveredAirlock.Version("v10", "", List.of(), null, null));
    assertThat(discovered.get(1).versions())
        .containsExactly(new DiscoveredAirlock.Version("v1", "", List.of(), null, null));
    assertThat(discovered)
        .extracting(DiscoveredAirlock::roles)
        .containsExactly(List.of("ceo", "hr", "employee"), List.of("ceo", "hr", "founder"));
    assertThat(DiscoveredAirlock.toJson(discovered))
        .doesNotContain("granite")
        .doesNotContain("prompt");
  }

  @Test
  void givenAVersionThatBorrows_whenDiscovered_thenItsToolsAreListedAsNamed() throws IOException {
    // Arrange: hr-assistant's v1 lists a tool of its own code and one hr-contracts lends it
    Configuration configuration =
        ConfigurationLoader.parse(
            edited(
                "tools: [read_records, aggregate_records]",
                "tools: [read_records, hr-contracts/read_headcount]"));

    // Act
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.of(configuration);

    // Assert: discovery lists what the version names, the borrowed tool in its documents' form
    assertThat(discovered.get(0).versions())
        .extracting(DiscoveredAirlock.Version::tools)
        .containsExactly(List.of("read_records", "hr-contracts/read_headcount"));
  }

  @Test
  void givenOneAirlockThatKeepsConversations_whenDiscovered_thenOnlyItSaysSo() throws IOException {
    // Arrange: hr-assistant keeps conversations; founders-finance says nothing of them
    Configuration configuration =
        ConfigurationLoader.parse(
            edited(
                "displayName: Acme HR assistant",
                "displayName: Acme HR assistant\n  conversations: {keep: true}"));

    // Act
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.of(configuration);

    // Assert
    assertThat(discovered)
        .extracting(DiscoveredAirlock::id, DiscoveredAirlock::conversations)
        .containsExactly(tuple("hr-assistant", true), tuple("founders-finance", false));
  }

  @Test
  void givenDiscoveryJsonWithoutConversationsKey_whenRead_thenItReadsFalse() {
    // Arrange: a ConfigMap the controller wrote before the key existed
    String json =
        "[{\"id\":\"a\",\"space\":\"s\",\"name\":\"A\",\"description\":\"\","
            + "\"roles\":[],\"callers\":[],\"versions\":[]}]";

    // Act
    List<DiscoveredAirlock> read = DiscoveredAirlock.fromJson(json);

    // Assert
    assertThat(read).extracting(DiscoveredAirlock::conversations).containsExactly(false);
  }

  static Stream<List<String>> testerLists() {
    // The second is a draft nobody can ask: still a draft, wherever its document travels
    return Stream.of(List.of("eric@example.com", "nora@example.com"), List.of());
  }

  @ParameterizedTest
  @MethodSource("testerLists")
  void givenDraftVersion_whenDiscoveredAndReadBack_thenItsTestersSurvive(List<String> testers)
      throws IOException {
    // Arrange: hr-assistant's v1 is the draft; founders-finance's v1 is none
    Configuration configuration =
        ConfigurationLoader.parse(withDraft("draft: {testers: " + testers + "}"));

    // Act
    List<DiscoveredAirlock> readBack =
        DiscoveredAirlock.fromJson(DiscoveredAirlock.toJson(DiscoveredAirlock.of(configuration)));

    // Assert
    assertThat(readBack.get(0).versions())
        .extracting(DiscoveredAirlock.Version::testers)
        .containsExactly(testers);
    assertThat(readBack.get(1).versions())
        .extracting(DiscoveredAirlock.Version::testers)
        .containsOnlyNulls();
  }

  @Test
  void givenVersionWithoutDraft_whenWritten_thenNoTestersKey() {
    // Arrange: the fixtures, where no version is a draft
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.of(ConfigurationLoader.load(FIXTURES));

    // Act
    String json = DiscoveredAirlock.toJson(discovered);

    // Assert: a version that is no draft is listed as it was, and reads back as none
    assertThat(json).doesNotContain("testers");
    assertThat(DiscoveredAirlock.fromJson(json))
        .flatExtracting(DiscoveredAirlock::versions)
        .extracting(DiscoveredAirlock.Version::testers)
        .containsOnlyNulls();
  }

  /** The fixtures plus hr-assistant's v2, a gateway of {@code gateway}, one line of flow YAML. */
  private static Map<String, String> withGateway(String gateway) throws IOException {
    Map<String, String> files = read(FIXTURES);
    files.put(
        "gateway.yaml",
        "{apiVersion: aisolate.dev/v1, kind: AirlockVersion, metadata: {name: hr-assistant-v2},"
            + " spec: {airlock: hr-assistant, version: v2, gateway: "
            + gateway
            + "}}");
    return files;
  }

  @Test
  void givenGatewayBesideAChatVersion_whenDiscoveredAndReadBack_thenOnlyTheGatewayListsModels()
      throws IOException {
    // Arrange: hr-assistant's v1 is a chat version, its v2 a gateway
    Configuration configuration =
        ConfigurationLoader.parse(withGateway("{models: [nomic, granite], onBehalfOf: [knime]}"));

    // Act
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.of(configuration);
    String json = DiscoveredAirlock.toJson(discovered);

    // Assert: the gateway's models in its order; a chat version listed as it was, without the key
    assertThat(discovered.get(0).versions())
        .extracting(DiscoveredAirlock.Version::version, DiscoveredAirlock.Version::models)
        .containsExactly(tuple("v1", null), tuple("v2", List.of("nomic", "granite")));
    assertThat(DiscoveredAirlock.toJson(discovered.subList(1, 2))).doesNotContain("models");
    assertThat(DiscoveredAirlock.fromJson(json)).isEqualTo(discovered);
    assertThat(json).doesNotContain("knime").doesNotContain("granite4.1");
  }

  /** The tool server archive, as one line of flow YAML under an Airlock's spec. */
  private static final String ARCHIVE_TOOL_SERVER =
      "toolServers: [{id: archive, url: 'https://archive.internal.example/mcp',"
          + " audience: archive-api, secretRef: hr-acme-archive-ts-archive-k3x9pa}]";

  /** A connector of {@code airlock}'s tool server archive, labelled {@code version}. */
  private static String connector(String airlock, String version) {
    return "{apiVersion: aisolate.dev/v1, kind: AirlockVersion, metadata: {name: "
        + airlock
        + "-"
        + version
        + "}, spec: {airlock: "
        + airlock
        + ", version: "
        + version
        + ", connector: {toolServer: archive}, tools: [search_minutes]}}";
  }

  /** An Airlock of hr-acme any caller may reach, with {@code more} after its access. */
  private static String airlockOfHrAcme(String name, String more) {
    return "{apiVersion: aisolate.dev/v1, kind: Airlock, metadata: {name: "
        + name
        + "}, spec: {space: hr-acme, displayName: "
        + name
        + ", access: {callers: ['*']}"
        + more
        + "}}";
  }

  @Test
  void givenAnAirlockWithAChatVersionAndAConnector_whenDiscovered_thenTheChatVersionAloneIsListed()
      throws IOException {
    // Arrange: hr-assistant's v1 is a chat version, its archive a connector of its tool server
    Map<String, String> files =
        edited(
            "displayName: Acme HR assistant",
            "displayName: Acme HR assistant\n  " + ARCHIVE_TOOL_SERVER);
    files.put("connector.yaml", connector("hr-assistant", "archive"));
    Configuration configuration = ConfigurationLoader.parse(files);

    // Act
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.of(configuration);

    // Assert: discovery lists the endpoints a client may use, and a connector has none
    assertThat(discovered.get(0).id()).isEqualTo("hr-assistant");
    assertThat(discovered.get(0).versions())
        .extracting(DiscoveredAirlock.Version::version)
        .containsExactly("v1");
    assertThat(DiscoveredAirlock.toJson(discovered)).doesNotContain("search_minutes");
  }

  @Test
  void givenAnAirlockWhoseOnlyVersionIsAConnector_whenDiscovered_thenTheAirlockIsNotListed()
      throws IOException {
    // Arrange: archive of hr-acme, its one version a connector
    Map<String, String> files = read(FIXTURES);
    files.put(
        "archive.yaml",
        airlockOfHrAcme("archive", ", " + ARCHIVE_TOOL_SERVER)
            + "\n---\n"
            + connector("archive", "v1"));
    Configuration configuration = ConfigurationLoader.parse(files);

    // Act
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.of(configuration);

    // Assert: listed with none it would read as an airlock before its first deploy
    assertThat(configuration.versionsOf("archive")).hasSize(1);
    assertThat(discovered)
        .extracting(DiscoveredAirlock::id)
        .containsExactlyInAnyOrder("hr-assistant", "founders-finance");
  }

  @Test
  void givenAnAirlockWithoutAVersion_whenDiscovered_thenItIsListedWithNone() throws IOException {
    // Arrange: travel-desk of hr-acme, before its first deploy
    Map<String, String> files = read(FIXTURES);
    files.put("travel-desk.yaml", airlockOfHrAcme("travel-desk", ""));
    Configuration configuration = ConfigurationLoader.parse(files);

    // Act
    List<DiscoveredAirlock> discovered = DiscoveredAirlock.of(configuration);

    // Assert
    assertThat(discovered)
        .filteredOn(airlock -> airlock.id().equals("travel-desk"))
        .singleElement()
        .satisfies(airlock -> assertThat(airlock.versions()).isEmpty());
  }

  @Test
  void givenGateway_whenCanonicalAndLoadedBack_thenTheSameGatewayAndRevision() throws IOException {
    // Arrange: the controller serves a version's pods the canonical form, never the file
    Configuration configuration =
        ConfigurationLoader.parse(withGateway("{models: [nomic, granite]}"));
    AirlockVersionDocument gateway = configuration.airlockVersions().get("hr-assistant-v2");

    // Act
    String canonical = ConfigurationLoader.canonical(gateway);
    Configuration reloaded =
        ConfigurationLoader.parse(
            Map.of(
                "documents.yaml",
                ConfigurationLoader.toYaml(
                    Stream.of(
                            Stream.of(configuration.global()),
                            configuration.spaces().values().stream(),
                            configuration.airlocks().values().stream(),
                            configuration.airlockVersions().values().stream())
                        .flatMap(documents -> documents)
                        .toList())));

    // Assert: no llm or prompt; its catalogue entries those it names, in id order
    assertThat(canonical)
        .contains("gateway:\n    models:\n    - nomic\n    - granite\n    onBehalfOf: []\n")
        .doesNotContain("llm:")
        .doesNotContain("prompt:");
    assertThat(reloaded.airlockVersions().get("hr-assistant-v2")).isEqualTo(gateway);
    assertThat(reloaded.revision()).isEqualTo(configuration.revision());
    assertThat(reloaded.gatewayLlmsOf("hr-assistant-v2")).containsExactly(GRANITE, NOMIC);
    assertThat(reloaded.gatewayLlmsOf("hr-assistant-v1")).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "gateway.yaml|airlock: hr-assistant|airlock: nowhere|gateway.yaml: AirlockVersion"
            + " hr-assistant-v2: spec.airlock nowhere is no Airlock",
        "airlocks.yaml|space: hr-acme|space: nowhere|airlocks.yaml: Airlock hr-assistant:"
            + " spec.space nowhere is no Space"
      })
  void givenGatewayWithoutACatalogue_whenLoad_thenOnlyTheMissingDocumentIsReported(
      String file, String from, String to, String problem) throws IOException {
    // Arrange: without its airlock, or its airlock's space, there is no catalogue to look its
    // models up in
    Map<String, String> files = withGateway("{models: [nova]}");
    files.computeIfPresent(file, (name, text) -> text.replaceFirst(Pattern.quote(from), to));

    // Act
    Throwable thrown = catchThrowable(() -> ConfigurationLoader.parse(files));

    // Assert
    assertThat(thrown)
        .isInstanceOfSatisfying(
            ConfigurationException.class, e -> assertThat(e.problems()).containsExactly(problem));
  }

  @Test
  void givenAirlockOfNoSpace_whenLoad_thenOnlyTheMissingSpaceIsReported() throws IOException {
    // Arrange
    Map<String, String> files = read(FIXTURES);
    files.put(
        "airlocks.yaml",
        files.get("airlocks.yaml").replaceFirst("space: hr-acme", "space: nowhere"));

    // Act / Assert
    assertThatThrownBy(() -> ConfigurationLoader.parse(files))
        .isInstanceOfSatisfying(
            ConfigurationException.class,
            e ->
                assertThat(e.problems())
                    .containsExactly(
                        "airlocks.yaml: Airlock hr-assistant: spec.space nowhere is no Space"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"pilot", "2026-10"})
  void givenVersionLabelWithinTheRule_whenLoad_thenAccepted(String label) throws IOException {
    // Arrange: the fixtures carry only v1; metadata.name follows the label
    Map<String, String> files = read(FIXTURES);
    files.put(
        "extra.yaml",
        "{apiVersion: aisolate.dev/v1, kind: AirlockVersion, metadata: {name: hr-assistant-"
            + label
            + "}, spec: {airlock: hr-assistant, version: "
            + label
            + ", llm: granite, prompt: hi}}");

    // Act
    Configuration configuration = ConfigurationLoader.parse(files);

    // Assert
    assertThat(configuration.airlockVersions()).containsKey("hr-assistant-" + label);
  }

  @Test
  void givenDocumentsWithAJarConfigMap_whenLoad_thenTheConfigMapIsSkipped() throws IOException {
    // Arrange: a release directory may hold other API groups' objects beside the documents
    Configuration original = ConfigurationLoader.load(FIXTURES);
    Map<String, String> files = read(FIXTURES);
    files.put(
        "jars.yaml",
        "apiVersion: v1\nkind: ConfigMap\nmetadata: {name: hr-acme-hr-assistant-v1-jar}\n"
            + "binaryData: {hr-assistant-v1.jar: UEsDBA==}\n");

    // Act
    Configuration loaded = ConfigurationLoader.parse(files);

    // Assert
    assertThat(loaded.revision()).isEqualTo(original.revision());
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{apiVersion: aisolate.dev/v1, kind: Airlock, metadata: {name: onboarding},"
            + " spec: {space: hr-acme, access: {roles: [employee],"
            + " callers: [\"*\"]}, dataSources: [{id: acme_hr, url:"
            + " \"jdbc:postgresql://db:5432/a\"}, {id: acme_hr, url:"
            + " \"jdbc:postgresql://db:5432/b\"}]}}"
            + "|onboarding: spec.dataSources[1].id acme_hr is listed twice",
        "{apiVersion: aisolate.dev/v1, kind: Airlock, metadata: {name: onboarding},"
            + " spec: {space: hr-acme}}"
            + "|onboarding: spec.access.callers must name at least one calling client",
        "{apiVersion: aisolate.dev/v1, kind: Airlock, spec: {space: hr-acme}}"
            + "|extra.yaml: Airlock: metadata.name '': use 2 to 41",
        "{apiVersion: aisolate.dev/v1, kind: AirlockVersion,"
            + " spec: {airlock: hr-assistant, version: v2, llm: granite, prompt: hi}}"
            + "|extra.yaml: AirlockVersion: metadata.name is required",
        "{apiVersion: aisolate.dev/v1, kind: AirlockVersion, metadata: {name: hr-assistant-v2},"
            + " spec: {airlock: hr-assistant, version: v2}}"
            + "|hr-assistant-v2: spec.llm is required",
        "{apiVersion: aisolate.dev/v1, kind: AirlockVersion, metadata: {name: hr-assistant-v2},"
            + " spec: {airlock: hr-assistant, version: v2, llm: granite, prompt: hi,"
            + " preLLM: {contextPreparator: {handlers: [HrDocumentsContextPreparator]}}}}"
            + "|hr-assistant-v2: lists tools or handlers but has no jar",
        "{apiVersion: aisolate.dev/v1, kind: Global, metadata: {name: other}}"
            + "|extra.yaml: Global other: metadata.name must be aisolate",
        "{apiVersion: aisolate.dev/v1, kind: Global, metadata: {name: aisolate}}"
            + "|extra.yaml: Global aisolate: already defined in global.yaml"
      })
  void givenExtraDocument_whenLoad_thenProblemNamesDocumentAndField(
      String document, String expected) throws IOException {
    // Arrange: the fixtures plus one document the loader must refuse
    Map<String, String> files = read(FIXTURES);
    files.put("extra.yaml", document);

    // Act / Assert
    assertThatThrownBy(() -> ConfigurationLoader.parse(files))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining(expected);
  }

  @Test
  void givenDocuments_whenToYaml_thenLoadsBackEqual() throws IOException {
    // Arrange
    Configuration configuration = ConfigurationLoader.load(FIXTURES);

    // Act
    String yaml =
        ConfigurationLoader.toYaml(
            List.of(
                configuration.global(),
                configuration.spaces().get("hr-acme"),
                configuration.airlocks().get("hr-assistant"),
                configuration.airlocks().get("founders-finance"),
                configuration.airlockVersions().get("hr-assistant-v1"),
                configuration.airlockVersions().get("founders-finance-v1")));
    Configuration reloaded = ConfigurationLoader.parse(Map.of("documents.yaml", yaml));

    // Assert
    assertThat(yaml)
        .contains("kind: Global")
        .contains("kind: Space")
        .contains("kind: Airlock")
        .contains("kind: AirlockVersion")
        .contains("preLLM:")
        .contains("postLLM:")
        .contains("dataSources:")
        .contains("jar:");
    assertThat(reloaded.airlockVersions()).isEqualTo(configuration.airlockVersions());
    assertThat(reloaded.airlocks()).isEqualTo(configuration.airlocks());
    assertThat(reloaded.spaces().get("hr-acme")).isEqualTo(configuration.spaces().get("hr-acme"));
    assertThat(reloaded.revision()).isEqualTo(configuration.revision());
  }

  @Test
  void givenDraftWithTesters_whenLoaded_thenTheSpecCarriesThem() throws IOException {
    // Arrange
    Map<String, String> files = withDraft("draft: {testers: [eric@example.com, nora@example.com]}");

    // Act
    Configuration configuration = ConfigurationLoader.parse(files);

    // Assert: in the document's order, and on that version alone
    assertThat(configuration.airlockVersions().get("hr-assistant-v1").spec().draft().testers())
        .containsExactly("eric@example.com", "nora@example.com");
    assertThat(configuration.airlockVersions().get("founders-finance-v1").spec().draft()).isNull();
  }

  @Test
  void givenVersionWithoutDraft_whenCanonical_thenNoDraftKeyAndTheRevisionOfBefore() {
    // Arrange: the fixtures, whose text and revision below were taken before a version could be a
    // draft
    Configuration configuration = ConfigurationLoader.load(FIXTURES);

    // Act
    String canonical =
        ConfigurationLoader.canonical(configuration.airlockVersions().get("hr-assistant-v1"));

    // Assert: byte for byte what it was, so the upgrade restarts no pod and renames no revision
    assertThat(canonical)
        .isEqualTo(
            """
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata:
              name: hr-assistant-v1
            spec:
              airlock: hr-assistant
              version: v1
              description: "Pay from the tools, policies from the HR documents."
              preLLM:
                contextPreparator:
                  handlers:
                  - HrDocumentsContextPreparator
                conversationMemory:
                  handlers:
                  - SessionMemory
              llm: granite
              prompt: |
                You are the Acme HR assistant. All amounts are in EUR.
              tools:
              - read_records
              - aggregate_records
              postLLM:
                answerVerifier:
                  handlers:
                  - SalaryVerifier
              llms: []
              jar:
                digest: sha256:9f2c
                tools:
                - read_records
                - aggregate_records
            """)
        .doesNotContain("draft");
    assertThat(configuration.revision()).isEqualTo("bc236b3f290a");
  }

  @Test
  void givenAnAirlockWithoutLending_whenWritten_thenItsCanonicalFormIsAsBeforeTheField() {
    // Arrange: the fixture's Airlock, and the same one built as every caller built it before the
    // field, with the seven-argument constructor
    AirlockDocument airlock = ConfigurationLoader.load(FIXTURES).airlocks().get("hr-assistant");
    AirlockDocument.Spec spec = airlock.spec();
    AirlockDocument before =
        new AirlockDocument(
            airlock.metadata(),
            new AirlockDocument.Spec(
                spec.space(),
                spec.displayName(),
                spec.description(),
                spec.access(),
                spec.llms(),
                spec.dataSources(),
                spec.conversations()));

    // Act
    String canonical = ConfigurationLoader.canonical(airlock);

    // Assert: byte for byte, since one more key would give every airlock already deployed another
    // revision
    assertThat(canonical)
        .doesNotContain("lending")
        .isEqualTo(ConfigurationLoader.canonical(before));
  }

  @Test
  void
      givenAnAirlockWithLending_whenWithoutLending_thenTheDocumentAndTheRevisionOfTheSetAreThoseWithoutTheBlock()
          throws IOException {
    // Arrange: the fixtures, and the same with hr-assistant lending one tool of its version
    Configuration plain = ConfigurationLoader.load(FIXTURES);
    Configuration lending =
        ConfigurationLoader.parse(
            edited(
                "displayName: Acme HR assistant",
                "displayName: Acme HR assistant\n"
                    + "  lending:\n"
                    + "    version: v1\n"
                    + "    to:\n"
                    + "    - {space: planning, airlock: workforce-cost, tools: [read_records]}"));
    AirlockDocument lender = lending.airlocks().get("hr-assistant");

    // Act
    AirlockDocument without = lender.withoutLending();
    Map<String, AirlockDocument> airlocks = new LinkedHashMap<>(lending.airlocks());
    airlocks.replaceAll((name, airlock) -> airlock.withoutLending());
    String revision =
        ConfigurationLoader.revision(
            lending.global(), lending.spaces(), airlocks, lending.airlockVersions());

    // Assert: the pods are served the documents without the block, so a lending changes no
    // revision and restarts no pod
    assertThat(lender.lends()).isTrue();
    assertThat(lending.revision()).isNotEqualTo(plain.revision());
    assertThat(without.lends()).isFalse();
    assertThat(without.spec().lending()).isNull();
    assertThat(without).isEqualTo(plain.airlocks().get("hr-assistant"));
    assertThat(ConfigurationLoader.canonical(without))
        .isEqualTo(ConfigurationLoader.canonical(plain.airlocks().get("hr-assistant")));
    assertThat(revision).isEqualTo(plain.revision());
  }

  @Test
  void givenAnAirlockWithoutToolServers_whenWritten_thenItsCanonicalFormIsAsBeforeTheField() {
    // Arrange: the fixture's Airlock, and the same one built as every caller built it before the
    // field, with the eight-argument constructor
    AirlockDocument airlock = ConfigurationLoader.load(FIXTURES).airlocks().get("hr-assistant");
    AirlockDocument.Spec spec = airlock.spec();
    AirlockDocument before =
        new AirlockDocument(
            airlock.metadata(),
            new AirlockDocument.Spec(
                spec.space(),
                spec.displayName(),
                spec.description(),
                spec.access(),
                spec.llms(),
                spec.dataSources(),
                spec.conversations(),
                spec.lending()));

    // Act
    String canonical = ConfigurationLoader.canonical(airlock);

    // Assert: absent is null, never an empty list, which would be written and give every airlock
    // already deployed another revision
    assertThat(spec.toolServers()).isNull();
    assertThat(airlock.toolServers()).isEmpty();
    assertThat(airlock).isEqualTo(before);
    assertThat(canonical)
        .doesNotContain("toolServers")
        .isEqualTo(ConfigurationLoader.canonical(before));
  }

  @Test
  void givenAVersionWithoutAConnector_whenWritten_thenItsCanonicalFormIsAsBeforeTheField() {
    // Arrange: the fixture's version, and the same one built as every caller built it before the
    // field, with the twelve-argument constructor
    AirlockVersionDocument version =
        ConfigurationLoader.load(FIXTURES).airlockVersions().get("hr-assistant-v1");
    AirlockVersionDocument.Spec spec = version.spec();
    AirlockVersionDocument before =
        new AirlockVersionDocument(
            version.metadata(),
            new AirlockVersionDocument.Spec(
                spec.airlock(),
                spec.version(),
                spec.description(),
                spec.preLLM(),
                spec.llm(),
                spec.prompt(),
                spec.tools(),
                spec.postLLM(),
                spec.llms(),
                spec.jar(),
                spec.draft(),
                spec.gateway()));

    // Act
    String canonical = ConfigurationLoader.canonical(version);

    // Assert: byte for byte, so no running version restarts for a field it does not use
    assertThat(spec.connector()).isNull();
    assertThat(version.isConnector()).isFalse();
    assertThat(version.isChat()).isTrue();
    assertThat(version).isEqualTo(before);
    assertThat(canonical)
        .doesNotContain("connector")
        .isEqualTo(ConfigurationLoader.canonical(before));
  }

  @Test
  void givenAnAirlockWithToolServersAndALending_whenWithoutLending_thenItKeepsItsToolServers()
      throws IOException {
    // Arrange: hr-assistant defines a tool server and lends a tool of its version
    Configuration configuration =
        ConfigurationLoader.parse(
            edited(
                "displayName: Acme HR assistant",
                "displayName: Acme HR assistant\n"
                    + "  toolServers:\n"
                    + "  - {id: archive, url: 'https://archive.internal.example/mcp',"
                    + " audience: archive-api, secretRef: hr-acme-hr-assistant-ts-archive-k3x9pa}\n"
                    + "  lending:\n"
                    + "    version: v1\n"
                    + "    to:\n"
                    + "    - {space: planning, airlock: workforce-cost, tools: [read_records]}"));
    AirlockDocument lender = configuration.airlocks().get("hr-assistant");

    // Act
    AirlockDocument without = lender.withoutLending();

    // Assert: a connector's pod is served its airlock without the lending, and still finds the
    // tool server its block names
    assertThat(without.lends()).isFalse();
    assertThat(without.spec().lending()).isNull();
    assertThat(without.spec().toolServers())
        .containsExactly(
            new AirlockDocument.ToolServer(
                "archive",
                "https://archive.internal.example/mcp",
                "archive-api",
                null,
                "hr-acme-hr-assistant-ts-archive-k3x9pa"));
    assertThat(without.toolServer("archive")).isEqualTo(lender.toolServer("archive"));
    assertThat(without.toolServer("ledger")).isNull();
    assertThat(ConfigurationLoader.canonical(without))
        .contains("toolServers")
        .doesNotContain("lending");
  }

  @Test
  void
      givenAnAirlockWithTwoToolServersAndALending_whenServedToEachVersion_thenAConnectorGetsItsOwnServerAloneAndAnyOtherVersionNone()
          throws IOException {
    // Arrange: hr-assistant defines archive and ledger and lends a tool of its chat version; a
    // connector of it names ledger
    AirlockDocument plain = ConfigurationLoader.load(FIXTURES).airlocks().get("hr-assistant");
    Configuration configuration =
        ConfigurationLoader.parse(
            edited(
                "displayName: Acme HR assistant",
                "displayName: Acme HR assistant\n"
                    + "  toolServers:\n"
                    + "  - {id: archive, url: 'https://archive.internal.example/mcp',"
                    + " audience: archive-api, secretRef: hr-acme-hr-assistant-ts-archive-k3x9pa}\n"
                    + "  - {id: ledger, url: 'https://ledger.internal.example/mcp',"
                    + " audience: ledger-api, secretRef: hr-acme-hr-assistant-ts-ledger-p4q5r6}\n"
                    + "  lending:\n"
                    + "    version: v1\n"
                    + "    to:\n"
                    + "    - {space: planning, airlock: workforce-cost, tools: [read_records]}"));
    AirlockDocument airlock = configuration.airlocks().get("hr-assistant");
    AirlockVersionDocument connector =
        new AirlockVersionDocument(
            new Metadata("hr-assistant-ledger"),
            new AirlockVersionDocument.Spec(
                "hr-assistant",
                "ledger",
                null,
                null,
                null,
                null,
                List.of("search_ledger"),
                null,
                List.of(),
                null,
                null,
                null,
                new AirlockVersionDocument.Connector("ledger")));

    // Act
    AirlockDocument toChat =
        airlock.servedTo(configuration.airlockVersions().get("hr-assistant-v1"));
    AirlockDocument toConnector = airlock.servedTo(connector);

    // Assert: a version's revision hashes what it is served, so the chat version's is that of the
    // airlock without either block, and the connector's moves with its own server alone
    assertThat(toChat).isEqualTo(plain);
    assertThat(ConfigurationLoader.canonical(toChat)).doesNotContain("toolServers");
    assertThat(toConnector)
        .isEqualTo(
            new AirlockDocument(
                plain.metadata(),
                new AirlockDocument.Spec(
                    plain.spec().space(),
                    plain.spec().displayName(),
                    plain.spec().description(),
                    plain.spec().access(),
                    plain.spec().llms(),
                    plain.spec().dataSources(),
                    plain.spec().conversations(),
                    null,
                    List.of(airlock.toolServer("ledger")))));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "draft: {}|hr-assistant-v1: spec.draft.testers is required",
        "draft: {testers: [eric]}|hr-assistant-v1: spec.draft.testers eric is no e-mail",
        "draft: {testers: [eric@example.com], roles: [ceo]}|hr-assistant-v1: Unrecognized"
            + " property \"roles\"",
        // The key with nothing under it, or under its list: YAML reads either as null
        "draft:|hr-assistant-v1: spec.draft.testers is required",
        "draft: {testers: }|hr-assistant-v1: spec.draft.testers is required",
        // The empty values a lenient reader would also take for null
        "draft: []|hr-assistant-v1: Cannot deserialize value of type"
            + " `com.reportix.aisolate.config.AirlockVersionDocument$Draft` from Array value",
        "draft: \"\"|hr-assistant-v1: Cannot coerce empty String"
      })
  void givenBrokenDraft_whenLoaded_thenRefusedWithItsProblem(String draftYaml, String problem)
      throws IOException {
    // Arrange: a draft read as no draft would answer everyone its airlock admits
    Map<String, String> files = withDraft(draftYaml);

    // Act / Assert
    assertThatThrownBy(() -> ConfigurationLoader.parse(files))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining(problem);
  }

  static Stream<Arguments> testerPairs() {
    return Stream.of(
        arguments(
            named(
                "two that differ in the letters A to Z",
                List.of("eric@example.com", "ERIC@example.com")),
            List.of(
                "airlock-versions.yaml: AirlockVersion hr-assistant-v1: spec.draft.testers lists"
                    + " eric@example.com twice")),
        // Admission folds no other letter, so it holds each of these pairs for two testers
        arguments(
            named(
                "two that differ in a capital with an accent",
                List.of("jos\u00e9@example.com", "jos\u00c9@example.com")),
            List.of()),
        arguments(
            named(
                "two that differ in the Kelvin sign for a k",
                List.of("erik@example.com", "eri\u212a@example.com")),
            List.of()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("testerPairs")
  void givenDraftWithTwoTesters_whenLoaded_thenARepeatIsToldByTheLettersAToZAlone(
      List<String> testers, List<String> expected) throws IOException {
    // Arrange: a list admission reads as two testers must load as two, in both languages
    Map<String, String> files = withDraft("draft: {testers: " + testers + "}");
    Configuration loaded = null;
    List<String> problems = List.of();

    // Act
    try {
      loaded = ConfigurationLoader.parse(files);
    } catch (ConfigurationException refused) {
      problems = refused.problems();
    }

    // Assert: a pair that loads keeps both entries as they were written
    assertThat(problems).isEqualTo(expected);
    if (expected.isEmpty()) {
      assertThat(loaded.airlockVersions().get("hr-assistant-v1").spec().draftTesters())
          .isEqualTo(testers);
    }
  }

  @ParameterizedTest
  @MethodSource("testerLists")
  void givenDraft_whenCanonicalAndLoadedBack_thenTheSameDraft(List<String> testers)
      throws IOException {
    // Arrange: the controller serves a version's pods the canonical form, never the file
    Configuration configuration =
        ConfigurationLoader.parse(withDraft("draft: {testers: " + testers + "}"));

    // Act
    Configuration reloaded =
        ConfigurationLoader.parse(
            Map.of(
                "documents.yaml",
                ConfigurationLoader.toYaml(
                    Stream.of(
                            Stream.of(configuration.global()),
                            configuration.spaces().values().stream(),
                            configuration.airlocks().values().stream(),
                            configuration.airlockVersions().values().stream())
                        .flatMap(documents -> documents)
                        .toList())));

    // Assert: the pods read the list the document was written with, an empty one included
    assertThat(reloaded.airlockVersions().get("hr-assistant-v1").spec().draft())
        .isEqualTo(new AirlockVersionDocument.Draft(testers));
    assertThat(reloaded.revision()).isEqualTo(configuration.revision());
  }

  @Test
  void givenDraftWithNoTesters_whenLoaded_thenAnEmptyListNotAnAbsentOne() throws IOException {
    // Arrange: a draft nobody can ask, never an open version
    Map<String, String> files = withDraft("draft: {testers: []}");

    // Act
    AirlockVersionDocument.Spec spec =
        ConfigurationLoader.parse(files).airlockVersions().get("hr-assistant-v1").spec();

    // Assert
    assertThat(spec.draft()).isNotNull();
    assertThat(spec.draft().testers()).isNotNull().isEmpty();
  }

  @Test
  void givenNoGlobal_whenLoad_thenAnEmptyOneAndOnlyTheGlobalLlmIsMissing() throws IOException {
    // Arrange: a space's documents load alone; its versions then see no global LLM
    Map<String, String> files = read(FIXTURES);
    files.remove("global.yaml");

    // Act
    Throwable thrown = catchThrowable(() -> ConfigurationLoader.parse(files));

    // Assert
    assertThat(thrown)
        .isInstanceOfSatisfying(
            ConfigurationException.class,
            e ->
                assertThat(e.problems())
                    .containsExactly(
                        "airlock-versions.yaml: AirlockVersion hr-assistant-v1: llm granite is no"
                            + " model of it, of Airlock hr-assistant, of Space hr-acme or of"
                            + " AIsolate"));
  }

  @Test
  void givenEmptyDirectory_whenLoad_thenRejected(@TempDir Path empty) {
    // Arrange / Act
    Throwable thrown = catchThrowable(() -> ConfigurationLoader.load(empty));

    // Assert
    assertThat(thrown)
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("no documents");
  }

  private static Map<String, String> read(Path dir) throws IOException {
    Map<String, String> files = new LinkedHashMap<>();
    try (Stream<Path> list = Files.list(dir)) {
      for (Path file : list.sorted().toList()) {
        files.put(file.getFileName().toString(), Files.readString(file));
      }
    }
    return files;
  }

  /**
   * The fixtures with one edit, applied to the first file, in name order, that carries {@code
   * from}.
   */
  private static Map<String, String> edited(String from, String to) throws IOException {
    Map<String, String> files = read(FIXTURES);
    for (Map.Entry<String, String> file : files.entrySet()) {
      if (file.getValue().contains(from)) {
        file.setValue(file.getValue().replaceFirst(Pattern.quote(from), to));
        break;
      }
    }
    return files;
  }

  /** The fixtures with {@code draft}, one line of YAML, added to hr-assistant-v1's spec. */
  private static Map<String, String> withDraft(String draft) throws IOException {
    return edited("version: v1", "version: v1\n  " + draft);
  }

  static Stream<String> acceptedDeclarations() {
    // Unset or blank: the pod declares none; else the one the mounted files hash to
    return Stream.of(null, "  ", ConfigurationLoader.load(FIXTURES).revision());
  }

  @ParameterizedTest
  @MethodSource("acceptedDeclarations")
  void givenNoOrTheSameDeclaredRevision_whenDeclared_thenTheComputedOneStands(String declared) {
    // Arrange
    Configuration loaded = ConfigurationLoader.load(FIXTURES);

    // Act
    Configuration same = loaded.declaredAs(declared);

    // Assert
    assertThat(same.revision()).isEqualTo(loaded.revision());
  }

  @Test
  void givenDeclaredRevisionDiffers_whenDeclared_thenRefusedNamingBoth() {
    // Arrange: the pod's env says one revision, the mounted files hash to another
    Configuration loaded = ConfigurationLoader.load(FIXTURES);

    // Act / Assert
    assertThatThrownBy(() -> loaded.declaredAs("rel-42"))
        .isInstanceOfSatisfying(
            ConfigurationException.class,
            e ->
                assertThat(e.problems())
                    .singleElement()
                    .satisfies(p -> assertThat(p).contains("rel-42").contains(loaded.revision())));
  }
}
