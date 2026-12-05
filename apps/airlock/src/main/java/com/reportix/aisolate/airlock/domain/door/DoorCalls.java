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
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * A call to a listed tool through the door, once the door has admitted it, checked its tool and
 * counted it: relayed to the version's MCP server as the caller, recorded in one {@code tool_call}
 * line, and answered with the server's result. Nothing else of an exchange runs: no model, no
 * handler, no conversation. A call the door refuses after admission is recorded here too.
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
   * @param caller who called, as admission let them in: their bearer is on this thread
   * @param tool a tool the door serves
   * @param arguments the call's arguments as the SDK read them, decimals exact; null when the call
   *     sent none, relayed and recorded as {@code {}}
   */
  public CallToolResult call(DoorCaller caller, String tool, Map<String, Object> arguments) {
    AirlockDefinition airlock = caller.admitted().airlock();
    Map<String, Object> sent = arguments == null ? Map.of() : arguments;
    Answer answer = tracing.tool(airlock, tool, span -> answer(airlock, tool, sent, span));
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
            null,
            outcome,
            List.of(answer.entry()),
            Duration.between(caller.began(), Instant.now()).toMillis()),
        caller.admitted().sealingKey());
    return answer.result();
  }

  /**
   * A call the door refused after admission, for a tool it does not serve ({@code tool}) or past
   * the person's limit ({@code limit}): one {@code refusal} line, naming the tool and sealing the
   * arguments as sent, as a chat refusal seals its question. Never throws.
   *
   * @param arguments as the door read them, {@code {}} when the call sent none
   */
  public void refuse(DoorCaller caller, String tool, Map<String, Object> arguments, String reason) {
    AirlockDefinition airlock = caller.admitted().airlock();
    tracing.finished(AuditEvent.Outcome.REFUSED.json(), null);
    auditLog.record(
        AuditEvent.doorRefusal(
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
            Duration.between(caller.began(), Instant.now()).toMillis()),
        caller.admitted().sealingKey());
  }

  /** What the caller gets, and the call's entry on its line. */
  private record Answer(CallToolResult result, ToolCallLine.Tool entry) {}

  private Answer answer(
      AirlockDefinition airlock, String tool, Map<String, Object> sent, Observation span) {
    McpToolClient.Relayed relayed;
    try {
      relayed = toolServer.relay(tool, sent, airlock);
    } catch (ToolCallFailedException unanswered) {
      // The client's own sentence, one of two; anything else it could carry is not passed on
      String sentence =
          ToolCallFailedException.SERVER_REJECTED.equals(unanswered.getMessage())
              ? ToolCallFailedException.SERVER_REJECTED
              : ToolCallFailedException.SERVER_UNREACHABLE;
      return failed(tool, null, sentence, ToolCallFailedException.FAILED);
    } catch (RuntimeException broken) {
      log.warn(
          "the door's call to tool {} of {}/{}/{} failed: {}",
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
      unreadable(airlock, tool, "null");
    } catch (RuntimeException unreadable) {
      // Its type alone: a parser's message quotes the text, which holds rows
      unreadable(airlock, tool, unreadable.getClass().getSimpleName());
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

  private static void unreadable(AirlockDefinition airlock, String tool, String why) {
    log.warn(
        "the door's call to tool {} of {}/{}/{} returned no evidence: {}",
        tool,
        airlock.spaceId(),
        airlock.id(),
        airlock.version(),
        why);
  }

  /** A call that produced no evidence: the caller gets the sentence, the line no arguments. */
  private static Answer failed(String tool, String dataSource, String sentence, String error) {
    return new Answer(
        CallToolResult.builder().addTextContent(sentence).isError(true).build(),
        ToolCallLine.Tool.failed(tool, dataSource, error));
  }
}
