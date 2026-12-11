package com.reportix.aisolate.airlock.domain.chat.audit;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * One line of the audit trail for a call a connector served: who asked, through which borrowing
 * airlock, which of its tool server's tools, with what, and what came of it. Written by the
 * connector's own pod, once per call; a call its entry turns away is a refusal instead ({@link
 * AuditEvent#connectorRefusal}). It holds provenance, never rows or passages.
 *
 * <p>A lent call's line ({@link ToolCallLine}) with {@code tool_server}, and an entry of its own:
 * its text is its call's arguments alone, sealed as {@code tools[0].args} as any call's, and {@code
 * tool_server} follows {@code text}, which follows {@code borrower}, so {@link AuditSeal} and every
 * reader of a sealed line take it as they are. Readable on a sealed line as on a clear one, {@code
 * tool_server} is no part of the seal.
 *
 * @param borrower the airlock the call came from, as the lending entry names it
 * @param toolServer the id of the tool server the connector serves, as its airlock defines it
 * @param outcome {@code answered} when the tool server returned a result, an empty one included;
 *     {@code error} when the call failed, its word in the entry's {@code error}
 * @param tools the one call
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonPropertyOrder({"ts", "event"})
public record ConnectorCallLine(
    Instant ts,
    String traceId,
    String space,
    String airlock,
    String version,
    String revision,
    String user,
    String client,
    Borrower borrower,
    String toolServer,
    AuditEvent.Outcome outcome,
    List<Tool> tools,
    long durationMs) {

  /**
   * A connector's call: an exchange's entry, field for field and in its order, with {@code
   * passages} after {@code rows}, and {@code truncated} and {@code description_hash} after {@code
   * rows_hash}. Every key is always written (Decision 16): {@code rule_version}, {@code rules},
   * {@code obligations_hash} and {@code sql_hash} null, since no rule of AIsolate's applied to an
   * outside server's answer.
   *
   * @param args the arguments sent to the tool server, a failed call's included; null when the call
   *     was never sent (the exchange or the list failed): AIsolate cannot know what an outside
   *     server ran, only what it was asked
   * @param dataSource the tool server's id, a failed call's too
   * @param rows the number of rows returned to the borrower; null for passages and a failed call
   * @param passages the number of passages returned to the borrower; null for rows and a failed
   *     call
   * @param rowsHash {@link com.reportix.aisolate.airlock.domain.chat.RowsHash#of} what was returned
   *     to the borrower, passages as {@code {"text": <passage>}} in order (Decision 17); null for a
   *     failed call
   * @param truncated whether the answer was cut to the bounds; null for a failed call
   * @param descriptionHash the SHA-256 of the tool as the server listed it for this call (Decision
   *     17); null when the call failed before the list
   * @param error null when the call returned a result; else its {@link ConnectorError#json} word
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Tool(
      String name,
      Map<String, Object> args,
      String dataSource,
      Integer rows,
      Integer passages,
      String ruleVersion,
      List<String> rules,
      String obligationsHash,
      String sqlHash,
      String rowsHash,
      Boolean truncated,
      String descriptionHash,
      String error) {

    /** A call the tool server answered with rows. */
    public static Tool rows(
        String name,
        Map<String, Object> args,
        String toolServer,
        int rows,
        String rowsHash,
        boolean truncated,
        String descriptionHash) {
      return new Tool(
          name,
          args,
          toolServer,
          rows,
          null,
          null,
          null,
          null,
          null,
          rowsHash,
          truncated,
          descriptionHash,
          null);
    }

    /** A call the tool server answered with passages. */
    public static Tool passages(
        String name,
        Map<String, Object> args,
        String toolServer,
        int passages,
        String rowsHash,
        boolean truncated,
        String descriptionHash) {
      return new Tool(
          name,
          args,
          toolServer,
          null,
          passages,
          null,
          null,
          null,
          null,
          rowsHash,
          truncated,
          descriptionHash,
          null);
    }

    /**
     * A call that produced no result: {@code rows}, {@code passages}, {@code rows_hash} and {@code
     * truncated} null.
     *
     * @param args the arguments sent; null when the call failed at the list, before it was sent.
     *     Never written for a call that failed at the exchange, which comes before the list
     * @param descriptionHash null when the call failed before the list
     */
    public static Tool failed(
        String name,
        Map<String, Object> args,
        String toolServer,
        String descriptionHash,
        ConnectorError error) {
      return new Tool(
          name,
          NEVER_SENT.contains(error) ? null : args,
          toolServer,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          descriptionHash,
          error.json());
    }

    /**
     * The words of a call that never left the pod: no token, so nothing was asked of the server.
     */
    private static final Set<ConnectorError> NEVER_SENT =
        Set.of(ConnectorError.EXCHANGE_REFUSED, ConnectorError.EXCHANGE_UNREACHABLE);
  }

  /**
   * @throws IllegalArgumentException a line with other than one call, without a borrower or a tool
   *     server, or with an outcome other than answered or error: the schema has no such line
   */
  public ConnectorCallLine {
    ts = ts.truncatedTo(ChronoUnit.MILLIS);
    tools = List.copyOf(tools);
    if (tools.size() != 1) {
      throw new IllegalArgumentException("a connector's tool_call line holds its one call");
    }
    if (borrower == null) {
      throw new IllegalArgumentException("a connector's call names the airlock it came from");
    }
    if (toolServer == null) {
      throw new IllegalArgumentException("a connector's call names its tool server");
    }
    if (outcome != AuditEvent.Outcome.ANSWERED && outcome != AuditEvent.Outcome.ERROR) {
      throw new IllegalArgumentException("a tool call is answered or an error");
    }
  }

  /** Written after {@code ts}, as every line's is. */
  @JsonProperty("event")
  public String event() {
    return ToolCallLine.EVENT;
  }
}
