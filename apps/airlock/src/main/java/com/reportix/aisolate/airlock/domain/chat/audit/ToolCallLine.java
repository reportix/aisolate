package com.reportix.aisolate.airlock.domain.chat.audit;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * One line of the audit trail for a call relayed from the door, or from the lending entry, to the
 * version's tools: who called which tool of which airlock version, with what, and what came of it.
 * Written once per call relayed; a request turned away is a refusal instead ({@link
 * AuditEvent#doorRefusal}, {@link AuditEvent#lendingRefusal}). It holds provenance, never rows.
 *
 * <p>It has no conversation, question, answer, reason, evidence, verifiers, figures, grounding or
 * model, so its text is its call's arguments alone, sealed as an exchange's are, as {@code
 * tools[0].args}: {@link AuditSeal} and every reader of a sealed line take it as they are.
 *
 * @param borrower the airlock a call relayed by the lending entry came from; null, and then not
 *     written at all, on a line of the door, so its bytes stay those every reader of the trail
 *     already takes. Readable on a sealed line as on a clear one, it is no part of the seal
 * @param outcome {@code answered} when the tool server returned a result, an empty one included;
 *     {@code error} when the call failed, its kind in the entry's {@code error}
 * @param tools the one call
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonPropertyOrder({"ts", "event"})
public record ToolCallLine(
    Instant ts,
    String traceId,
    String space,
    String airlock,
    String version,
    String revision,
    String user,
    String client,
    @JsonInclude(JsonInclude.Include.NON_NULL) Borrower borrower,
    AuditEvent.Outcome outcome,
    List<Tool> tools,
    long durationMs) {

  /** The line's {@code event}. */
  public static final String EVENT = "tool_call";

  /**
   * An exchange's tool entry ({@link AuditEvent.Tool}), field for field and in its order, so a
   * reader takes a call at the door as it takes a call the model made; but for {@code lender} and
   * {@code passages}, which a call the door or the lending entry relays never has: the version's
   * own tools serve it, and a connector's call alone answers passages.
   *
   * @param args the arguments the tool server ran the call with; null when the call failed, as in
   *     an exchange, so {@code args} always means what the server ran
   * @param rules the names of the rules the tool server matched, as its result names them; null
   *     when the call failed
   * @param obligationsHash the fingerprint of the restrictions the tool server applied, as its
   *     result wrote it; {@code ""} for its silent deny; null when the call failed or the server
   *     sent none, as in an exchange
   * @param error null when the call returned a result; else {@code login_refused}, {@code
   *     unreachable} or {@code failed}
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Tool(
      String name,
      Map<String, Object> args,
      String dataSource,
      Integer rows,
      String ruleVersion,
      List<String> rules,
      String obligationsHash,
      String sqlHash,
      String rowsHash,
      String error) {

    public Tool {
      rules = rules == null ? null : List.copyOf(rules);
    }

    /** A call that produced no result: its name, its data source and why, nothing else. */
    public static Tool failed(String name, String dataSource, String error) {
      return new Tool(name, null, dataSource, null, null, null, null, null, null, error);
    }
  }

  /**
   * @throws IllegalArgumentException a line with other than one call, or an outcome other than
   *     answered or error: the schema has no such line
   */
  public ToolCallLine {
    ts = ts.truncatedTo(ChronoUnit.MILLIS);
    tools = List.copyOf(tools);
    if (tools.size() != 1) {
      throw new IllegalArgumentException("a tool_call line holds its one call");
    }
    if (outcome != AuditEvent.Outcome.ANSWERED && outcome != AuditEvent.Outcome.ERROR) {
      throw new IllegalArgumentException("a tool call is answered or an error");
    }
  }

  /** Written after {@code ts}, as an {@link AuditEvent}'s is. */
  @JsonProperty("event")
  public String event() {
    return EVENT;
  }
}
