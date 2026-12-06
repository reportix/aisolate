package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.door.DoorCaller;
import com.reportix.aisolate.airlock.domain.door.DoorCalls;
import com.reportix.aisolate.airlock.domain.door.DoorErrors;
import com.reportix.aisolate.airlock.domain.door.DoorLimit;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
import com.reportix.aisolate.airlock.infrastructure.door.DoorConfig;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The door to an airlock version's tools: MCP's streamable HTTP, stateless, at the handshake era's
 * protocol versions, for the OAuth clients the airlock names as its tool callers. It answers the
 * handshake, {@code tools/list} and {@code tools/call}; nothing else runs, no model and no handler.
 *
 * <p>In this order: the token (401, before this controller); the body (415 before it, then 413 and
 * 400 here: no line); the buffer (503), the version, which must name tool callers (404), the
 * person's audit key (503) and admission (403, one line), all in {@link
 * AirlockAdmissionService#admitToTools}; the method ({@code -32601}, no line); for a call, its
 * tool, which the door must serve ({@code -32602}, one line), and the person's limit ({@code
 * -32000}, one line); then the version's MCP server, which the SDK runs on this thread and whose
 * calls {@link DoorCalls} relays and records. A request that is a notification is answered 202,
 * with no body. Anything else that fails once the request is admitted is a bug: a 500 problem
 * document, the failure logged by its type alone.
 */
@RestController
@RequiredArgsConstructor
@Slf4j
public class DoorController {

  public static final String PATH =
      "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/mcp";

  /** The methods that need the version's tools listed. */
  private static final Set<String> LISTING = Set.of(DoorHttp.TOOLS_LIST, DoorRequest.TOOLS_CALL);

  /** The one notification the door passes on; any other is taken and ignored. */
  private static final String INITIALIZED = "notifications/initialized";

  private final AirlockAdmissionService airlockAdmission;
  private final IdentityProperties identity;
  private final DoorConfig.Doors doors;
  private final DoorCalls calls;
  private final DoorLimit limit;
  private final ExchangeTracing tracing;

  @PostMapping(value = PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<?> door(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader(name = "MCP-Protocol-Version", required = false) String protocolVersion,
      HttpServletRequest http)
      throws IOException {
    Instant began = Instant.now();
    DoorHttp.Read read = DoorHttp.read(http, protocolVersion);
    if (read.refusal() != null) {
      return read.refusal();
    }
    DoorRequest request = read.request();
    try {
      return tracing.door(
          spaceId,
          airlockId,
          version,
          () -> {
            Admitted admitted =
                airlockAdmission.admitToTools(spaceId, airlockId, version, jwt, request);
            try {
              return answer(admitted, jwt, request, began);
            } catch (RuntimeException broken) {
              // A door that broke its contract: a bug. Logged here by its class alone, as at the
              // chat: its message could quote what the call held, and the servlet container would
              // log the message with the trace. Its span records the fixed one
              log.error(
                  "the door of {}/{}/{} failed: {}",
                  spaceId,
                  airlockId,
                  version,
                  broken.getClass().getSimpleName());
              throw new DoorHttp.Broken("the door");
            }
          });
    } catch (DoorHttp.Broken broken) {
      return DoorHttp.broken();
    }
  }

  /** An admitted request's answer, in the order the class says. */
  private ResponseEntity<?> answer(Admitted admitted, Jwt jwt, DoorRequest request, Instant began) {
    DoorCaller caller =
        new DoorCaller(
            admitted,
            Principal.of(jwt.getClaims(), identity.rolesClaim()),
            began,
            request.arguments(),
            null);
    DoorConfig.Door door = doors.of(admitted.airlock());
    String unlisted = door.addTools();
    if (request.notification()) {
      if (INITIALIZED.equals(request.method())) {
        door.notification(caller, request.method());
      }
      return ResponseEntity.accepted().build();
    }
    if (!DoorHttp.SERVED.contains(request.method())) {
      return DoorHttp.jsonRpc(
          HttpStatus.OK, request.id(), DoorErrors.methodNotFound(request.method()));
    }
    if (unlisted != null && LISTING.contains(request.method())) {
      return DoorHttp.jsonRpc(HttpStatus.OK, request.id(), DoorErrors.toolsUnlisted(unlisted));
    }
    if (DoorRequest.TOOLS_CALL.equals(request.method())) {
      if (!door.serves(request.tool())) {
        calls.refuse(caller, request.tool(), request.arguments(), DoorHttp.TOOL);
        return DoorHttp.jsonRpc(
            HttpStatus.OK, request.id(), DoorErrors.unknownTool(request.tool()));
      }
      // After the tool: a call the door would never relay takes nothing of the limit
      if (!limit.tryAcquire(caller.user().sub())) {
        calls.refuse(caller, request.tool(), request.arguments(), DoorHttp.LIMIT);
        return DoorHttp.jsonRpc(
            HttpStatus.OK, request.id(), DoorErrors.limitReached(limit.callsPerMinute()));
      }
    }
    return DoorHttp.answered(door.answer(caller, request));
  }
}
