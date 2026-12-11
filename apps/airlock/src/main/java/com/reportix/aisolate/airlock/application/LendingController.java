package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.airlock.AuditUnavailableException;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.Borrower;
import com.reportix.aisolate.airlock.domain.connector.ConnectorEntry;
import com.reportix.aisolate.airlock.domain.door.DoorCaller;
import com.reportix.aisolate.airlock.domain.door.DoorCalls;
import com.reportix.aisolate.airlock.domain.door.DoorErrors;
import com.reportix.aisolate.airlock.domain.door.DoorLimit;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
import com.reportix.aisolate.airlock.infrastructure.door.DoorConfig;
import com.reportix.aisolate.airlock.infrastructure.lending.LendingGate;
import com.reportix.aisolate.airlock.infrastructure.lending.LendingPort;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The lending entry: the tools this version lends to a borrowing airlock, for the person its pod
 * asks for, through MCP's streamable HTTP, stateless, as the door serves its own. It exists with
 * the lending port alone, and answers the handshake, {@code tools/list} and {@code tools/call};
 * nothing else runs, no model and no handler.
 *
 * <p>In this order, each step ending the request where it refuses. Before this controller: the
 * port's filter answers the lending port's 404 for a request whose secret proves no borrower and
 * for a pod that lends from no version, before the token is read; then the token (401), the method
 * (405) and the body's type (415), as at the door. Here: 1, the borrower the secret proves and the
 * version lent from, asked again so this controller holds without the filter (the same 404, no
 * line); 2, the version the borrowing pod states, given once and a version's label (400, no line);
 * 3, the body's bound (413), the protocol header (400) and the message (400), as at the door, no
 * line; 4, a notification, 202, nothing asked; 5, a method other than the three ({@code -32601}, no
 * line); 6, the handshake, from a door with no tool; 7, a list, the tools lent to the borrower that
 * the version and its MCP server list, in the lending's order, or none for a person the lending
 * airlock does not admit, whose list asks the MCP server nothing ({@code -32603} when the listing
 * fails, no line); for a call, 8, the buffer (503), the person's audit key (503), then the person
 * by the lending form of gate 2, a refused person answered with the MCP server's silent deny after
 * one {@code refusal} line; 9, the listing ({@code -32603}, no line); 10, the tool, which must be
 * lent to the borrower and listed ({@code -32602}, one line); 11, the person's limit, the door's
 * own, counted with their calls through the door ({@code -32000}, one line); 12, the version's MCP
 * server, which the SDK runs on this thread and whose calls {@link DoorCalls} relays with the
 * borrower's mark and records. Steps 4 to 12 run in the request's {@code lending} span. Anything
 * else that fails once the body is read is a bug: a 500 problem document, the failure logged by its
 * type alone.
 *
 * <p>A connector lends too, its tool server's read-only tools: steps 1 to 6 are the same, the
 * handshake answered from a door with no tool, asking nobody; its list and its calls go to {@link
 * ConnectorEntry}, which runs the connector's checks in its own order (for a call, one whose line
 * could not be written, refused as step 3 refuses a body, then the buffer and the person's key, the
 * person, the exchange, the tool server's list, the tool, the limit, the call), and whose answers
 * this controller writes as it writes its own. Arguments nested deeper than a call's line holds
 * never reach it: step 3's reading refuses them ({@link DoorRequest#MAX_ARGUMENTS_DEPTH}).
 *
 * <p>The lending airlock's {@code callers} and {@code toolCallers} are never read: the borrowing
 * airlock stands where they would. The secret never reaches a log line, a span, an exception or the
 * request's attributes: the gate keeps the entry it proves, never the value.
 */
@RestController
@Conditional(LendingPort.DirectorySet.class)
@RequiredArgsConstructor
@Slf4j
public class LendingController {

  /** What a request is told without a label: the stated version goes readable on its lines. */
  static final String NO_VERSION = LendingGate.VERSION_HEADER + " is required: a version's label";

