package com.reportix.aisolate.backend.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The airlock the API returns: its form's fields at the top level too, beside {@code form} itself,
 * which the UI reads and sends back as a save, and how many versions it has. The wire shape is the
 * contract, whichever way the record holds it.
 */
class AirlockJsonTest {

  // The application configures nothing on its mapper: the naming strategy is on the classes.
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final AirlockFormDTO FORM =
      new AirlockFormDTO(
          "hr-assistant",
          "HR assistant",
          "From the UI.",
          List.of("employee"),
          List.of("*"),
          List.of("acme-batch"),
          List.of("hr-agent"),
          List.of(
              new LlmFormDTO(
                  "granite",
                  "ollama",
                  "http://ollama:11434",
                  "granite4.1:8b",
                  null,
                  null,
                  null,
                  null)),
          List.of(
              new DataSourceFormDTO(
                  "acme_hr", "jdbc:postgresql://db:5432/hr", "hr-ds-acme-hr-a1b2c3", null, null)),
          null,
          null,
          null);

  private static final Airlock AIRLOCK =
      new Airlock(
          "hr-assistant",
          "hr-acme",
          3,
          2,
          "seed",
          "Seed User",
          OffsetDateTime.parse("2026-10-01T08:00:00Z"),
          OffsetDateTime.parse("2026-10-02T09:30:00Z"),
          FORM);

  private static Set<String> keys(JsonNode node) {
    return Set.copyOf(node.propertyNames());
  }

  @Test
  void givenAnAirlock_whenSerialised_thenTheTwelveFormFieldsStayAtTheTopLevelBesideForm() {
    // Arrange
    // Act
    JsonNode json = JSON.readTree(JSON.writeValueAsString(AIRLOCK));

    // Assert
    assertThat(json.propertyNames())
        .containsExactly(
            "id",
            "space_id",
            "name",
            "description",
            "roles",
            "callers",
            "clients",
            "tool_callers",
            "llms",
            "data_sources",
            "tool_servers",
            "conversations",
            "lending",
            "revision",
            "versions",
            "created_by",
            "created_by_name",
            "created_at",
            "updated_at",
            "form");
    JsonNode form = json.get("form");
    for (String key :
        List.of(
            "id",
            "name",
            "description",
            "roles",
            "callers",
            "clients",
            "tool_callers",
            "llms",
            "data_sources",
            "tool_servers",
            "conversations",
            "lending")) {
      assertThat(json.get(key)).as(key).isEqualTo(form.get(key));
    }
    assertThat(json.get("name").asString()).isEqualTo("HR assistant");
    assertThat(json.get("roles")).hasSize(1);
    assertThat(json.get("llms").get(0).get("id").asString()).isEqualTo("granite");
    assertThat(json.get("data_sources").get(0).get("id").asString()).isEqualTo("acme_hr");
    assertThat(json.get("versions").asInt()).isEqualTo(2);
  }

  @Test
  void givenAnAirlock_whenSerialised_thenFormCarriesAllItsFieldsForTheUiToSendBack() {
    // Arrange
    // Act
    JsonNode form = JSON.readTree(JSON.writeValueAsString(AIRLOCK)).get("form");

    // Assert: nothing of what runs, which is a version's; the lending block too, null when it lends
    // nothing, so a save sends back the block it was given
    assertThat(keys(form))
        .containsExactlyInAnyOrder(
            "id",
            "name",
            "description",
            "roles",
            "callers",
            "clients",
            "tool_callers",
            "llms",
            "data_sources",
            "conversations",
            "lending",
            "tool_servers");
    assertThat(JSON.treeToValue(form, AirlockFormDTO.class)).isEqualTo(FORM);
  }

