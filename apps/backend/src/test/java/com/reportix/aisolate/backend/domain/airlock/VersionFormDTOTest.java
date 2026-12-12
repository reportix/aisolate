package com.reportix.aisolate.backend.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.space.Space;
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
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class VersionFormDTOTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Every section filled in, one model of its own. */
  private static final String VALID =
      """
      {"version":"v1","description":"First version.",
       "context_preparators":["HrDocumentsContextPreparator"],
       "memory_handlers":["SessionMemory"],
       "llm":"granite","prompt":"You are the HR assistant.","tools":["read_records"],
       "verifiers":["SalaryVerifier"],
       "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434",
                "model":"granite4.1:8b"}]}
      """;

  private static VersionFormDTO form(String json) {
    return JSON.readValue(json, VersionFormDTO.class);
  }

  /** {@link #VALID} with one field set to a value, or removed when the value is null. */
  private static VersionFormDTO with(String field, String value) {
    ObjectNode node = (ObjectNode) JSON.readTree(VALID);
    if (value == null) {
      node.remove(field);
    } else if (value.startsWith("[")) {
      node.set(field, JSON.readTree(value));
    } else {
      node.put(field, value);
    }
    return JSON.treeToValue(node, VersionFormDTO.class);
  }

  private static AirlockVersionRepository.Row row(String definition) {
    return new AirlockVersionRepository.Row(
        "hr-assistant",
        "hr-acme",
        "v1",
        "First version.",
        1,
        "jasmine",
        null,
        null,
        null,
        JSON.readTree(definition),
        null,
        false,
        null);
  }

  @Test
  void givenValidForm_whenStored_thenNoErrorsAndTheDefinitionHoldsTheFormWithoutItsColumns() {
    // Arrange
    VersionFormDTO form = form(VALID);

    // Act
    List<String> errors = form.validate();
    String definition = form.toDefinitionJson(JSON);

    // Assert: snake_case throughout; name and description have their own columns
    assertThat(errors).isEmpty();
    JsonNode stored = JSON.readTree(definition);
    assertThat(stored.has("version") || stored.has("description")).isFalse();
    assertThat(stored.path("llm").asString()).isEqualTo("granite");
    assertThat(stored.path("llms").path(0).path("url").asString()).isEqualTo("http://ollama:11434");
    assertThat(stored.path("llms").path(0).path("secret_ref").asString()).isEmpty();
    assertThat(stored.path("context_preparators").valueStream().map(JsonNode::asString))
        .containsExactly("HrDocumentsContextPreparator");
    assertThat(stored.path("memory_handlers").valueStream().map(JsonNode::asString))
        .containsExactly("SessionMemory");
    assertThat(stored.path("verifiers").valueStream().map(JsonNode::asString))
        .containsExactly("SalaryVerifier");
    assertThat(stored.has("data_sources")).isFalse();
    assertThat(VersionFormDTO.from(row(definition), JSON)).isEqualTo(form);
    // A chat version: null on the wire, and no key in what is stored, as before gateways
    assertThat(stored.has("gateway")).isFalse();
    assertThat(JSON.valueToTree(form).get("gateway").isNull()).isTrue();
    assertThat(form.isGateway()).isFalse();
    // Nor a connector's: null on the wire, no key stored
    assertThat(stored.has("connector")).isFalse();
    assertThat(JSON.valueToTree(form).get("connector").isNull()).isTrue();
  }

  /** A gateway as the AIsolate UI's form sends it: its models and the clients that name people. */
  private static final String GATEWAY =
      """
      {"version":"models","description":"The models our systems call.",
       "gateway":{"models":["granite","nova"],"on_behalf_of":["reporting"]}}
      """;

  /** {@link #GATEWAY} with one field set to a JSON value, or removed when the value is null. */
  private static VersionFormDTO gatewayWith(String pointer, String value) {
    ObjectNode node = (ObjectNode) JSON.readTree(GATEWAY);
    ObjectNode parent = (ObjectNode) node.at(pointer.substring(0, pointer.lastIndexOf('/')));
    String field = pointer.substring(pointer.lastIndexOf('/') + 1);
    if (value == null) {
      parent.remove(field);
    } else {
      parent.set(field, JSON.readTree(value));
    }
    return JSON.treeToValue(node, VersionFormDTO.class);
  }

  @Test
  void givenGateway_whenStoredAndReadBack_thenItsBlockOnTheWireAndTheFormItWasSavedAs() {
    // Arrange
    VersionFormDTO form = form(GATEWAY);

    // Act
    List<String> errors = form.validate();
    String definition = form.toDefinitionJson(JSON);
    JsonNode wire = JSON.valueToTree(form);

    // Assert: snake_case, as every field of the form
    assertThat(errors).isEmpty();
    assertThat(form.isGateway()).isTrue();
    assertThat(wire.path("gateway").path("models").valueStream().map(JsonNode::asString))
        .containsExactly("granite", "nova");
    assertThat(wire.path("gateway").path("on_behalf_of").valueStream().map(JsonNode::asString))
        .containsExactly("reporting");
    assertThat(JSON.readTree(definition).path("gateway")).isEqualTo(wire.path("gateway"));
    // The name and the description are the row's own columns
    assertThat(VersionFormDTO.from(row(definition), JSON))
        .isEqualTo(form.withVersion("v1").withDescription("First version."));
  }

  @Test
  void givenGatewayWithoutPrompt_whenWithDefaultPrompt_thenItStaysWithoutOne() {
    // Arrange: a gateway sends the callers' own messages, so no prompt is told the model
    VersionFormDTO form = form(GATEWAY);

    // Act
    VersionFormDTO saved = form.withDefaultPrompt();

    // Assert
    assertThat(saved).isSameAs(form);
    assertThat(saved.prompt()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "/llm|\"granite\"|llm: a gateway names no model that answers; it offers gateway.models",
        "/prompt|\"Answer.\"|prompt: a gateway tells the model nothing; its callers send their own"
            + " messages",
        "/tools|[\"read_records\"]|tools: a gateway runs no tool; its callers send their own",
        "/context_preparators|[\"HandbookPreparator\"]|context_preparators: a gateway runs no"
            + " handler; it relays what its callers send and what the model answers",
        "/memory_handlers|[\"SessionMemory\"]|memory_handlers: a gateway runs no handler; it relays"
            + " what its callers send and what the model answers",
        "/verifiers|[\"SalaryVerifier\"]|verifiers: a gateway runs no handler; it relays what its"
            + " callers send and what the model answers"
      })
  void givenGatewayWithAFieldOfAChatVersion_whenValidate_thenExactlyItsOneLine(
      String pointer, String value, String expected) {
    // Arrange: a version is a chat version or a gateway
    VersionFormDTO form = gatewayWith(pointer, value);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly(expected);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      nullValues = "NULL",
      value = {
        "/gateway/models|[]|gateway.models: name at least one model of the catalogue",
        "/gateway/models|NULL|gateway.models: name at least one model of the catalogue",
        "/gateway/models|[\"granite\",\"granite\"]|gateway.models: lists granite twice",
        "/gateway/models|[\" \"]|gateway.models: must not contain a blank model id",
        // The airlock's machine clients' rule: matched exactly, so no wildcard
        "/gateway/on_behalf_of|[\"*\"]|gateway.on_behalf_of: * is no wildcard: list each client id",
        "/gateway/on_behalf_of|[\"reporting\",\"reporting\"]|gateway.on_behalf_of: lists reporting"
            + " twice",
        "/gateway/on_behalf_of|[\"\"]|gateway.on_behalf_of: must not contain a blank client id"
      })
  void givenBrokenGatewayBlock_whenValidate_thenExactlyItsError(
      String pointer, String value, String expected) {
    // Arrange
    VersionFormDTO form = gatewayWith(pointer, value);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly(expected);
  }

  @Test
  void givenGatewayWithoutClients_whenValidate_thenNoneMayNameAPersonAndNothingIsRefused() {
    // Arrange
    VersionFormDTO form = gatewayWith("/gateway/on_behalf_of", null);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).isEmpty();
    assertThat(form.gateway().onBehalfOf()).isEmpty();
  }

  /** A connector as the AIsolate UI's form sends it: its tool server, and the tools it offers. */
  private static final String CONNECTOR =
      """
      {"version":"v1","description":"The council's minutes.",
       "connector":{"tool_server":" archive "},"tools":["search_minutes","read_minute"]}
      """;

  /** {@link #CONNECTOR} with one field set to a JSON value. */
  private static VersionFormDTO connectorWith(String field, String value) {
    ObjectNode node = (ObjectNode) JSON.readTree(CONNECTOR);
    node.set(field, JSON.readTree(value));
    return JSON.treeToValue(node, VersionFormDTO.class);
  }

  @Test
  void givenAConnector_whenStoredAndReadBack_thenItsBlockOnTheWireAndTheFormItWasSavedAs() {
    // Arrange
    VersionFormDTO form = form(CONNECTOR);

    // Act
    List<String> errors = form.validate();
    String definition = form.toDefinitionJson(JSON);
    JsonNode wire = JSON.valueToTree(form);

    // Assert: snake_case and stripped, as every text of a form
    assertThat(errors).isEmpty();
    assertThat(wire.path("connector")).isEqualTo(JSON.readTree("{\"tool_server\":\"archive\"}"));
    assertThat(JSON.readTree(definition).path("connector")).isEqualTo(wire.path("connector"));
    assertThat(JSON.readTree(definition).has("gateway")).isFalse();
    // The description is the row's own column
    assertThat(VersionFormDTO.from(row(definition), JSON))
        .isEqualTo(form.withDescription("First version."));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"tool_server\":null}", "{\"tool_server\":\" \"}"})
  void givenABlockNamingNoToolServer_whenRead_thenAConnectorNamingNone(String block) {
    // Arrange: ConnectorRules refuses it as required, so the form keeps it as a connector

    // Act
    VersionFormDTO form = connectorWith("connector", block);

    // Assert
    assertThat(form.isConnector()).isTrue();
    assertThat(form.connector().toolServer()).isEmpty();
  }

  static Stream<Arguments> givenAForm_whenItsKindIsAsked_thenOneOfThree() {
    return Stream.of(
        arguments(named("a chat version", VALID), "chat"),
        arguments(named("a gateway", GATEWAY), "gateway"),
        arguments(named("a connector", CONNECTOR), "connector"),
        // Both blocks: a connector alone, whose rules refuse the gateway's block by name
        arguments(
            named(
                "a connector with a gateway block",
                CONNECTOR.replace("\"tools\"", "\"gateway\":{\"models\":[\"granite\"]},\"tools\"")),
            "connector"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenAForm_whenItsKindIsAsked_thenOneOfThree(String json, String kind) {
    // Arrange
    VersionFormDTO form = form(json);

    // Act
    List<Boolean> asked = List.of(form.isChat(), form.isGateway(), form.isConnector());

    // Assert
    assertThat(asked)
        .isEqualTo(List.of(kind.equals("chat"), kind.equals("gateway"), kind.equals("connector")));
  }

  @Test
  void givenAConnectorWithoutPrompt_whenWithDefaultPrompt_thenItStaysWithoutOne() {
    // Arrange: a connector tells no model anything; it runs none
    VersionFormDTO form = form(CONNECTOR);

    // Act
    VersionFormDTO saved = form.withDefaultPrompt();

    // Assert
    assertThat(saved).isSameAs(form);
    assertThat(saved.prompt()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "version|\"\"|version: required",
        "version|\"new\"|version: new is reserved",
        "tools|[\"search_minutes\",\"search_minutes\"]|tools: lists search_minutes twice",
        "tools|[\" \"]|tools: must not contain a blank name"
      })
  void givenAConnectorBreakingANameRule_whenValidate_thenExactlyItsError(
      String field, String value, String expected) {
    // Arrange
    VersionFormDTO form = connectorWith(field, value);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly(expected);
  }

  @Test
  void givenAConnectorHoldingWhatOtherKindsHold_whenValidate_thenNoneOfTheirRules() {
    // Arrange: each field is the connector's rules' to refuse, once and by name (ConnectorRules,
    // through AirlockService), so the form's own rules for them stay silent: a blank model, a
    // malformed borrowed name, a gateway offering no model
    ObjectNode node = (ObjectNode) JSON.readTree(CONNECTOR);
    node.set("tools", JSON.readTree("[\"a/b/c\"]"));
    node.set("llms", JSON.readTree("[{\"id\":\"granite\",\"provider\":\"vllm\"}]"));
    node.set("gateway", JSON.readTree("{\"models\":[]}"));
    VersionFormDTO form = JSON.treeToValue(node, VersionFormDTO.class);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).isEmpty();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = " ")
  void givenBlankPrompt_whenWithDefaultPrompt_thenTheDefaultAndNothingElseChanges(String prompt) {
    // Arrange
    VersionFormDTO form = with("prompt", prompt);

    // Act
    VersionFormDTO saved = form.withDefaultPrompt();

    // Assert
    assertThat(saved).isEqualTo(with("prompt", VersionFormDTO.DEFAULT_PROMPT));
  }

  @Test
  void givenPrompt_whenWithDefaultPrompt_thenKept() {
    // Arrange
    VersionFormDTO form = form(VALID);

    // Act
    VersionFormDTO saved = form.withDefaultPrompt();

    // Assert
    assertThat(saved).isSameAs(form);
    assertThat(saved.prompt()).isEqualTo("You are the HR assistant.");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      nullValues = "NULL",
      value = {
        "version| |version: required",
        "version|V1!|version: 1 to 31 lowercase letters, digits or dashes, not starting or ending"
            + " with a dash",
        "version|this-name-is-longer-than-31-chars|version: 1 to 31 lowercase letters, digits or"
            + " dashes, not starting or ending with a dash",
        "version|new|version: new is reserved",
        "memory_handlers|[\"\"]|memory_handlers: must not contain a blank name",
        "verifiers|[\" \"]|verifiers: must not contain a blank name",
        "llm| |llm: name the model that answers, for example granite",
        "llms|[{\"id\":\"granite\",\"provider\":\"vllm\",\"url\":\"http://ollama:11434\","
            + "\"model\":\"m\"}]|llms[0].provider: vllm is not one of [ollama, openai, bedrock]",
        "llms|[{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\","
            + "\"model\":\" \"}]|llms[0].model: required",
        "llms|[{\"id\":\"gpt\",\"provider\":\"openai\",\"url\":\"https://api.openai.example/v1\","
            + "\"model\":\"m\",\"api_key\":\"sk\"}]|llms[0].api_key: a version's model takes no API"
            + " key; define the model on its airlock",
        // A Bedrock model needs its keys, which a version never holds: with or without them
        "llms|[{\"id\":\"claude\",\"provider\":\"bedrock\","
            + "\"url\":\"https://bedrock-runtime.eu-central-1.amazonaws.com\","
            + "\"model\":\"eu.anthropic.claude-haiku-4-5-20251001-v1:0\"}]|llms[0].provider: a"
            + " version's model takes no credential, and a Bedrock model needs its access keys;"
            + " define it on its airlock",
        "llms|[{\"id\":\"claude\",\"provider\":\"bedrock\","
            + "\"url\":\"https://bedrock-runtime.eu-central-1.amazonaws.com\","
            + "\"model\":\"eu.anthropic.claude-haiku-4-5-20251001-v1:0\",\"access_key_id\":\"AKID\",\"secret_access_key\":\"s3cret\"}]|llms[0].provider:"
            + " a version's model takes no credential, and a Bedrock model needs its access keys;"
            + " define it on its airlock",
        "llms|[{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://o:11434\","
            + "\"model\":\"m\"},{\"id\":\"granite\",\"provider\":\"ollama\","
            + "\"url\":\"http://o:11434\",\"model\":\"m\"}]|llms[1].id: granite is listed twice",
        "context_preparators|[\"HandbookPreparator\",\"HandbookPreparator\"]|context_preparators:"
            + " lists HandbookPreparator twice",
        "tools|[\"read_records\",\"read_records\"]|tools: lists read_records twice"
      })
  void givenOneBrokenField_whenValidate_thenExactlyItsError(
      String field, String value, String expected) {
    // Arrange
    VersionFormDTO form = with(field, value);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"hr-contracts/", "/read", "a/b/c"})
  void givenAMalformedBorrowedName_whenValidated_thenToldInTheLoadersWords(String name) {
    // Arrange
    VersionFormDTO form = with("tools", "[\"read_records\",\"" + name + "\"]");

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors)
        .containsExactly("tools: " + name + " is no borrowed tool: write it as <airlock>/<tool>");
  }

  private static final Llm GRANITE = new Llm("granite", "ollama", "http://ollama:11434", "g");
  private static final LlmFormDTO GRANITE_ROW = LlmFormDTO.of(GRANITE);

  private static Space space(List<LlmFormDTO> llms) {
    return new Space(
        "hr-acme",
        "HR Acme",
        "",
        List.of("jasmine@example.com"),
        List.of(),
        List.of("ceo"),
        llms,
        List.of(),
        "jasmine",
        null,
        null,
        null,
        null);
  }

  private static Airlock airlock(List<LlmFormDTO> llms) {
    return new Airlock(
        "hr-assistant",
        "hr-acme",
        1,
        0,
        "jasmine",
        null,
        null,
        null,
        new AirlockFormDTO(
            "hr-assistant",
            "HR assistant",
            "",
            List.of("employee"),
            List.of("*"),
            null,
            null,
            llms,
            List.of(),
            null,
            null,
            null));
  }

  private static GlobalDocument global(List<Llm> llms) {
    return new GlobalDocument(new Metadata("aisolate"), new GlobalDocument.Spec(llms, List.of()));
  }

  static Stream<Arguments> givenVersion_whenValidateVersion_thenExactlyItsError() {
    // One plugin reading payroll: no level defines it, and the version lists no tool.
    JarInspector.Contents payroll =
        new JarInspector.Contents(
            "sha256:ab",
            10,
            List.of(new JarInspector.Tool("export_payslips", "", "payroll-tools", "payroll", null)),
            List.of(),
            List.of(),
            "java");
    String granite = ",\"llm\":\"granite\"";
    String gemma = ",\"llm\":\"gemma\"";
    String own =
        granite
            + ",\"llms\":[{\"id\":\"granite\",\"provider\":\"ollama\","
            + "\"url\":\"http://ollama:11434\",\"model\":\"g\"}]";
    String nowhere = "llm: no model named granite in this airlock's space or globally";
    // Its main LLM on each level, or on none; ids that code names are never checked
    return Stream.of(
        arguments(
            named("granite globally", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite,
            null,
            null),
        arguments(
            named("granite on the space", global(List.of())),
            List.of(GRANITE_ROW),
            List.of(),
            granite,
            null,
            null),
        arguments(
            named("granite on the airlock", global(List.of())),
            List.of(),
            List.of(GRANITE_ROW),
            granite,
            null,
            null),
        arguments(
            named("granite on the version", global(List.of())),
            List.of(),
            List.of(),
            own,
            null,
            null),
        arguments(
            named("granite nowhere", global(List.of())),
            List.of(),
            List.of(),
            granite,
            null,
            nowhere),
        arguments(
            named("another id on every level", global(List.of(GRANITE))),
            List.of(GRANITE_ROW),
            List.of(GRANITE_ROW),
            gemma,
            null,
            "llm: no model named gemma in this airlock's space or globally"),
        arguments(
            named("a data source the code reads and nothing defines", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite,
            payroll,
            "tools: plugin payroll-tools reads data source payroll, which this airlock does not"
                + " define"),
        // A version saved in the AIsolate UI has no code: it lists nothing of it
        arguments(
            named("a tool without code", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite + ",\"tools\":[\"read_records\"]",
            null,
            "tools: read_records is not a tool of this version's code"),
        arguments(
            named("a context preparator without code", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite + ",\"context_preparators\":[\"HandbookPreparator\"]",
            null,
            "context_preparators: HandbookPreparator is not a context preparator of this"
                + " version's code"),
        arguments(
            named("a conversation memory without code", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite + ",\"memory_handlers\":[\"SessionMemory\"]",
            null,
            "memory_handlers: SessionMemory is not a conversation memory of this version's code"),
        arguments(
            named("a verifier without code", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite + ",\"verifiers\":[\"SalaryVerifier\"]",
            null,
            "verifiers: SalaryVerifier is not a verifier of this version's code"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenVersion_whenValidateVersion_thenExactlyItsError(
      GlobalDocument global,
      List<LlmFormDTO> spaceLlms,
      List<LlmFormDTO> airlockLlms,
      String fields,
      JarInspector.Contents code,
      String expected) {
    // Arrange: no level defines a data source
    VersionFormDTO form = form("{\"version\":\"v1\",\"prompt\":\"prompt\"" + fields + "}");

    // Act
    List<String> errors =
        AirlockService.validateVersion(global, space(spaceLlms), airlock(airlockLlms), form, code);

    // Assert
    assertThat(errors).isEqualTo(expected == null ? List.of() : List.of(expected));
  }

  static Stream<Arguments> givenGateway_whenValidateVersion_thenExactlyItsErrors() {
    String granite = "\"gateway\":{\"models\":[\"granite\"]}";
    String own =
        granite
            + ",\"llms\":[{\"id\":\"granite\",\"provider\":\"ollama\","
            + "\"url\":\"http://ollama:11434\",\"model\":\"g\"}]";
    JarInspector.Contents code =
        new JarInspector.Contents(
            "sha256:ab",
            10,
            List.of(new JarInspector.Tool("read_records", "", "hr-tools", null, null)),
            List.of(),
            List.of(),
            "java");
    // Each model it offers on each level, or on none, as the main model of a chat version
    return Stream.of(
        arguments(
            named("granite globally", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite,
            null,
            List.of()),
        arguments(
            named("granite on the space", global(List.of())),
            List.of(GRANITE_ROW),
            List.of(),
            granite,
            null,
            List.of()),
        arguments(
            named("granite on the airlock", global(List.of())),
            List.of(),
            List.of(GRANITE_ROW),
            granite,
            null,
            List.of()),
        arguments(
            named("granite on the gateway", global(List.of())),
            List.of(),
            List.of(),
            own,
            null,
            List.of()),
        arguments(
            named("gemma and granite, gemma nowhere", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            "\"gateway\":{\"models\":[\"gemma\",\"granite\"]}",
            null,
            List.of("gateway.models: no model named gemma in this airlock's space or globally")),
        // The form's line alone: the model it names is not looked up besides
        arguments(
            named("a model that answers, defined nowhere", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite + ",\"llm\":\"gemma\"",
            null,
            List.of("llm: a gateway names no model that answers; it offers gateway.models")),
        // The form's line alone: the tool is not looked up in code either
        arguments(
            named("a tool, without code", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite + ",\"tools\":[\"read_records\"]",
            null,
            List.of("tools: a gateway runs no tool; its callers send their own")),
        arguments(
            named("code, on the version made a gateway", global(List.of(GRANITE))),
            List.of(),
            List.of(),
            granite,
            code,
            List.of(
                "gateway: this version has code, and a gateway takes none; create the gateway as"
                    + " a version of its own")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenGateway_whenValidateVersion_thenExactlyItsErrors(
      GlobalDocument global,
      List<LlmFormDTO> spaceLlms,
      List<LlmFormDTO> airlockLlms,
      String fields,
      JarInspector.Contents code,
      List<String> expected) {
    // Arrange
    VersionFormDTO form = form("{\"version\":\"models\"," + fields + "}");

    // Act
    List<String> errors =
        AirlockService.validateVersion(global, space(spaceLlms), airlock(airlockLlms), form, code);

    // Assert
    assertThat(errors).isEqualTo(expected);
  }

  /** hr-assistant with the tool server archive, its Secret named as AIsolate names one. */
  private static Airlock archiveAirlock() {
    Airlock airlock = airlock(List.of());
    return new Airlock(
        airlock.id(),
        airlock.spaceId(),
        airlock.revision(),
        airlock.versions(),
        airlock.createdBy(),
        airlock.createdByName(),
        airlock.createdAt(),
        airlock.updatedAt(),
        airlock
            .form()
            .withToolServers(
                List.of(
                    new ToolServerFormDTO(
                        "archive",
                        "https://archive.internal.example/mcp",
                        "archive-api",
                        null,
                        "hr-acme-hr-assistant-ts-archive-k3x9pa",
                        null))));
  }

  static Stream<Arguments> givenAConnector_whenValidateVersion_thenTheConnectorsSentencesAlone() {
    JarInspector.Contents code =
        new JarInspector.Contents(
            "sha256:ab",
            10,
            List.of(new JarInspector.Tool("search_minutes", "", "minutes-tools", null, null)),
            List.of(),
            List.of(),
            "java");
    return Stream.of(
        arguments(named("its airlock's tool server", "{}"), null, List.of()),
        arguments(
            named("another id", "{\"connector\":{\"tool_server\":\"minutes\"}}"),
            null,
            List.of("connector.toolServer minutes is no tool server of this airlock")),
        // No model is resolved: the connector's line alone
        arguments(
            named("a model defined nowhere", "{\"llm\":\"gemma\"}"),
            null,
            List.of("connector: a connector has no llm")),
        arguments(
            named(
                "a gateway offering a model defined nowhere",
                "{\"gateway\":{\"models\":[\"gemma\"]}}"),
            null,
            List.of("connector: a connector has no gateway")),
        // No code is looked at: its tools are the tool server's, its handlers none
        arguments(
            named("a verifier, without code", "{\"verifiers\":[\"Check\"]}"),
            null,
            List.of("connector: a connector has no postLLM")),
        arguments(
            named("code", "{\"tools\":[\"read_minute\"]}"),
            code,
            List.of("connector: a connector has no jar")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenAConnector_whenValidateVersion_thenTheConnectorsSentencesAlone(
      String fields, JarInspector.Contents code, List<String> expected) {
    // Arrange: nothing defines gemma
    ObjectNode node = (ObjectNode) JSON.readTree(CONNECTOR);
    node.setAll((ObjectNode) JSON.readTree(fields));
    VersionFormDTO form = JSON.treeToValue(node, VersionFormDTO.class);

    // Act
    List<String> errors =
        AirlockService.validateVersion(
            global(List.of(GRANITE)), space(List.of()), archiveAirlock(), form, code);

    // Assert
    assertThat(errors).isEqualTo(expected);
  }

  @Test
  void givenVersionNamedPast63Characters_whenValidateVersion_thenRefusedOnItsField() {
    // Arrange: 22 characters of space, 26 of airlock: the longest the create allows, so a short
    // version fits and a longer one does not
    Airlock airlock =
        new Airlock(
            "acme-hr-assistant-for-empl",
            "acme-financial-holding",
            1,
            0,
            "jasmine",
            null,
            null,
            null,
            new AirlockFormDTO(
                "acme-hr-assistant-for-empl",
                "X",
                "",
                List.of(),
                List.of("*"),
                null,
                null,
                null,
                null,
                null,
                null,
                null));
    Space longSpace =
        new Space(
            "acme-financial-holding",
            "Acme",
            "",
            List.of(),
            List.of(),
            List.of(),
            List.of(GRANITE_ROW),
            List.of(),
            "andrew",
            null,
            null,
            null,
            null);

    // Act
    List<String> fits =
        AirlockService.validateVersion(
            global(List.of()), longSpace, airlock, versionNamed("v1"), null);
    List<String> tooLong =
        AirlockService.validateVersion(
            global(List.of()), longSpace, airlock, versionNamed("v10"), null);

    // Assert
    assertThat(fits).isEmpty();
    assertThat(tooLong)
        .containsExactly(
            "version: it would run as"
                + " acme-financial-holding-acme-hr-assistant-for-empl-v10-mcp-server, 64"
                + " characters; Kubernetes allows 63 (shorten the space, the airlock or the version"
                + " name)");
  }

  /** A version of that name answering with granite, as the AIsolate UI's create page sends it. */
  private static VersionFormDTO versionNamed(String version) {
    return form("{\"version\":\"" + version + "\",\"llm\":\"granite\",\"prompt\":\"p\"}");
  }

  static Stream<Arguments>
      givenToolsWithABorrowedName_whenAVersionIsValidated_thenOnlyItsOwnToolsAreCheckedAgainstTheCode() {
    JarInspector.Contents code =
        new JarInspector.Contents(
            "sha256:ab",
            10,
            List.of(new JarInspector.Tool("estimate_cost", "", "hr-tools", null, null)),
            List.of(),
            List.of(),
            "java");
    return Stream.of(
        arguments(
            named("its code's tool and a borrowed one", code),
            List.of("estimate_cost", "hr-contracts/read_headcount"),
            List.of()),
        arguments(
            named("a tool its code lacks and a borrowed one", code),
            List.of("read_all", "hr-contracts/read_headcount"),
            List.of("tools: read_all is not a tool of this version's code")),
        // The form's line alone: a name with a slash is no tool of the code, malformed or not
        arguments(
            named("its code's tool and a malformed borrowed name", code),
            List.of("estimate_cost", "a/b/c"),
            List.of("tools: a/b/c is no borrowed tool: write it as <airlock>/<tool>")),
        // The borrowed tool is the lending airlock's, so a version without code may list it
        arguments(
            named("a borrowed tool without code", null),
            List.of("hr-contracts/read_headcount"),
            List.of()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void
      givenToolsWithABorrowedName_whenAVersionIsValidated_thenOnlyItsOwnToolsAreCheckedAgainstTheCode(
          JarInspector.Contents code, List<String> tools, List<String> expected) {
    // Arrange
    VersionFormDTO form = versionNamed("v1").withTools(tools);

    // Act
    List<String> errors =
        AirlockService.validateVersion(
            global(List.of(GRANITE)), space(List.of()), airlock(List.of()), form, code);

    // Assert
    assertThat(errors).isEqualTo(expected);
  }

  @Test
  void givenLlmUrlWithACredential_whenValidate_thenTheFieldIsNamedAndTheUrlNeverEchoed() {
    // Arrange
    VersionFormDTO form =
        with(
            "llms",
            "[{\"id\":\"granite\",\"provider\":\"ollama\","
                + "\"url\":\"http://user:hunter2@ollama:11434\",\"model\":\"g\"}]");

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).singleElement().asString().startsWith("llms[0].url: carries");
    assertThat(errors.getFirst().contains("hunter2")).as("the password in the error").isFalse();
  }
}
