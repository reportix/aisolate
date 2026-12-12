package com.reportix.aisolate.airlock.domain.chat;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.reportix.aisolate.airlock.domain.chat.audit.Lender;
import com.reportix.aisolate.sdk.Verdict;
import java.util.List;
import java.util.Map;

/** One server-sent event of a chat exchange. Serialised with a {@code type} discriminator. */
public sealed interface ChatEvent {

  /** The SSE event name, also written as the {@code type} field of the JSON data. */
  @JsonProperty("type")
  default String type() {
    return switch (this) {
      case ToolCall _ -> "tool_call";
      case ToolError _ -> "tool_error";
      case Evidence _ -> "evidence";
      case AnswerChunk _ -> "answer_chunk";
      case Verification _ -> "verification";
      case Done _ -> "done";
      case Error _ -> "error";
    };
  }

  /**
   * {@code id} is numbered by the exchange ({@code call-1}, {@code call-2}, ...); the matching
   * evidence quotes it back as {@code call_id}.
   *
   * @param tool an own tool's name, or a borrowed one's as the documents name it, {@code
   *     <airlock>/<tool>}
   * @param lender the lending version of a borrowed call, for the audit line alone: the browser
   *     learns the tool by its name and nothing else of where it is lent; null for an own tool
   */
  record ToolCall(String id, String tool, Map<String, Object> args, @JsonIgnore Lender lender)
      implements ChatEvent {}

  /**
   * A tool call that returned no evidence, and why in one word: {@code login_refused} or {@code
   * unreachable} (its data source) or {@code failed} (anything else), and for a borrowed call also
   * {@code not_lent}, {@code lender_unreachable} or {@code limit}. Never the tool server's text. Or
   * a borrowed tool the exchange did not offer, told before the model is asked: no call, so no call
   * id, and {@code not_lent}, {@code lender_unreachable} or {@code failed}.
   *
   * @param callId the call's id; null for a borrowed tool the exchange did not offer
   * @param dataSource the data source the tool server named, for the audit line alone
   * @param lender the lending version of a borrowed call that failed, as its {@link ToolCall}'s;
   *     null for an own tool and for a tool the exchange did not offer. Never written to the
   *     browser. The audit line does not read it: a failed call's entry keeps the lender its {@link
   *     ToolCall} named
   */
  record ToolError(
      @JsonProperty("call_id") String callId,
      String tool,
      String error,
      @JsonIgnore String dataSource,
      @JsonIgnore Lender lender)
      implements ChatEvent {}

  /**
   * Provenance of one tool result. Rows never travel here.
   *
   * @param dataSource the data source the tool read; null for a handler's passages and tools that
   *     read none
   * @param outside the result is an outside tool server's, through a connector, as {@code
   *     borrowed.json} names its lender (design 6.3); false for every other evidence: an own
   *     tool's, an airlock lender's and a handler's passages. Every evidence event holds it, so a
   *     browser reads one key
   * @param obligationsHash the fingerprint of the restrictions the tool server applied, for the
   *     audit line alone: the browser learns the rules that matched, not what they bound; null for
   *     passages and from a tool server that does not send one
   * @param rowsHash the hash of the rows ({@link RowsHash#of}) or of a tool's passages ({@link
   *     RowsHash#ofPassages}), for the audit line alone: the browser never gets it; null for a
   *     handler's passages
   * @param toolPassages true for a tool's result of passages, whose {@code rowCount} is their
   *     number; false for rows and for a handler's passages, which are no call of the line. For the
   *     audit line alone, as {@code rowsHash} is: the browser never gets it
   */
  record Evidence(
      String id,
      @JsonProperty("call_id") String callId,
      String tool,
      String entity,
      @JsonProperty("row_count") int rowCount,
      List<String> columns,
      @JsonProperty("rule_version") String ruleVersion,
      List<String> rules,
      @JsonProperty("sql_hash") String sqlHash,
      @JsonProperty("data_source") String dataSource,
      boolean outside,
      @JsonIgnore String obligationsHash,
      @JsonIgnore String rowsHash,
      @JsonIgnore boolean toolPassages)
      implements ChatEvent {}

  record AnswerChunk(String content) implements ChatEvent {}

  /** The verifiers' word on the answer; sent after the answer, before done, only when one ran. */
  record Verification(List<Verdict> verdicts) implements ChatEvent {}

  /**
   * The last event: the answer once more, now with where each figure comes from ({@link
   * GroundedAnswer}).
   *
   * @param grounded the exchange gathered evidence
   */
  record Done(
      @JsonProperty("evidence_ids") List<String> evidenceIds,
      boolean grounded,
      String answer,
      List<GroundedAnswer.Segment> segments,
      List<GroundedAnswer.Figure> figures,
      List<GroundedAnswer.Table> tables,
      List<GroundedAnswer.Quote> quotes,
      GroundedAnswer.Provenance provenance)
      implements ChatEvent {

    static Done of(List<String> evidenceIds, boolean grounded, GroundedAnswer answer) {
      return new Done(
          evidenceIds,
          grounded,
          answer.answer(),
          answer.segments(),
          answer.figures(),
          answer.tables(),
          answer.quotes(),
          answer.provenance());
    }
  }

  /** The fixed sentences a browser may see; causes stay in the server log. */
  record Error(String message) implements ChatEvent {

    /** Any failure whose cause the browser must not learn. */
    public static final Error COULD_NOT_COMPLETE =
        new Error("The assistant could not complete the request");

    /** The airlock names a model this AIsolate has no provider client for. */
    public static final Error NO_MODEL_ENDPOINT =
        new Error("The airlock's model endpoint is not available");

    /** The model server refused, timed out or could not be reached: retry later, nothing else. */
    public static final Error MODEL_UNAVAILABLE =
        new Error("The model is not available right now. Please try again in a moment.");
  }
}
