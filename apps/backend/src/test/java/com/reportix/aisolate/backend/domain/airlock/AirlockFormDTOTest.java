package com.reportix.aisolate.backend.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.space.SpaceFormDTO;
import com.reportix.aisolate.config.LendingRules;
import com.reportix.aisolate.config.Names;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class AirlockFormDTOTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Every section filled in, one data source with its credentials. */
  private static final String VALID =
      """
      {"id":"hr-assistant","name":"HR assistant","description":"The HR assistant.",
       "roles":["employee"],"callers":["*"],"clients":["acme-batch"],
       "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434",
                "model":"granite4.1:8b"}],
       "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/acme_hr",
                        "username":"reader","password":"s3cret"}]}
      """;

  private static AirlockFormDTO form(String json) {
    return JSON.readValue(json, AirlockFormDTO.class);
  }

  /** {@link #VALID} with one field set to a value, or removed when the value is null. */
  private static AirlockFormDTO with(String field, String value) {
    ObjectNode node = (ObjectNode) JSON.readTree(VALID);
    if (value == null) {
      node.remove(field);
    } else if (value.startsWith("[")) {
      node.set(field, JSON.readTree(value));
    } else {
      node.put(field, value);
    }
    return JSON.treeToValue(node, AirlockFormDTO.class);
  }

  private static AirlockFormDTO form(String id, String name, String description) {
    return form(id, name, description, List.of("employee"), List.of("*"));
  }

  private static AirlockFormDTO form(
      String id, String name, String description, List<String> roles, List<String> callers) {
    return new AirlockFormDTO(
        id, name, description, roles, callers, null, null, null, null, null, null, null);
  }

  private static AirlockFormDTO withClients(List<String> clients) {
    return new AirlockFormDTO(
        "hr-app-1",
        "HR app 1",
        null,
        List.of(),
        List.of("*"),
        clients,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  @Test
  void givenValidForm_whenSerialised_thenNoErrorsAndNoCredentialLeaves() {
    // Arrange
    AirlockFormDTO form = form(VALID);

    // Act
    List<String> errors = form.validate();
    JsonNode written = JSON.valueToTree(form);

    // Assert: snake_case throughout; the credentials are write-only
    assertThat(errors).isEmpty();
    assertThat(written.path("roles").valueStream().map(JsonNode::asString))
        .containsExactly("employee");
    assertThat(written.path("data_sources").path(0).path("secret_ref").asString()).isEmpty();
    assertThat(written.toString().contains("s3cret")).as("the password written").isFalse();
    assertThat(written.toString().contains("reader")).as("the username written").isFalse();
    assertThat(written.toString().contains("username")).as("username written").isFalse();
    assertThat(written.toString().contains("password")).as("password written").isFalse();
    assertThat(form.toString().contains("s3cret")).as("the password printed").isFalse();
    assertThat(form.toString().contains("reader")).as("the username printed").isFalse();
  }

  @Test
  void givenBadSlugAndBrokenRows_whenValidate_thenTheRowErrorsComeBackPrefixed() {
    // Arrange
    AirlockFormDTO form =
        new AirlockFormDTO(
            "HR App!",
            "",
            null,
            List.of("employee"),
            List.of("*"),
            null,
            null,
            List.of(
                new LlmFormDTO(
                    "granite",
                    "mistral",
                    "http://ollama:11434",
                    "granite4.1:8b",
                    null,
                    null,
                    null,
                    null)),
            List.of(
                new DataSourceFormDTO("acme_hr", "jdbc:postgresql://db/hr", null, "reader", null)),
            null,
            null,
            null);

    // Act
    List<String> errors = form.validate();

    // Assert: the form's own error, then one error each from the row validators, prefixed with
    // their place; what the rows say is the row tests'
    assertThat(errors)
        .satisfiesExactly(
            id ->
                assertThat(id)
                    .isEqualTo(
                        "id: use 2 to 41 lowercase letters, digits or hyphens, starting with a"
                            + " letter and not ending with a hyphen"),
            llm -> assertThat(llm).startsWith("llms[0]."),
            dataSource -> assertThat(dataSource).startsWith("data_sources[0]."));
  }

  static Stream<Arguments> givenMalformedRolesOrCallers_whenValidate_thenExactlyItsError() {
    return Stream.of(
        arguments(List.of("employee", " "), List.of("*"), "roles: must not contain a blank role"),
        arguments(List.of("employee", "employee"), List.of("*"), "roles: lists employee twice"),
        // Among the roles a * admits no one; read as everyone it would widen access.
        arguments(
            List.of("*"),
            List.of("*"),
            "roles: * is no role: list each role; only callers take * for any"),
        arguments(
            List.of("employee"),
            List.of("acme-chat", ""),
            "callers: must not contain a blank client"),
        arguments(
            List.of("employee"),
            List.of("acme-chat", "acme-chat"),
            "callers: lists acme-chat twice"),
        // A role is matched exactly, so padding is refused, never stripped into another role
        arguments(List.of(" employee"), List.of("*"), "roles: \" employee\" has a space in it"),
        arguments(List.of("hr staff"), List.of("*"), "roles: \"hr staff\" has a space in it"),
        arguments(
            List.of("employee"), List.of("acme chat"), "callers: \"acme chat\" has a space in it"));
  }

  @ParameterizedTest
  @MethodSource
  void givenMalformedRolesOrCallers_whenValidate_thenExactlyItsError(
      List<String> roles, List<String> callers, String expected) {
    // Arrange: the loader refuses each of them in the documents
    AirlockFormDTO form = form("hr-app-1", "HR app 1", null, roles, callers);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly(expected);
  }

  static Stream<Arguments> givenMalformedClients_whenValidate_thenExactlyItsError() {
    return Stream.of(
        arguments(List.of("acme-batch", " "), "clients: must not contain a blank client id"),
        arguments(List.of("acme batch"), "clients: \"acme batch\" has a space in it"),
        arguments(List.of("acme-batch", "acme-batch"), "clients: lists acme-batch twice"),
        // Matched exactly: read as any client, a * would admit every token without an e-mail.
        arguments(List.of("*"), "clients: * is no wildcard: list each client id"));
  }

  @ParameterizedTest
  @MethodSource
  void givenMalformedClients_whenValidate_thenExactlyItsError(
      List<String> clients, String expected) {
    // Arrange
    AirlockFormDTO form = withClients(clients);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly(expected);
  }

  static Stream<Arguments> givenNoOrPaddedClients_whenFormRead_thenStrippedAndValid() {
    // None: a form saved before machine clients, or one that names none.
    return Stream.of(
        arguments(null, List.of()), arguments(List.of(" acme-batch\t"), List.of("acme-batch")));
  }

  @ParameterizedTest
  @MethodSource
  void givenNoOrPaddedClients_whenFormRead_thenStrippedAndValid(
      List<String> clients, List<String> expected) {
    // Arrange
    AirlockFormDTO form = withClients(clients);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).isEmpty();
    assertThat(form.clients()).isEqualTo(expected);
  }

  static Stream<Arguments> givenMalformedToolCallers_whenValidate_thenTheLoadersWordsOnTheField() {
    return Stream.of(
        arguments("[\"hr-agent\", \" \"]", "tool_callers: must not contain a blank client id"),
        arguments("[\"hr agent\"]", "tool_callers: \"hr agent\" has a space in it"),
        arguments("[\"hr-agent\", \"hr-agent\"]", "tool_callers: lists hr-agent twice"),
        // Matched exactly: read as any client, a * would open the tools to clients nobody named.
        arguments("[\"*\"]", "tool_callers: * is no wildcard: list each client id"));
  }

  @ParameterizedTest
  @MethodSource
  void givenMalformedToolCallers_whenValidate_thenTheLoadersWordsOnTheField(
      String toolCallers, String expected) {
    // Arrange: the list as the AIsolate UI sends it
    AirlockFormDTO form = with("tool_callers", toolCallers);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly(expected);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {"|[]", "[\" hr-agent\\t\"]|[\"hr-agent\"]", "[]|[]"})
  void givenNoOrPaddedToolCallers_whenFormRead_thenStrippedValidAndWrittenBack(
      String sent, String expected) {
    // Arrange: none is a form saved before the door, or one that opens it to nobody
    AirlockFormDTO form = with("tool_callers", sent);

    // Act
    List<String> errors = form.validate();
    JsonNode written = JSON.valueToTree(form);

    // Assert: always a list on the wire, so the AIsolate UI reads one either way
    assertThat(errors).isEmpty();
    assertThat(written.path("tool_callers")).isEqualTo(JSON.readTree(expected));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void givenAFormWithoutConversations_whenRead_thenItKeepsNone(boolean writtenNull) {
    // Arrange: a definition stored before the setting has no such key; a client may send a null
    ObjectNode stored = (ObjectNode) JSON.readTree(VALID);
    if (writtenNull) {
      stored.putNull("conversations");
    }

    // Act
    AirlockFormDTO form = JSON.treeToValue(stored, AirlockFormDTO.class);

    // Assert: off unless said, so no stored airlock starts keeping with the upgrade
    assertThat(form.conversations()).isEqualTo(ConversationsFormDTO.OFF);
    assertThat(form.conversations().keep()).isFalse();
  }

  @ParameterizedTest
  @CsvSource({
    "true, 0, true",
    "true, -5, true",
    "false, 0, true",
    "true, 1, false",
    "true, , false"
  })
  void givenRetentionDaysBelowOne_whenValidated_thenRefused(
      boolean keep, Integer retentionDays, boolean refused) {
    // Arrange: kept or not, the days reach the airlock's document, where the loader refuses them
    AirlockFormDTO form =
        form(VALID).withConversations(new ConversationsFormDTO(keep, retentionDays));

    // Act
    List<String> errors = form.validate();

    // Assert: one day is the least, and none is the install's
    assertThat(errors)
        .isEqualTo(refused ? List.of("conversations.retention_days: at least 1") : List.of());
  }

  static Stream<Arguments> givenALendingBlock_whenValidated_thenTheLoadersRulesInTheFormsWords() {
    String entry =
        "{\"space\":\"planning\",\"airlock\":\"workforce-cost\",\"tools\":[\"read_records\"]}";
    return Stream.of(
        arguments(
            named("a missing version with entries", "{\"to\":[" + entry + "]}"),
            "lending.version is required"),
        arguments(
            named(
                "a lending to itself",
                "{\"version\":\"v1\",\"to\":[{\"space\":\"hr-acme\",\"airlock\":\"hr-assistant\","
                    + "\"tools\":[\"read_records\"]}]}"),
            "lending.to[0].airlock hr-assistant is this airlock: an airlock cannot lend to itself"),
        // In two spaces still: what an airlock is lent must not depend on which entry is read
        arguments(
            named(
                "an airlock twice",
                "{\"version\":\"v1\",\"to\":["
                    + entry
                    + ",{\"space\":\"sales\",\"airlock\":\"workforce-cost\","
                    + "\"tools\":[\"read_records\"]}]}"),
            "lending.to lists workforce-cost twice"),
        arguments(
            named(
                "a borrowed tool",
                "{\"version\":\"v1\",\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
                    + "\"tools\":[\"budget/read_budget\"]}]}"),
            "lending.to[0].tools budget/read_budget is a borrowed tool: no tool is lent onward"),
        arguments(
            named(
                "*",
                "{\"version\":\"v1\",\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
                    + "\"tools\":[\"*\"]}]}"),
            "lending.to[0].tools * is no wildcard: list each tool"),
        arguments(
            named(
                "an entry without tools",
                "{\"version\":\"v1\",\"to\":[{\"space\":\"planning\","
                    + "\"airlock\":\"workforce-cost\"}]}"),
            "lending.to[0].tools needs at least one tool"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenALendingBlock_whenValidated_thenTheLoadersRulesInTheFormsWords(
      String block, String expected) {
    // Arrange: the block as the AIsolate UI sends it, on the airlock hr-assistant
    ObjectNode node = (ObjectNode) JSON.readTree(VALID);
    node.set("lending", JSON.readTree(block));
    AirlockFormDTO form = JSON.treeToValue(node, AirlockFormDTO.class);

    // Act
    List<String> errors = form.validate();

    // Assert: the loader's own sentences, so the AIsolate UI and the pods refuse one block alike
    assertThat(errors).containsExactly(expected);
    assertThat(errors)
        .containsExactlyElementsOf(LendingRules.problems(form.id(), form.lending().toDocument()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void givenNoLending_whenRead_thenNull(boolean writtenNull) {
    // Arrange: a definition stored before the block has no such key; a client may send a null
    ObjectNode stored = (ObjectNode) JSON.readTree(VALID);
    if (writtenNull) {
      stored.putNull("lending");
    }

    // Act
    AirlockFormDTO form = JSON.treeToValue(stored, AirlockFormDTO.class);

    // Assert: it lends nothing, and nothing of the block is refused
    assertThat(form.lending()).isNull();
    assertThat(form.validate()).isEmpty();
  }

  /** A tool server's row, its secret typed, so the loader's sentences alone are left. */
  private static String toolServer(String url, String audience) {
    return "{\"id\":\"archive\",\"url\":\""
        + url
        + "\",\"audience\":\""
        + audience
        + "\",\"client_secret\":\"s3cret-Value-7\"}";
  }

  static Stream<Arguments> givenToolServersWrittenWrong_whenValidated_thenTheLoadersSentences() {
    String archive = toolServer("https://archive.internal.example/mcp", "archive-api");
    return Stream.of(
        arguments(
            named(
                "plain http outside the cluster",
                "[" + toolServer("http://archive.internal.example/mcp", "archive-api") + "]"),
            List.of("toolServers[0].url must be https, or http for a service inside the cluster")),
        arguments(
            named(
                "a blank audience",
                "[" + toolServer("https://archive.internal.example/mcp", "  ") + "]"),
            List.of("toolServers[0].audience is required")),
        arguments(
            named("an id twice", "[" + archive + "," + archive + "]"),
            List.of("toolServers[1].id archive is listed twice")),
        // The address can carry a password: the sentence names the field, never what it holds
        arguments(
            named(
                "a user in the address",
                "["
                    + toolServer("https://u:p4ss@archive.internal.example/mcp", "archive-api")
                    + "]"),
            List.of("toolServers[0].url must hold no user, no query and no fragment")),
        arguments(
            named(
                "plain http to a service inside the cluster",
                "[" + toolServer("http://archive.records.svc:8080/mcp", "archive-api") + "]"),
            List.of()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenToolServersWrittenWrong_whenValidated_thenTheLoadersSentences(
      String toolServers, List<String> expected) {
    // Arrange: the list as the AIsolate UI sends it
    ObjectNode node = (ObjectNode) JSON.readTree(VALID);
    node.set("tool_servers", JSON.readTree(toolServers));
    AirlockFormDTO form = JSON.treeToValue(node, AirlockFormDTO.class);

    // Act
    List<String> errors = form.validate();

    // Assert: the loader's own sentences, without its "spec.", so the AIsolate UI and the pods
    // refuse one list alike; none holds the address's password or the typed secret
    assertThat(errors).containsExactlyElementsOf(expected);
    assertThat(errors)
        .noneMatch(error -> error.contains("p4ss") || error.contains("s3cret-Value-7"));
  }

  @Test
  void givenAToolServerWithNeitherSecretNorSecretName_whenValidated_thenItsSecretIsRequired() {
    // Arrange: a new tool server, its secret not typed
    ObjectNode node = (ObjectNode) JSON.readTree(VALID);
    node.set(
        "tool_servers",
        JSON.readTree(
            "[{\"id\":\"archive\",\"url\":\"https://archive.internal.example/mcp\","
                + "\"audience\":\"archive-api\"}]"));
    AirlockFormDTO form = JSON.treeToValue(node, AirlockFormDTO.class);

    // Act
    List<String> errors = form.validate();

    // Assert: in the API's words, as a data source's password is asked for
    assertThat(errors).containsExactly("tool_servers[0].client_secret: required");
  }

  @Test
  void givenLongNameInALongSpace_whenWithIdFromName_thenCutSoItsObjectsStillFit() {
    // Arrange: 22 characters of space leave 26 for the airlock, its v1 still fitting
    AirlockFormDTO form = form(null, "Acme HR assistant for employees in Europe", null);

    // Act
    String id = form.withIdFromName("acme-financial-holding", taken -> false).id();

    // Assert
    assertThat(id).isEqualTo("acme-hr-assistant-for-empl");
    assertThat(Names.clusterNameProblem("acme-financial-holding", id, "v1")).isNull();
    assertThat(Names.clusterNameProblem("acme-financial-holding", id + "o", "v1")).isNotNull();
  }

  @Test
  void givenRolesAndCallers_whenWithDefaultCallers_thenKept() {
    // Arrange
    AirlockFormDTO form = form("hr-app-1", "HR app 1", null, List.of("ceo"), List.of("hr-chat"));

    // Act
    AirlockFormDTO defaulted = form.withDefaultCallers();

    // Assert
    assertThat(defaulted).isEqualTo(form);
  }

  @Test
  void givenNoCallers_whenWithDefaultCallers_thenAnyCallerAndNothingElseChanged() {
    // Arrange: the form lists roles but says nothing of which clients may ask
    AirlockFormDTO form = form("open-app", "Open app", null, List.of("ceo"), List.of());

    // Act
    AirlockFormDTO defaulted = form.withDefaultCallers();

    // Assert
    assertThat(defaulted.callers()).containsExactly("*");
    assertThat(defaulted).isEqualTo(form.withCallers(List.of("*")));
  }

  @ParameterizedTest
  @CsvSource({
    "'  Payroll (v2)!  ', payroll-v2",
    "2026 payroll, airlock-2026-payroll",
    "HR, hr",
    "X, airlock-x",
    "Ü, airlock",
    "Payroll and compensation tools for Acme Financial Group,"
        + " payroll-and-compensation-tools-for-acme-f"
  })
  void givenName_whenIdFrom_thenAValidSlugOfIt(String name, String expected) {
    // Arrange / Act
    String id = AirlockFormDTO.deriveId(name, "airlock", AirlockFormDTO.MAX_ID, taken -> false);

    // Assert
    assertThat(id).isEqualTo(expected).matches(Names.SLUG);
  }

  @ParameterizedTest
  @CsvSource({"New, new-2", "  new!, new-2", "New space, new-space"})
  void givenNameNew_whenIdFrom_thenStepsPastTheCreatePagesPath(String name, String expected) {
    // Arrange: /spaces/new and /airlocks/new are the UI's create pages

    // Act
    String id = AirlockFormDTO.deriveId(name, "airlock", AirlockFormDTO.MAX_ID, taken -> false);

    // Assert
    assertThat(id).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({
    "HR tools, hr-tools-3",
    "Payroll and compensation tools for Acme Financial Group,"
        + " payroll-and-compensation-tools-for-acme-2"
  })
  void givenTakenIds_whenIdFrom_thenTheFirstFreeSuffix(String name, String expected) {
    // Arrange
    Set<String> taken =
        Set.of("hr-tools", "hr-tools-2", "payroll-and-compensation-tools-for-acme-f");

    // Act
    String id = AirlockFormDTO.deriveId(name, "airlock", AirlockFormDTO.MAX_ID, taken::contains);

    // Assert
    assertThat(id).isEqualTo(expected).matches(Names.SLUG);
  }

  @ParameterizedTest
  @CsvSource({"hr-app-1, HR app", "'', ' '"})
  void givenIdOrBlankName_whenWithIdFromName_thenUnchanged(String id, String name) {
    // Arrange
    AirlockFormDTO form = form(id.isEmpty() ? null : id, name, null);

    // Act / Assert
    assertThat(form.withIdFromName("hr-acme", taken -> true)).isSameAs(form);
  }

  @ParameterizedTest
  @CsvSource({
    "space, Acme Financial Group, Acme Financial Group",
    "space, '', acme",
    "space, '  ', acme",
    "airlock, HR, HR",
    "airlock, '', hr",
    "airlock, '  ', hr"
  })
  void givenLabelOrNone_whenFormRead_thenValidAndNamedByItOrTheId(
      String kind, String label, String expected) {
    // Arrange / Act
    String name;
    List<String> errors;
    if (kind.equals("space")) {
      // The same rule on create and on update: both read the form.
      SpaceFormDTO space = new SpaceFormDTO("acme", label, null, null, null, null, null, null);
      name = space.name();
      errors = space.validate();
    } else {
      AirlockFormDTO airlock = form("hr", label, null);
      name = airlock.name();
      errors = airlock.validate();
    }

    // Assert
    assertThat(errors).isEmpty();
    assertThat(name).isEqualTo(expected);
  }
}
