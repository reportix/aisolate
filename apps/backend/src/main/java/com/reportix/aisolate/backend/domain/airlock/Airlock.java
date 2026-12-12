package com.reportix.aisolate.backend.domain.airlock;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * One airlock as the AIsolate UI shows it: who may ask it besides its space's roles (its own roles,
 * the clients they may call from, and the machine clients it admits without an e-mail), the clients
 * that may call its versions' tools through their door, the LLMs and data sources its versions see
 * beside the space's and the global ones, the outside tool servers its connectors take their tools
 * from, whether it keeps conversations, what it lends to other airlocks, how many versions it has,
 * and the form the UI edits. The airlock runs nothing itself; each of its versions does, on its own
 * endpoint. {@code revision} counts its saves.
 *
 * <p>The {@code form} holds the name, description, roles, callers, clients, tool callers, LLMs,
 * data sources, tool servers, conversations setting and lending block once; the record answers them
 * from there ({@link #name()} and the like; the id stays a record component beside {@code
 * form.id()}) and the JSON repeats them at the top level beside {@code form}, as the AIsolate UI
 * reads them, in the order the UI has always had, the tool callers after the clients, the tool
 * servers after the data sources and the lending after the conversations.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonPropertyOrder({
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
  "form"
})
public record Airlock(
    String id,
    String spaceId,
    int revision,
    int versions,
    String createdBy,
    String createdByName,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt,
    AirlockFormDTO form) {

  /** How messages and logs name it: {@code hr-space/hr-contracts}. */
  public String label() {
    return spaceId + "/" + id;
  }

  @JsonProperty
  public String name() {
    return form.name();
  }

  @JsonProperty
  public String description() {
    return form.description();
  }

  @JsonProperty
  public List<String> roles() {
    return form.roles();
  }

  @JsonProperty
  public List<String> callers() {
    return form.callers();
  }

  @JsonProperty
  public List<String> clients() {
    return form.clients();
  }

  /** Who may call its versions' tools through their door: never null, empty for none. */
  @JsonProperty
  public List<String> toolCallers() {
    return form.toolCallers();
  }

  @JsonProperty
  public List<LlmFormDTO> llms() {
    return form.llms();
  }

  @JsonProperty
  public List<DataSourceFormDTO> dataSources() {
    return form.dataSources();
  }

  /**
   * The outside tool servers its connectors take their tools from: never null, empty for none. Each
   * names its Secret and never carries the secret ({@link ToolServerFormDTO}).
   */
  @JsonProperty
  public List<ToolServerFormDTO> toolServers() {
    return form.toolServers();
  }

  /** Whether it keeps conversations, and for how long: never null, {@code OFF} unless said. */
  @JsonProperty
  public ConversationsFormDTO conversations() {
    return form.conversations();
  }

  /**
   * The tools of one of its versions it lends to other airlocks; null when it has no block. A block
   * with no entry ({@code {version, to: []}}) is not null, and lends nothing all the same.
   */
  @JsonProperty
  public LendingFormDTO lending() {
    return form.lending();
  }
}
