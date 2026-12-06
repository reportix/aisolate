package com.reportix.aisolate.airlock.domain.door;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.domain.chat.RowsHash;
import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.airlock.domain.chat.ToolEvidence;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.ToolCallLine;
import io.micrometer.observation.Observation;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.io.JsonStringEncoder;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * A call to a listed tool through the door, once the door has admitted it, checked its tool and
 * counted it: relayed to the version's MCP server as the caller, recorded in one {@code tool_call}
 * line, and answered with the server's result. Nothing else of an exchange runs: no model, no
 * handler, no conversation. A call the door refuses after admission is recorded here too. So is a
 * call through the lending entry, whose caller names its borrower: relayed with the borrower's mark
 * in the place of the door's, and every line of it, a refusal's included, names the borrower.
 *
 * <p>What the caller gets is closed: the server's text and its parse, the server's own error
 * sentence, or one of the pod's fixed sentences. What the relay or the reading threw is never
 * passed on, nor logged beyond its type: the MCP client's failures quote the request, the token
 * included, and a parser's quote the rows.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DoorCalls {

  /** An answer that is no evidence: what was in it stays with the pod. */
  public static final String UNREADABLE = "the tool server's answer could not be read";

  /** The empty result's text, as written: compact, its keys in the MCP servers' order. */
  private static final JsonMapper WRITER = JsonMapper.builder().build();

  /** The evidence's parse for the caller: its decimals as written, as for the model. */
  private static final JsonMapper STRUCTURED =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

  private final McpToolClient toolServer;
  private final AuditLog auditLog;
  private final ExchangeTracing tracing;

  /**
   * Relays the call, writes its line and answers it; never throws, since the MCP server's SDK would
   * answer an exception with its message.
   *
   * @param caller who called, as admission let them in: their bearer is on this thread; one with a
   *     borrower is relayed with the borrower's mark and recorded with it
   * @param tool a tool the door serves
   * @param arguments the call's arguments as the SDK read them, decimals exact; null when the call
   *     sent none, relayed and recorded as {@code {}}
   */
  public CallToolResult call(DoorCaller caller, String tool, Map<String, Object> arguments) {
    AirlockDefinition airlock = caller.admitted().airlock();
    Map<String, Object> sent = arguments == null ? Map.of() : arguments;
    String borrower = caller.borrower() == null ? null : caller.borrower().airlock();
    Answer answer =
        tracing.tool(airlock, tool, span -> answer(airlock, tool, sent, borrower, span));
    AuditEvent.Outcome outcome =
        answer.entry().error() == null ? AuditEvent.Outcome.ANSWERED : AuditEvent.Outcome.ERROR;
    tracing.finished(outcome.json(), null);
    auditLog.record(
        new ToolCallLine(
            caller.began(),
            tracing.traceId(),
            airlock.spaceId(),
            airlock.id(),
            airlock.version(),
            airlock.revision(),
            caller.asker(),
            caller.user().azp(),
            caller.borrower(),
            outcome,
            List.of(answer.entry()),
            Duration.between(caller.began(), Instant.now()).toMillis()),
        caller.admitted().sealingKey());
    return answer.result();
  }

  /**
   * A call the door refused after admission, for a tool it does not serve ({@code tool}) or past
   * the person's limit ({@code limit}): one {@code refusal} line, naming the tool and sealing the
   * arguments as sent, as a chat refusal seals its question. A caller with a borrower is refused on
   * the lending entry's line ({@link AuditEvent#lendingRefusal}), which names it.
   *
   * @param arguments as the door read them, {@code {}} when the call sent none
   * @param reason at the lending entry, {@code role}, {@code tester}, {@code tool} or {@code
   *     limit}, the only reasons its line takes
   * @throws IllegalArgumentException at the lending entry, for any other reason: no such line
   *     exists, and every caller passes one of the four, so it is a bug, answered 500. Nothing else
   *     throws
   */
  public void refuse(DoorCaller caller, String tool, Map<String, Object> arguments, String reason) {
    AirlockDefinition airlock = caller.admitted().airlock();
    tracing.finished(AuditEvent.Outcome.REFUSED.json(), null);
    long durationMs = Duration.between(caller.began(), Instant.now()).toMillis();
    auditLog.record(
        caller.borrower() == null
            ? AuditEvent.doorRefusal(
                caller.began(),
                tracing.traceId(),
                airlock.spaceId(),
                airlock.id(),
                airlock.version(),
                airlock.revision(),
                caller.asker(),
                caller.user().azp(),
                tool,
                arguments,
                reason,
                durationMs)
            : AuditEvent.lendingRefusal(
                caller.began(),
                tracing.traceId(),
                airlock.spaceId(),
                airlock.id(),
                airlock.version(),
                airlock.revision(),
                caller.asker(),
                caller.user().azp(),
                caller.borrower(),
                tool,
                arguments,
                reason,
                durationMs),
        caller.admitted().sealingKey());
  }

  /**
   * A call the lending entry answers itself, refused for the person ({@code role}) or a draft's
   * testers ({@code tester}): {@link #refuse}'s line, then the empty result the version's MCP
   * server gives a person its rules give nothing, so a borrower learns no more than from that
   * silent deny. Nothing is relayed.
   *
   * @return {@link #emptyEvidence} of the caller's version as the result's one text, {@code
   *     isError} false, its parse as structured content
   * @throws IllegalArgumentException as {@link #refuse} does
   */
  public CallToolResult refuseSilently(
      DoorCaller caller, String tool, Map<String, Object> arguments, String reason) {
    refuse(caller, tool, arguments, reason);
    String text = emptyEvidence(caller.admitted().airlock().revision());
    return CallToolResult.builder()
        .addTextContent(text)
        .structuredContent(STRUCTURED.readValue(text, OBJECT))
        .isError(false)
        .build();
  }

  /**
   * The MCP server's silent deny as the airlock pod writes it: no entity, no row, no rule matched,
   * at the version's revision, and no data source, which the airlock pod cannot know, since it
   * never loads a plugin.
   */
  public static String emptyEvidence(String revision) {
    Map<String, Object> empty = new LinkedHashMap<>();
    empty.put("entity", "");
    empty.put("row_count", 0);
    empty.put("columns", List.of());
    empty.put("rows", List.of());
    empty.put("rule_version", revision);
    empty.put("rules", List.of());
    empty.put("sql_hash", "");
    empty.put("labels", null);
    empty.put("obligations_hash", "");
    empty.put("data_source", null);
    return WRITER.writeValueAsString(empty);
  }

  /** What the caller gets, and the call's entry on its line. */
  private record Answer(CallToolResult result, ToolCallLine.Tool entry) {}

  private Answer answer(
      AirlockDefinition airlock,
      String tool,
      Map<String, Object> sent,
      String borrower,
      Observation span) {
    McpToolClient.Relayed relayed;
    try {
      relayed =
          borrower == null
              ? toolServer.relay(tool, sent, airlock)
              : toolServer.relayLent(tool, sent, airlock, borrower);
    } catch (ToolCallFailedException unanswered) {
      // The client's own sentence, one of two; anything else it could carry is not passed on
      String sentence =
          ToolCallFailedException.SERVER_REJECTED.equals(unanswered.getMessage())
              ? ToolCallFailedException.SERVER_REJECTED
              : ToolCallFailedException.SERVER_UNREACHABLE;
      return failed(tool, null, sentence, ToolCallFailedException.FAILED);
    } catch (RuntimeException broken) {
      log.warn(
          "{} to tool {} of {}/{}/{} failed: {}",
          callOf(borrower),
          tool,
          airlock.spaceId(),
          airlock.id(),
          airlock.version(),
          broken.getClass().getSimpleName());
      return failed(
          tool, null, ToolCallFailedException.SERVER_UNREACHABLE, ToolCallFailedException.FAILED);
    }
    if (relayed.isError()) {
      return failed(
          tool,
          relayed.dataSource(),
          relayed.text(),
          ToolCallFailedException.categoryOf(relayed.error()));
    }
    try {
      ToolEvidence evidence = ToolEvidence.read(relayed.text());
      Map<String, Object> structured = STRUCTURED.readValue(relayed.text(), OBJECT);
      if (evidence != null && structured != null) {
        return answered(tool, sent, relayed.text(), evidence, structured, span);
      }
      unreadable(airlock, tool, borrower, "null");
    } catch (RuntimeException unreadable) {
      // Its type alone: a parser's message quotes the text, which holds rows
      unreadable(airlock, tool, borrower, unreadable.getClass().getSimpleName());
    }
    // As the chat records an answer it cannot read: failed, on no data source
    return failed(tool, null, UNREADABLE, ToolCallFailedException.FAILED);
  }

  /** The server's text as it wrote it, its parse beside it; the line keeps its provenance. */
  private static Answer answered(
      String tool,
      Map<String, Object> sent,
      String text,
      ToolEvidence evidence,
      Map<String, Object> structured,
      Observation span) {
    ToolCallLine.Tool entry =
        new ToolCallLine.Tool(
            tool,
            sent,
            evidence.dataSource(),
            evidence.rowCount(),
            evidence.ruleVersion(),
            evidence.rules() == null ? List.of() : evidence.rules(),
            evidence.obligationsHash(),
            evidence.sqlHash(),
            RowsHash.of(evidence.rows()),
            null);
    ExchangeTracing.rows(span, evidence.rowCount());
    return new Answer(
        CallToolResult.builder()
            .addTextContent(text)
            .structuredContent(structured)
            .isError(false)
            .build(),
        entry);
  }

  private static void unreadable(
      AirlockDefinition airlock, String tool, String borrower, String why) {
    log.warn(
        "{} to tool {} of {}/{}/{} returned no evidence: {}",
        callOf(borrower),
        tool,
        airlock.spaceId(),
        airlock.id(),
        airlock.version(),
        why);
  }

  /**
   * How the pod's log names a call, so a lent call is told from one through the door: by the
   * borrowing airlock, which the lending's entry names, never by what proved it. Escaped as a JSON
   * string: the lent file's reader takes any non-empty string as that id, and a newline in it would
   * start a line of its own on stdout.
   */
  private static String callOf(String borrower) {
    return borrower == null
        ? "the door's call"
        : "the lent call from \""
            + new String(JsonStringEncoder.getInstance().quoteAsCharArray(borrower))
            + "\"";
  }

  /** A call that produced no evidence: the caller gets the sentence, the line no arguments. */
  private static Answer failed(String tool, String dataSource, String sentence, String error) {
    return new Answer(
        CallToolResult.builder().addTextContent(sentence).isError(true).build(),
        ToolCallLine.Tool.failed(tool, dataSource, error));
  }
}
