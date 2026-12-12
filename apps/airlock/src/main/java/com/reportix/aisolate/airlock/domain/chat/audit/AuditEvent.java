package com.reportix.aisolate.airlock.domain.chat.audit;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import com.reportix.aisolate.sdk.Verdict;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * One line of the audit trail: who asked what of which airlock version, what came of it and what it
 * cost. Written once per exchange and once per refused request, at the chat, at the door to the
 * tools or at the lending entry, an airlock's or a connector's; a call the door or the lending
 * entry relays has a line of its own ({@link ToolCallLine}), and so has a call a connector serves
 * ({@link ConnectorCallLine}). It holds provenance, never rows. Every field is described once, in
 * docs/security.md, Audit trail.
 *
 * @param borrower the airlock a call refused at the lending entry came from ({@link
 *     #lendingRefusal}); null, and then not written at all, on every other line, so its bytes stay
 *     those every reader of the trail already takes. Readable on a sealed line as on a clear one,
 *     it is no part of the seal
 * @param format {@code openai} on every line of a request in OpenAI's chat completion format to a
 *     chat version; null, and then not written at all, on a line of the chat endpoint, of the door
 *     to the tools or of a gateway, so its bytes stay those every reader of the trail already
 *     takes. Readable on a sealed line as on a clear one, it is no part of the seal
 * @param callerSystemText {@code ignored} when such a request held a system or developer message,
 *     which the exchange never reads; null, and not written, otherwise. Readable and no part of the
 *     seal, as {@code format}
 * @param conversation the conversation the chat request named, whether or not its airlock keeps
 *     conversations; null when it named none. The client's own id, up to 64 letters, digits, - and
 *     _, which may spell words; readable on a sealed line as on a clear one, it is no part of the
 *     seal. No log line, span or metric of the pod carries it
 * @param toolServer the tool server of a connector whose entry refused a call ({@link
 *     #connectorRefusal}); null, and then not written at all, on every other line, so its bytes
 *     stay those every reader of the trail already takes. Written after {@code conversation}, so it
 *     follows {@code text}, which {@link AuditSeal} puts after {@code conversation}. Readable on a
 *     sealed line as on a clear one, it is no part of the seal
 * @param tools an exchange's calls, a borrowed one among them with its {@link Tool#lender}
 * @param unavailable the borrowed tools an exchange did not offer the model, in the order of the
 *     version's {@code spec.tools}: none is a call, so none is in {@code tools}. Null, and then not
 *     written at all, when it holds none, an empty list included, and on every refusal, so every
 *     other line keeps its bytes. Readable on a sealed line as on a clear one, it is no part of the
 *     seal
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AuditEvent(
    Instant ts,
    Event event,
    String traceId,
    String space,
    String airlock,
    String version,
    String revision,
    String user,
    String client,
    @JsonInclude(JsonInclude.Include.NON_NULL) Borrower borrower,
    @JsonInclude(JsonInclude.Include.NON_NULL) String format,
    @JsonInclude(JsonInclude.Include.NON_NULL) String callerSystemText,
    String conversation,
    @JsonInclude(JsonInclude.Include.NON_NULL) String toolServer,
    String question,
    String answer,
    Outcome outcome,
    String reason,
    List<Tool> tools,
    @JsonInclude(JsonInclude.Include.NON_NULL) List<Unavailable> unavailable,
    List<String> evidence,
    List<Verifier> verifiers,
    Figures figures,
    Map<String, Object> grounding,
    Model model,
    long durationMs) {

  public enum Event {
    EXCHANGE,
    REFUSAL;

    @JsonValue
    public String json() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  public enum Outcome {
    ANSWERED,
    DONT_KNOW,
    REFUSED,
    ERROR;

    @JsonValue
    public String json() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /**
   * @param name the tool as the call named it: an own tool's name, or a borrowed one's as the
   *     documents name it, {@code <airlock>/<tool>}
   * @param lender the lending version of a borrowed call, whether it answered or failed: the call
   *     was made; null, and then not written at all, for an own tool's call and on every refusal,
   *     so its entry keeps its bytes. Readable on a sealed line as on a clear one, it is no part of
   *     the seal, which seals the call's args as any call's
   * @param args the arguments the tool server ran the call with, so it can be re-run at the same
   *     revision; null when the call failed, since an argument it refused (a filter on a hidden or
   *     masked column among them) is never recorded
   * @param passages on the entry of a connector's call whose result was passages, their number, and
   *     {@code rows} is then null; null, and then not written at all, on every other entry, as
   *     {@code lender} is on a borrowed call's entry alone, so no other entry's bytes change. Its
   *     {@code rowsHash} is then the SHA-256 of {@code [{"text": <passage>}, …]} in order ({@code
   *     RowsHash.ofPassages}), the hash the connector's own {@code tool_call} line holds for the
   *     call, so the two records join on it as on the trace id
   * @param ruleVersion the rule version the tool server applied
   * @param rules the names of the rules that matched, {@code []} when none did; null when the call
   *     failed. Readable on a sealed line, as every field but {@code args}
   * @param obligationsHash the fingerprint of the restrictions the tool server applied: its rule
   *     version, row filter with the values it bound, hidden and masked columns and minimum group
   *     size; {@code ""} for a denied call or a result the tool built itself; null when the call
   *     failed or the tool server sent none. Readable on a sealed line
   * @param sqlHash the shape of the statement it ran
   * @param rowsHash sha256 of the rows it returned, canonical: a re-run of the same query at the
   *     same revision gives the same hash, unless the data changed; on a connector's call that
   *     answered passages, the hash of the passages as {@code [{"text": <passage>}, …]} ({@code
   *     RowsHash.ofPassages})
   * @param error null when the call returned evidence; else {@code login_refused}, {@code
   *     unreachable} or {@code failed}, and for a borrowed call also {@code not_lent}, {@code
   *     lender_unreachable} or {@code limit}, which the borrowing pod alone writes
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Tool(
      String name,
      @JsonInclude(JsonInclude.Include.NON_NULL) Lender lender,
      Map<String, Object> args,
      String dataSource,
      Integer rows,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer passages,
      String ruleVersion,
      List<String> rules,
      String obligationsHash,
      String sqlHash,
      String rowsHash,
      String error) {}

  /**
   * The answer's figures by provenance (docs/verification.md): counts, never a value. {@code
   * grounding} beside it holds the answer's segments, figures, tables and quotes as the chat
   * returned them, less what the cells held ({@code value}, {@code subject}, {@code period}, {@code
   * unit}), so the audit shows the answer with where each figure came from.
   */
  public record Figures(int sourced, int computed, int unsourced, int mismatch) {}

  public record Verifier(String name, Verdict.Status verdict) {}

  /**
   * @param provider the provider id the airlock names its model by
   * @param calls model calls the exchange made, a failed one included
   * @param inputTokens summed over the calls; null when the provider reported none
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Model(
      String provider, String name, int calls, Integer inputTokens, Integer outputTokens) {}

  public AuditEvent {
    ts = ts.truncatedTo(ChronoUnit.MILLIS);
    tools = List.copyOf(tools);
    // Never [] on the line: an exchange that offered every borrowed tool keeps an exchange's bytes
    unavailable = unavailable == null || unavailable.isEmpty() ? null : List.copyOf(unavailable);
    evidence = List.copyOf(evidence);
    verifiers = List.copyOf(verifiers);
  }

  /**
   * A request of the chat endpoint, or of a gateway, the airlock turned away: {@link
   * #refusal(Instant, String, String, String, String, String, String, String, String,
   * RequestFormat, String, String, long)} with {@link RequestFormat#CHAT}, so the line names no
   * format. A gateway's request is OpenAI's too, but {@code format} names a chat version's request
   * in OpenAI's format alone.
   */
  public static AuditEvent refusal(
      Instant ts,
      String traceId,
      String space,
      String airlock,
      String version,
      String revision,
      String user,
      String client,
      String conversation,
      String question,
      String reason,
      long durationMs) {
    return refusal(
        ts,
        traceId,
        space,
        airlock,
        version,
        revision,
        user,
        client,
        conversation,
        RequestFormat.CHAT,
        question,
        reason,
        durationMs);
  }

  /**
   * A chat request the airlock turned away before any exchange: nothing ran, nothing was answered;
   * {@code reason} is {@code role}, {@code client} or, from a draft, {@code tester}. {@code
   * conversation} is the one the request named, null when it named none, and {@code format} how the
   * request came, as on an exchange's line. A gateway's refusal names no conversation and no
   * question, and its reason is also one of the header's ({@code on_behalf_of_unlisted}, {@code
   * on_behalf_of_person}, {@code on_behalf_of_invalid}) or the body's ({@code size}, {@code
   * invalid}, {@code field}, {@code unsupported}, {@code model}).
   */
  public static AuditEvent refusal(
      Instant ts,
      String traceId,
      String space,
      String airlock,
      String version,
      String revision,
      String user,
      String client,
      String conversation,
      RequestFormat format,
      String question,
      String reason,
      long durationMs) {
    return new AuditEvent(
        ts,
        Event.REFUSAL,
        traceId,
        space,
        airlock,
        version,
        revision,
        user,
        client,
        null,
        format.format(),
        format.callerSystemText(),
        conversation,
        null,
        question,
        null,
        Outcome.REFUSED,
        reason,
        List.of(),
        null,
        List.of(),
        List.of(),
        null,
        null,
        null,
        durationMs);
  }

  /**
   * A request the door to the tools turned away. Its request has no conversation and no message, so
   * {@code conversation}, {@code question} and {@code answer} are null; a refused call ({@code
   * tools/call}) is its one tool entry, the tool's name and the arguments sent, the rest null, so
   * the arguments are sealed as a chat refusal's question is. {@code reason} is {@code role},
   * {@code client} or {@code tester} as at the chat, {@code tool} for a tool the version does not
   * serve, or {@code limit} for a call past the calls a person may make in a minute.
   *
   * @param tool the tool the refused call named; null for a request that is no call, whose line
   *     then has no tool entry
   * @param args the arguments the refused call sent; null when it sent none
   */
  public static AuditEvent doorRefusal(
      Instant ts,
      String traceId,
      String space,
      String airlock,
      String version,
      String revision,
      String user,
      String client,
      String tool,
      Map<String, Object> args,
      String reason,
      long durationMs) {
    return refusedCall(
        ts,
        traceId,
        space,
        airlock,
        version,
        revision,
        user,
        client,
        null,
        null,
        tool == null ? List.of() : List.of(attempted(tool, args)),
        reason,
        durationMs);
  }

  /**
   * A call the lending entry turned away: a {@link #doorRefusal} that names the airlock it came
   * from, always with its one tool entry, since the entry writes a line for a call alone.
   *
   * @param borrower the airlock the call came from, readable on the line
   * @param tool the tool the refused call named
   * @param args the arguments the refused call sent; null when it sent none
   * @param reason {@code role}, {@code tester}, {@code tool} or {@code limit}: the entry refuses no
   *     client (neither caller list is consulted), so never {@code client}
   * @throws NullPointerException without a borrower or a tool: the schema has no such line
   * @throws IllegalArgumentException a reason outside that set, null included: the schema has no
   *     such line, and the reason labels {@value AuditLog#LENDING_REFUSALS}, whose labels are of a
   *     closed set
   */
  public static AuditEvent lendingRefusal(
      Instant ts,
      String traceId,
      String space,
      String airlock,
      String version,
      String revision,
      String user,
      String client,
      Borrower borrower,
      String tool,
      Map<String, Object> args,
      String reason,
      long durationMs) {
    Objects.requireNonNull(borrower, "borrower");
    Objects.requireNonNull(tool, "tool");
    if (reason == null || !LENDING_REASONS.contains(reason)) {
      throw new IllegalArgumentException(
          "a lent call is refused for role, tester, tool or limit, not " + reason);
    }
    return refusedCall(
        ts,
        traceId,
        space,
        airlock,
        version,
        revision,
        user,
        client,
        borrower,
        null,
        List.of(attempted(tool, args)),
        reason,
        durationMs);
  }

  /** Why the lending entry refuses a call: the person, a draft's testers, the tool, the limit. */
  private static final Set<String> LENDING_REASONS = Set.of("role", "tester", "tool", "limit");

  /**
   * A call a connector's entry turned away: a {@link #lendingRefusal} that names the connector's
   * tool server too, which is what lets the line hold {@code client}, a reason the entry of an
   * airlock never writes.
   *
   * @param borrower the airlock the call came from, readable on the line
   * @param toolServer the connector's tool server, readable on the line after {@code text}
   * @param tool the tool the refused call named
   * @param arguments the arguments the refused call sent; null when it sent none
   * @param reason {@code role}, a person its airlock does not admit; {@code client}, a machine
   *     client's token, refused whatever its roles; {@code tool}, a tool the connector does not
   *     lend the borrower or its server does not offer; {@code limit}, a call past the person's
   *     calls a minute. Never {@code tester}: a connector is never a draft
   * @throws NullPointerException without a borrower, a tool server or a tool: the schema has no
   *     such line
   * @throws IllegalArgumentException a reason outside that set, null included: the schema has no
   *     such line, and the reason labels {@value AuditLog#LENDING_REFUSALS}, whose labels are of a
   *     closed set
   */
  public static AuditEvent connectorRefusal(
      Instant began,
      String traceId,
      String space,
      String airlock,
      String version,
      String revision,
      String user,
      String client,
      Borrower borrower,
      String toolServer,
      String tool,
      Map<String, Object> arguments,
      String reason,
      long durationMs) {
    Objects.requireNonNull(borrower, "borrower");
    Objects.requireNonNull(toolServer, "toolServer");
    Objects.requireNonNull(tool, "tool");
    if (reason == null || !CONNECTOR_REASONS.contains(reason)) {
      throw new IllegalArgumentException(
          "a connector's call is refused for role, client, tool or limit, not " + reason);
    }
    return refusedCall(
        began,
        traceId,
        space,
        airlock,
        version,
        revision,
        user,
        client,
        borrower,
        toolServer,
        List.of(attempted(tool, arguments)),
        reason,
        durationMs);
  }

  /** Why a connector's entry refuses a call: the person, a machine client, the tool, the limit. */
  private static final Set<String> CONNECTOR_REASONS = Set.of("role", "client", "tool", "limit");

  /** A refused call's entry: its name and the arguments sent, sealed as a question is. */
  private static Tool attempted(String tool, Map<String, Object> args) {
    return new Tool(tool, null, args, null, null, null, null, null, null, null, null, null);
  }

  /** A request with no conversation and no message, turned away before anything ran. */
  private static AuditEvent refusedCall(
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
      List<Tool> attempted,
      String reason,
      long durationMs) {
    return new AuditEvent(
        ts,
        Event.REFUSAL,
        traceId,
        space,
        airlock,
        version,
        revision,
        user,
        client,
        borrower,
        null,
        null,
        null,
        toolServer,
        null,
        null,
        Outcome.REFUSED,
        reason,
        attempted,
        null,
        List.of(),
        List.of(),
        null,
        null,
        null,
        durationMs);
  }
}
