package com.reportix.aisolate.airlock.domain.connector;

import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService.LentAdmission;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.airlock.AuditUnavailableException;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.Borrower;
import com.reportix.aisolate.airlock.domain.chat.audit.ConnectorCallLine;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import com.reportix.aisolate.airlock.domain.connector.ConnectorResults.Converted;
import com.reportix.aisolate.airlock.domain.connector.ConnectorResults.Passages;
import com.reportix.aisolate.airlock.domain.connector.ConnectorResults.Rows;
import com.reportix.aisolate.airlock.domain.connector.ExchangedTokens.Held;
import com.reportix.aisolate.airlock.domain.connector.OfferedTools.Offer;
import com.reportix.aisolate.airlock.domain.connector.OfferedTools.Offered;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.Answered;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.CallFailed;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.Called;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.ListFailed;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.Listed;
import com.reportix.aisolate.airlock.domain.door.DoorErrors;
import com.reportix.aisolate.airlock.domain.door.DoorLimit;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
import com.reportix.aisolate.airlock.infrastructure.door.DoorConfig;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import io.micrometer.observation.Observation;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * A connector's lending entry (design section 5.2; Decisions 1, 2, 13 and 14): the outside tool
 * server's read-only tools, lent to a borrowing airlock, listed and called as the person. The
 * lending controller has done checks 1 and 2 (the secret, the token, the method, the body, the
 * stated version) and answers the handshake itself; this entry does the rest, in this order, each
 * refusal ending the request where it occurs.
 *
 * <p>A call: first, a call whose line could not be written, refused as the lending entry's reading
 * refuses a body (400, {@code -32602}, nothing asked and no line), so no call is ever made or
 * refused without its record (arguments nested deeper than the line holds never reach here: the
 * reading refuses them, {@link DoorRequest#MAX_ARGUMENTS_DEPTH}); 3, the audit buffer and the
 * person's key (503, nothing sent to anyone); 4, the person, by role, and never a machine client
 * (the connector's empty result, the same bytes as a server's answer with nothing left, after a
 * {@code refusal} line, reason {@code role} or {@code client}); 5, the exchange of the person's
 * token, or the grant kept from an earlier one; 6, the server's list, asked as the person at each
 * request and never kept, so a tool that loses its mark stops at the next; 7, the tool, which must
 * be offered ({@code -32602}, one sentence for every cause, and a {@code refusal} line, reason
 * {@code tool}); 8, the person's limit, counted with their calls through every borrower and the
 * door ({@code -32000}, a {@code refusal} line, reason {@code limit}); 9, the call and the
 * conversion. A failure at 5, 6 or 9 is a failed call: one of the entry's fixed sentences and a
 * {@code tool_call} line with its word. Every line is written once the call is over, sealed with
 * the key step 3 took.
 *
 * <p>A list: 4, then 5 and 6, and the tools offered. No buffer and no key, since a list leaves no
 * line; a person not admitted is listed no tools and nobody is asked. A failure at 5 or 6 is {@code
 * -32603} with the entry's sentence.
 *
 * <p>The person's token goes to the identity provider alone, as the exchange's subject; the
 * exchanged one to the tool server alone. Neither, nor anything the identity provider or the server
 * wrote, reaches an answer, a line, a span or the log: this entry logs nothing but the type of what
 * broke a call or the reading of its answer, and never the person.
 */
@Slf4j
public final class ConnectorEntry {

  /** A refused call's reasons after the person, as its line names them. */
  private static final String TOOL = "tool";

  private static final String LIMIT = "limit";

  /** The span outcomes of the exchange and the list that are no failure's word. */
  private static final String KEPT = "kept";

  private static final String EXCHANGED = "exchanged";

  private static final String LISTED = "listed";

  /**
   * The answers written here: a list's, and the parse of the empty result, whose text {@link
   * ConnectorResults} writes.
   */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

  private final AirlockAdmissionService admission;
  private final ExchangedTokens tokens;
  private final ToolServer server;
  private final OfferedTools offered;
  private final DoorLimit limit;
  private final AuditLog auditLog;
  private final ExchangeTracing tracing;
  private final IdentityProperties identity;
  private final String toolServer;

  /**
   * @param tokens the pod's store of exchanged tokens, for its one tool server
   * @param server the tool server, as the connector's block names it
   * @param offered the pod's one: its warnings are once per pod
   * @param limit the pod's, which the door and every borrower share
   * @param toolServer the tool server's id, the {@code data_source} of every result and line
   */
  public ConnectorEntry(
      AirlockAdmissionService admission,
      ExchangedTokens tokens,
      ToolServer server,
      OfferedTools offered,
      DoorLimit limit,
      AuditLog auditLog,
      ExchangeTracing tracing,
      IdentityProperties identity,
      String toolServer) {
    this.admission = Objects.requireNonNull(admission);
    this.tokens = Objects.requireNonNull(tokens);
    this.server = Objects.requireNonNull(server);
    this.offered = Objects.requireNonNull(offered);
    this.limit = Objects.requireNonNull(limit);
    this.auditLog = Objects.requireNonNull(auditLog);
    this.tracing = Objects.requireNonNull(tracing);
    this.identity = Objects.requireNonNull(identity);
    this.toolServer = Objects.requireNonNull(toolServer);
  }

  /**
   * What the entry answers: a JSON-RPC response written whole, or an error the controller writes.
   */
  public sealed interface Answer {

    /** The response as written; printed without it, since it may hold the server's text. */
    record Json(String body) implements Answer {
      @Override
      public String toString() {
        return "Json[body not shown]";
      }
    }

    /** A JSON-RPC error for the request's id. */
    record Error(JSONRPCError error) implements Answer {}

    /**
     * A request refused as the lending entry's reading refuses a body: 400, the error with no id,
     * nothing asked and no line.
     */
    record Malformed(JSONRPCError error) implements Answer {}
  }

  /**
   * Checks 4 to 6, then the offered tools as {@code {"tools":[{name, description, inputSchema}]}}.
   *
   * @param connector the connector this pod serves
   * @param entry the lending the request's secret proved: the tools lent to its borrower
   * @param borrower the airlock the request came from, with the version it stated
   * @param jwt the person's validated token
   */
  public Answer list(
      AirlockDefinition connector,
      Lent.Entry entry,
      Borrower borrower,
      Jwt jwt,
      DoorRequest request) {
    if (!admission.admitsConnector(connector, jwt)) {
      // Nothing tells them why, and nobody learns that they tried
      return listed(request, List.of());
    }
    Asked asked = asked(connector, entry, jwt);
    if (asked.error() != null) {
      return new Answer.Error(DoorErrors.toolsUnlisted(asked.error().sentence()));
    }
    return listed(request, asked.offer().tools());
  }

  /**
   * Checks 3 to 9 (Decision 2), after the one that keeps every call recordable.
   *
   * @param began when the request began, for its line
   * @throws AuditUnavailableException check 3: the buffer is full, or the pod seals and cannot have
   *     the person's key, as the airlock's entry does. Nothing is asked of anyone
   */
  public Answer call(
      AirlockDefinition connector,
      Lent.Entry entry,
      Borrower borrower,
      Jwt jwt,
      DoorRequest request,
      Instant began) {
    Principal user = Principal.of(jwt.getClaims(), identity.rolesClaim());
    String tool = request.tool();
    Map<String, Object> arguments = request.arguments();
    // First: a call whose line could not be written is never sent, nor refused with a line that
    // could not be written either. The reading already refuses arguments nested deeper than the
    // line holds; this keeps the promise whatever else could break the line, refused as the
    // reading refuses arguments that are no object, before anything is asked
    if (!auditLog.holds(
        line(
            new Caller(connector, null, user, borrower, began),
            ConnectorCallLine.Tool.failed(
                tool, arguments, toolServer, null, ConnectorError.SERVER_FAILED),
            AuditEvent.Outcome.ERROR))) {
      return new Answer.Malformed(DoorErrors.INVALID_PARAMS);
    }
    LentAdmission admitted = admission.admitConnectorCall(connector, jwt);
    Caller caller = new Caller(connector, admitted.admitted().sealingKey(), user, borrower, began);
    if (admitted.refused() != null) {
      // Judged before the exchange: the identity provider and the server never learn they tried
      refuse(caller, tool, arguments, admitted.refused());
      return answered(request, empty(tool));
    }
    Asked asked = asked(connector, entry, jwt);
    if (asked.error() != null) {
      // Never sent: no arguments on its line, and no description, the list not read
      return failed(
          caller,
          request,
          ConnectorCallLine.Tool.failed(tool, null, toolServer, null, asked.error()),
          asked.error());
    }
    Optional<Offered> found = asked.offer().find(tool);
    if (found.isEmpty()) {
      // One sentence whether the tool is unmarked, not lent, not the version's, not of the
      // protocol's shape or not listed: a borrower learns nothing of what is lent to others
      refuse(caller, tool, arguments, TOOL);
      return new Answer.Error(DoorErrors.unknownTool(tool));
    }
    // After the tool: a call the entry would never send takes nothing of the limit
    if (!limit.tryAcquire(user.sub())) {
      refuse(caller, tool, arguments, LIMIT);
      return new Answer.Error(DoorErrors.limitReached(limit.callsPerMinute()));
    }
    Offered offeredTool = found.get();
    Done done =
        tracing.tool(
            connector,
            tool,
            span -> {
              ExchangeTracing.toolServer(span, toolServer);
              return sent(asked.grant(), offeredTool, arguments, span);
            });
    record(caller, done.entry());
    return answered(request, done.result());
  }

  /** Who a call comes from, as admission let them in, and what its lines are sealed with. */
  private record Caller(
      AirlockDefinition connector,
      SealingKey key,
      Principal user,
      Borrower borrower,
      Instant began) {

    /** The line's user: the e-mail as the token sends it, its sub when it sends none. */
    String asker() {
      return user.email() != null ? user.email() : user.sub();
    }

    long durationMs() {
      return Duration.between(began, Instant.now()).toMillis();
    }
  }

  /**
   * Checks 5 and 6: the grant and the tools offered with it, or why there are none.
   *
   * @param error null when the list was read
   */
  private record Asked(Grant grant, Offer offer, ConnectorError error) {}

  /** What a call that was sent comes to: the borrower's result, and the call's entry. */
  private record Done(CallToolResult result, ConnectorCallLine.Tool entry) {}

  /** Checks 5 and 6, each in its own span under the request's. */
  private Asked asked(AirlockDefinition connector, Lent.Entry entry, Jwt jwt) {
    Held held =
        tracing.tokenExchange(span -> {
          Held kept = tokens.held(jwt.getTokenValue(), jwt.getExpiresAt());
          ExchangeTracing.outcome(
              span, kept.error() != null ? kept.error().json() : kept.kept() ? KEPT : EXCHANGED);
          return kept;
        });
    if (held.error() != null) {
      return new Asked(null, null, held.error());
    }
    return tracing.serverList(span ->
        switch (server.list(held.grant())) {
          case ListFailed failed -> {
            ExchangeTracing.outcome(span, failed.error().json());
            yield new Asked(held.grant(), null, failed.error());
          }
          case Listed listed -> {
            Offer offer = offered.offer(connector, entry.tools(), listed.tools());
            ExchangeTracing.outcome(span, LISTED);
            ExchangeTracing.tools(
                span, listed.tools().size(), offer.tools().size(), listed.pages());
            yield new Asked(held.grant(), offer, null);
          }
        });
  }

  /**
   * Check 9: the call, then the conversion of what the server answered, and the call's span told
   * what its line says. Whatever throws keeps the call's record, as a door's call does, with what
   * was sent, since the call may have gone out: what the call throws is {@code server_failed}, what
   * the conversion or the line's building throws an answer that could not be read. What broke is
   * logged by its type alone, since its message may quote the server's text.
   */
  private Done sent(Grant grant, Offered tool, Map<String, Object> arguments, Observation span) {
    Done done = called(grant, tool, arguments);
    // Told once the entry is built, so a span never counts rows of a call its line records failed
    ConnectorCallLine.Tool entry = done.entry();
    if (entry.error() != null) {
      ExchangeTracing.outcome(span, entry.error());
    } else {
      if (entry.rows() != null) {
        ExchangeTracing.rows(span, entry.rows());
      }
      if (entry.passages() != null) {
        ExchangeTracing.passages(span, entry.passages());
      }
      ExchangeTracing.outcome(span, AuditEvent.Outcome.ANSWERED.json());
    }
    return done;
  }

  /** The call and the conversion of its answer; a failed call's entry for what either throws. */
  private Done called(Grant grant, Offered tool, Map<String, Object> arguments) {
    String name = tool.name();
    Called called;
    try {
      called = server.call(grant, name, arguments);
    } catch (RuntimeException broken) {
      logBroken("the call of tool {} of tool server {} broke: {}", name, broken);
      return sentButFailed(tool, arguments, ConnectorError.SERVER_FAILED);
    }
    try {
      return converted(called, tool, arguments);
    } catch (RuntimeException broken) {
      logBroken("the answer of tool {} of tool server {} could not be read: {}", name, broken);
      return sentButFailed(tool, arguments, ConnectorError.UNREADABLE);
    }
  }

  /** A call that may have gone out and failed: what was sent and the tool as listed are kept. */
  private Done sentButFailed(Offered tool, Map<String, Object> arguments, ConnectorError error) {
    return new Done(
        failure(error),
        ConnectorCallLine.Tool.failed(
            tool.name(), arguments, toolServer, tool.descriptionHash(), error));
  }

  /** What broke, by its type alone: its message may quote the server's text. */
  private void logBroken(String message, String tool, RuntimeException broken) {
    log.warn(message, tool, toolServer, broken.getClass().getSimpleName());
  }

  /** What the server answered, converted: the borrower's result and the call's entry. */
  private Done converted(Called called, Offered tool, Map<String, Object> arguments) {
    String name = tool.name();
    Converted converted =
        switch (called) {
          case CallFailed failed -> new ConnectorResults.Failed(failed.error());
          case Answered answered -> ConnectorResults.convert(name, toolServer, answered.result());
        };
    return switch (converted) {
      case ConnectorResults.Failed failed ->
          new Done(
              failure(failed.error()),
              ConnectorCallLine.Tool.failed(
                  name, arguments, toolServer, tool.descriptionHash(), failed.error()));
      case Rows rows ->
          new Done(
              result(rows.text(), rows.structured()),
              ConnectorCallLine.Tool.rows(
                  name,
                  arguments,
                  toolServer,
                  rows.rows(),
                  rows.rowsHash(),
                  rows.truncated(),
                  tool.descriptionHash()));
      case Passages passages ->
          new Done(
              result(passages.text(), passages.structured()),
              ConnectorCallLine.Tool.passages(
                  name,
                  arguments,
                  toolServer,
                  passages.passages(),
                  passages.rowsHash(),
                  passages.truncated(),
                  tool.descriptionHash()));
    };
  }

  /** A call that failed before it was sent, at the exchange or the list: its line, its sentence. */
  private Answer failed(
      Caller caller, DoorRequest request, ConnectorCallLine.Tool entry, ConnectorError error) {
    record(caller, entry);
    return answered(request, failure(error));
  }

  /** A call's one {@code tool_call} line, answered or an error by its entry's word. */
  private void record(Caller caller, ConnectorCallLine.Tool entry) {
    AuditEvent.Outcome outcome =
        entry.error() == null ? AuditEvent.Outcome.ANSWERED : AuditEvent.Outcome.ERROR;
    tracing.finished(outcome.json(), null);
    auditLog.record(line(caller, entry, outcome), caller.key());
  }

  /** The {@code tool_call} line of a call with that entry. */
  private ConnectorCallLine line(
      Caller caller, ConnectorCallLine.Tool entry, AuditEvent.Outcome outcome) {
    AirlockDefinition connector = caller.connector();
    return new ConnectorCallLine(
        caller.began(),
        tracing.traceId(),
        connector.spaceId(),
        connector.id(),
        connector.version(),
        connector.revision(),
        caller.asker(),
        caller.user().azp(),
        caller.borrower(),
        toolServer,
        outcome,
        List.of(entry),
        caller.durationMs());
  }

  /** A call refused at the entry: one {@code refusal} line with its reason and what was asked. */
  private void refuse(Caller caller, String tool, Map<String, Object> arguments, String reason) {
    tracing.finished(AuditEvent.Outcome.REFUSED.json(), null);
    AirlockDefinition connector = caller.connector();
    auditLog.record(
        AuditEvent.connectorRefusal(
            caller.began(),
            tracing.traceId(),
            connector.spaceId(),
            connector.id(),
            connector.version(),
            connector.revision(),
            caller.asker(),
            caller.user().azp(),
            caller.borrower(),
            toolServer,
            tool,
            arguments,
            reason,
            caller.durationMs()),
        caller.key());
  }

  /** The connector's empty result (Decision 14), as a server's answer with nothing left reads. */
  private CallToolResult empty(String tool) {
    String text = ConnectorResults.empty(tool, toolServer);
    return result(text, JSON.readValue(text, OBJECT));
  }

  /** A result as the borrower reads any call's: the text and its parse. */
  private static CallToolResult result(String text, Map<String, Object> structured) {
    return CallToolResult.builder()
        .addTextContent(text)
        .structuredContent(structured)
        .isError(false)
        .build();
  }

  /** A failed call's result: the entry's fixed sentence, never the server's text. */
  private static CallToolResult failure(ConnectorError error) {
    return CallToolResult.builder().addTextContent(error.sentence()).isError(true).build();
  }

  private static Answer answered(DoorRequest request, CallToolResult result) {
    return new Answer.Json(DoorConfig.Door.answered(request, result));
  }

  /**
   * The list's response: each tool's name, description and input schema as the server gave them,
   * the schema written from the very node it was listed as, never changed, since the tool's
   * description hash was taken over it.
   */
  private static Answer listed(DoorRequest request, List<Offered> tools) {
    List<Map<String, Object>> written =
        tools.stream()
            .map(tool -> {
              Map<String, Object> one = new LinkedHashMap<>();
              one.put("name", tool.name());
              one.put("description", tool.description());
              one.put("inputSchema", tool.inputSchema());
              return one;
            })
            .toList();
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("jsonrpc", "2.0");
    response.put("id", request.id());
    response.put("result", Map.of("tools", written));
    return new Answer.Json(JSON.writeValueAsString(response));
  }
}