  @Test
  void givenAnAirlock_whenWritten_thenConversationsAtTheTopAndInTheForm() {
    // Arrange: the airlock's form says nothing of conversations
    // Act
    JsonNode json = JSON.readTree(JSON.writeValueAsString(AIRLOCK));

    // Assert: an airlock that keeps none says so, both fields written, where the UI reads them
    String off = "{\"keep\":false,\"retention_days\":null}";
    assertThat(json.get("conversations")).hasToString(off);
    assertThat(json.get("form").get("conversations")).hasToString(off);
    assertThat(List.copyOf(json.propertyNames()))
        .containsSequence("data_sources", "tool_servers", "conversations", "lending", "revision");
  }

  @Test
  void givenAnAirlockThatLends_whenWritten_thenLendingAfterConversations() {
    // Arrange: v2's read_records lent to workforce-cost of planning
    LendingFormDTO lending =
        new LendingFormDTO(
            "v2",
            List.of(
                new LendingFormDTO.Borrower(
                    "planning", "workforce-cost", List.of("read_records"))));
    Airlock lends =
        new Airlock(
            AIRLOCK.id(),
            AIRLOCK.spaceId(),
            AIRLOCK.revision(),
            AIRLOCK.versions(),
            AIRLOCK.createdBy(),
            AIRLOCK.createdByName(),
            AIRLOCK.createdAt(),
            AIRLOCK.updatedAt(),
            FORM.withLending(lending));

    // Act
    JsonNode json = JSON.readTree(JSON.writeValueAsString(lends));

    // Assert: where the AIsolate UI reads it, and in the form it sends back on a save
    String written =
        "{\"version\":\"v2\",\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
            + "\"tools\":[\"read_records\"]}]}";
    assertThat(List.copyOf(json.propertyNames()))
        .containsSequence("conversations", "lending", "revision");
    assertThat(json.get("lending")).isEqualTo(JSON.readTree(written));
    assertThat(json.get("form").get("lending")).isEqualTo(JSON.readTree(written));
    assertThat(JSON.treeToValue(json.get("form"), AirlockFormDTO.class).lending())
        .isEqualTo(lending);
  }

  @Test
  void givenAnAirlockWithATypedSecret_whenAnswered_thenTheRowWithoutTheSecret() {
    // Arrange: a tool server as a save reads it, its secret typed and its Secret named
    ToolServerFormDTO archive =
        new ToolServerFormDTO(
            "archive",
            "https://archive.internal.example/mcp",
            "archive-api",
            "aisolate",
            "hr-acme-hr-assistant-ts-archive-k3x9pa",
            "s3cret-Value-7");
    Airlock withToolServer =
        new Airlock(
            AIRLOCK.id(),
            AIRLOCK.spaceId(),
            AIRLOCK.revision(),
            AIRLOCK.versions(),
            AIRLOCK.createdBy(),
            AIRLOCK.createdByName(),
            AIRLOCK.createdAt(),
            AIRLOCK.updatedAt(),
            FORM.withToolServers(List.of(archive)));

    // Act
    String answer = JSON.writeValueAsString(withToolServer);
    JsonNode json = JSON.readTree(answer);

    // Assert: the row where the AIsolate UI reads it and in the form it sends back, the secret in
    // neither: it is typed once and never shown
    JsonNode expected =
        JSON.readTree(
            """
            {"id":"archive","url":"https://archive.internal.example/mcp","audience":"archive-api",
             "client_id":"aisolate","secret_ref":"hr-acme-hr-assistant-ts-archive-k3x9pa"}
            """);
    assertThat(json.get("tool_servers")).hasSize(1);
    assertThat(json.get("tool_servers").get(0)).isEqualTo(expected);
    assertThat(json.get("form").get("tool_servers").get(0)).isEqualTo(expected);
    assertThat(answer.contains("s3cret-Value-7")).as("the client secret in the answer").isFalse();
    assertThat(answer.contains("client_secret")).as("client_secret in the answer").isFalse();
    assertThat(withToolServer.toString().contains("s3cret-Value-7"))
        .as("the client secret printed")
        .isFalse();
  }
}