  private final LendingGate gate;
  private final AirlockAdmissionService admission;
  private final IdentityProperties identity;
  private final DoorConfig.Doors doors;
  private final DoorCalls calls;
  private final DoorLimit limit;
  private final ExchangeTracing tracing;

  /** A connector's entry: present on a connector's pod alone. */
  private final ObjectProvider<ConnectorEntry> connectors;

  @PostMapping(value = LendingGate.PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<?> lending(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader(name = "MCP-Protocol-Version", required = false) String protocolVersion,
      HttpServletRequest http,
      HttpServletResponse response)
      throws IOException {
    Instant began = Instant.now();
    Optional<Lent.Entry> proven = gate.proven(http);
    Optional<AirlockDefinition> lender = admission.lender();
    if (proven.isEmpty() || lender.isEmpty()) {
      LendingGate.notFound(response);
      return null;
    }
    String stated = statedVersion(http);
    if (stated == null) {
      return ResponseEntity.badRequest()
          .body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, NO_VERSION));
    }
    Lent.Entry entry = proven.get();
    // Only now: a borrower's version is a label, so it can go readable on a line
    Borrower borrower = new Borrower(entry.space(), entry.airlock(), stated);
    DoorHttp.Read read = DoorHttp.read(http, protocolVersion);
    if (read.refusal() != null) {
      return read.refusal();
    }
    AirlockDefinition lending = lender.get();
    try {
      return tracing.lending(
          lending.spaceId(),
          lending.id(),
          lending.version(),
          borrower.airlock(),
          () -> {
            try {
              return answer(lending, entry, borrower, jwt, read.request(), began);
            } catch (AuditUnavailableException unavailable) {
              // Step 8's 503, or a connector's call's: no lent call without its record
              throw unavailable;
            } catch (RuntimeException broken) {
              // An entry that broke its contract: a bug. Logged here by its class alone, as at the
              // door: its message could quote what the call held
              log.error(
                  "the lending entry of {}/{}/{} failed: {}",
                  lending.spaceId(),
                  lending.id(),
                  lending.version(),
                  broken.getClass().getSimpleName());
              throw new DoorHttp.Broken("the lending entry");
            }
          });
    } catch (DoorHttp.Broken broken) {
      return DoorHttp.broken();
    }
  }

  /** Steps 4 to 12; a connector's list and call, its entry's. */
  private ResponseEntity<?> answer(
      AirlockDefinition lender,
      Lent.Entry entry,
      Borrower borrower,
      Jwt jwt,
      DoorRequest request,
      Instant began) {
    if (request.notification()) {
      return ResponseEntity.accepted().build();
    }
    if (!DoorHttp.SERVED.contains(request.method())) {
      return DoorHttp.jsonRpc(
          HttpStatus.OK, request.id(), DoorErrors.methodNotFound(request.method()));
    }
    if (lender.connector() != null && !DoorRequest.INITIALIZE.equals(request.method())) {
      ConnectorEntry connector = connectors.getIfAvailable();
      if (connector == null) {
        // The start refuses a connector's pod without its tool server, which makes the entry
        throw new IllegalStateException("a connector's pod without its entry");
      }
      return written(
          request,
          DoorHttp.TOOLS_LIST.equals(request.method())
              ? connector.list(lender, entry, borrower, jwt, request)
              : connector.call(lender, entry, borrower, jwt, request, began));
    }
    Principal user = Principal.of(jwt.getClaims(), identity.rolesClaim());
    return switch (request.method()) {
      case DoorRequest.INITIALIZE ->
          DoorHttp.answered(
              doors.lent(lender, List.of()).answer(lister(lender, user, borrower, began), request));
      case DoorHttp.TOOLS_LIST -> list(lender, entry, borrower, jwt, user, request, began);
      default -> call(lender, entry, borrower, jwt, user, request, began);
    };
  }

  /** A connector's answer, as this controller writes its own. */
  private static ResponseEntity<?> written(DoorRequest request, ConnectorEntry.Answer answer) {
    return switch (answer) {
      case ConnectorEntry.Answer.Json json -> DoorHttp.answered(json.body());
      case ConnectorEntry.Answer.Error error ->
          DoorHttp.jsonRpc(HttpStatus.OK, request.id(), error.error());
      // As step 3 refuses a body it cannot read: no id, no line
      case ConnectorEntry.Answer.Malformed malformed ->
          DoorHttp.jsonRpc(HttpStatus.BAD_REQUEST, null, malformed.error());
    };
  }

  /** Step 7: a list leaves no line, so it asks neither the buffer nor the key. */
  private ResponseEntity<?> list(
      AirlockDefinition lender,
      Lent.Entry entry,
      Borrower borrower,
      Jwt jwt,
      Principal user,
      DoorRequest request,
      Instant began) {
    DoorConfig.Door door =
        doors.lent(lender, admission.admitsLent(lender, jwt) ? entry.tools() : List.of());
    String unlisted = door.addTools();
    if (unlisted != null) {
      return DoorHttp.jsonRpc(HttpStatus.OK, request.id(), DoorErrors.toolsUnlisted(unlisted));
    }
    return DoorHttp.answered(door.answer(lister(lender, user, borrower, began), request));
  }

  /** Steps 8 to 12. */
  private ResponseEntity<?> call(
      AirlockDefinition lender,
      Lent.Entry entry,
      Borrower borrower,
      Jwt jwt,
      Principal user,
      DoorRequest request,
      Instant began) {
    AirlockAdmissionService.LentAdmission admitted = admission.admitLentCall(lender, jwt);
    DoorCaller caller =
        new DoorCaller(admitted.admitted(), user, began, request.arguments(), borrower);
    if (admitted.refused() != null) {
      // Judged before the tool: a person refused learns nothing of what is lent
      return DoorHttp.answered(
          DoorConfig.Door.answered(
              request,
              calls.refuseSilently(
                  caller, request.tool(), request.arguments(), admitted.refused())));
    }
    DoorConfig.Door door = doors.lent(lender, entry.tools());
    String unlisted = door.addTools();
    if (unlisted != null) {
      return DoorHttp.jsonRpc(HttpStatus.OK, request.id(), DoorErrors.toolsUnlisted(unlisted));
    }
    if (!door.serves(request.tool())) {
      // One sentence whether the tool is lent to another airlock, unlisted by the version or by
      // its server: a borrower learns nothing of what is lent to others
      calls.refuse(caller, request.tool(), request.arguments(), DoorHttp.TOOL);
      return DoorHttp.jsonRpc(HttpStatus.OK, request.id(), DoorErrors.unknownTool(request.tool()));
    }
    // After the tool: a call the entry would never relay takes nothing of the limit
    if (!limit.tryAcquire(user.sub())) {
      calls.refuse(caller, request.tool(), request.arguments(), DoorHttp.LIMIT);
      return DoorHttp.jsonRpc(
          HttpStatus.OK, request.id(), DoorErrors.limitReached(limit.callsPerMinute()));
    }
    return DoorHttp.answered(door.answer(caller, request));
  }

  /**
   * Who a handshake or a list comes from: nothing of it is read, and it leaves no line, so it holds
   * no key.
   */
  private static DoorCaller lister(
      AirlockDefinition lender, Principal user, Borrower borrower, Instant began) {
    return new DoorCaller(new Admitted(lender, null), user, began, null, borrower);
  }

  /** The version the borrowing pod states: given once and a version's label, else null. */
  private static String statedVersion(HttpServletRequest http) {
    List<String> fields = Collections.list(http.getHeaders(LendingGate.VERSION_HEADER));
    return fields.size() == 1 && Names.VERSION_LABEL.matcher(fields.getFirst()).matches()
        ? fields.getFirst()
        : null;
  }
}
