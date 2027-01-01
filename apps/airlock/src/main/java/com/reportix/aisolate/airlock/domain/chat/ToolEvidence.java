package com.reportix.aisolate.airlock.domain.chat;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a governed tool returns. {@code rows} go to the model only; the airlock strips them before
 * anything reaches the client and assigns the {@code ev-n} id per exchange.
 *
 * @param dataSource the data source the tool's plugin reads, as the tool server names it; null from
 *     a tool that reads none or a tool server that does not say
 * @param labels what the columns mean ({@code com.reportix.aisolate.sdk.Result.Labels}); null for a
 *     result the tool built itself
 * @param obligationsHash the fingerprint of the restrictions the tool server applied ({@code
 *     com.reportix.aisolate.sdk.Result#obligationsHash}), for the audit line alone; {@code ""} for
 *     a denied call or a result the tool built itself, null from a tool server that does not send
 *     one
 */
public record ToolEvidence(
    String entity,
    @JsonProperty("row_count") int rowCount,
    List<String> columns,
    List<Map<String, Object>> rows,
    @JsonProperty("rule_version") String ruleVersion,
    List<String> rules,
    @JsonProperty("sql_hash") String sqlHash,
    @JsonProperty("data_source") String dataSource,
    Labels labels,
    @JsonProperty("obligations_hash") String obligationsHash) {

  /** Exact decimals: 78000.00 stays 78000.00, for the model, every figure and the rows' hash. */
  private static final JsonMapper EVIDENCE =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .build();

  public ToolEvidence {
    columns = columns == null ? List.of() : columns;
    rows = rows == null ? List.of() : rows;
  }

  /**
   * A tool server's result text as evidence, the same whether the model or the door made the call.
   * A property it does not know is ignored, so a newer tool server's result still reads.
   *
   * @return null for the text {@code null}
   * @throws JacksonException the text is no evidence; its message quotes the text, which holds
   *     rows, so it is never logged nor passed on
   */
  public static ToolEvidence read(String json) {
    return EVIDENCE.readValue(json, ToolEvidence.class);
  }

  /**
   * The text holds passages, which come from a connector alone (design 6.1): an airlock's result
   * that holds them is no evidence. Read as a last-wins reader reads a member given twice, as the
   * Python airlock's dict does. Called once {@link #read} took the text, so it never meets one that
   * is no JSON.
   */
  static boolean holdsPassages(String json) {
    JsonNode passages = EVIDENCE.readTree(json).get("passages");
    return passages != null && !passages.isNull();
  }

  public record Labels(
      @JsonProperty("row_key") String rowKey,
      String subject,
      String period,
      Map<String, String> units,
      @JsonProperty("unit_columns") Map<String, String> unitColumns,
      Map<String, Integer> decimals,
      List<String> masked,
      String function,
      List<String> facts,
      List<String> groups) {

    static final Labels NONE =
        new Labels(
            null, null, null, Map.of(), Map.of(), Map.of(), List.of(), null, List.of(), List.of());

    public Labels {
      units = units == null ? Map.of() : units;
      unitColumns = unitColumns == null ? Map.of() : unitColumns;
      decimals = decimals == null ? Map.of() : decimals;
      masked = masked == null ? List.of() : masked;
      facts = facts == null ? List.of() : facts;
      groups = groups == null ? List.of() : groups;
    }
  }
}
