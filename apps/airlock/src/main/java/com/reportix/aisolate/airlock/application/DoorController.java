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
import com.reportix.aisolate.airlock.infrastructure.door.DoorTransport;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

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

  /** A request's bound, in bytes: a call's arguments, not a document. */
  public static final int MAX_BODY_BYTES = 65_536;

  /** The methods the door serves; every other is not found. */
  private static final Set<String> SERVED = Set.of("initialize", "tools/list", "tools/call");

  /** The methods that need the version's tools listed. */
  private static final Set<String> LISTING = Set.of("tools/list", "tools/call");

  /** The one notification the door passes on; any other is taken and ignored. */
  private static final String INITIALIZED = "notifications/initialized";

  /** A call's refusals after admission, as their lines name them. */
  private static final String TOOL = "tool";

  private static final String LIMIT = "limit";

  /** The door's own bodies, null id included, whatever the pod's mapper is set to leave out. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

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
    byte[] bytes = readAtMost(http, MAX_BODY_BYTES);
    if (bytes == null) {
      return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
          .body(
              ProblemDetail.forStatusAndDetail(
                  HttpStatus.CONTENT_TOO_LARGE, "the body is over " + MAX_BODY_BYTES + " bytes"));
    }
    // A 2026-07-28 client's probe names its era here: refused, it falls back to the handshake
    if (protocolVersion != null && !DoorTransport.PROTOCOL_VERSIONS.contains(protocolVersion)) {
      return jsonRpc(
          HttpStatus.BAD_REQUEST, null, DoorErrors.unsupportedProtocolVersion(protocolVersion));
    }
    DoorRequest request;
    try {
      request = DoorRequest.parse(DoorRequest.text(bytes));
    } catch (DoorRequest.Malformed malformed) {
      return jsonRpc(HttpStatus.valueOf(malformed.status()), null, malformed.error());
    }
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
              throw new Broken();
            }
          });
    } catch (Broken broken) {
      return ResponseEntity.internalServerError()
          .body(ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR));
    }
  }

  /** An admitted request's answer, in the order the class says. */
  private ResponseEntity<?> answer(Admitted admitted, Jwt jwt, DoorRequest request, Instant began) {
    DoorCaller caller =
        new DoorCaller(
            admitted,
            Principal.of(jwt.getClaims(), identity.rolesClaim()),
            began,
            request.arguments());
    DoorConfig.Door door = doors.of(admitted.airlock());
    String unlisted = door.addTools();
    if (request.notification()) {
      if (INITIALIZED.equals(request.method())) {
        door.notification(caller, request.method());
      }
      return ResponseEntity.accepted().build();
    }
    if (!SERVED.contains(request.method())) {
      return jsonRpc(HttpStatus.OK, request.id(), DoorErrors.methodNotFound(request.method()));
    }
    if (unlisted != null && LISTING.contains(request.method())) {
      return jsonRpc(HttpStatus.OK, request.id(), DoorErrors.toolsUnlisted(unlisted));
    }
    if (DoorRequest.TOOLS_CALL.equals(request.method())) {
      if (!door.serves(request.tool())) {
        calls.refuse(caller, request.tool(), request.arguments(), TOOL);
        return jsonRpc(HttpStatus.OK, request.id(), DoorErrors.unknownTool(request.tool()));
      }
      // After the tool: a call the door would never relay takes nothing of the limit
      if (!limit.tryAcquire(caller.user().sub())) {
        calls.refuse(caller, request.tool(), request.arguments(), LIMIT);
        return jsonRpc(
            HttpStatus.OK, request.id(), DoorErrors.limitReached(limit.callsPerMinute()));
      }
    }
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .body(door.answer(caller, request));
  }

  /**
   * An admitted request the door failed to answer, for a reason already logged: its message is
   * fixed and it carries no trace, so the span that records it holds nothing of the request.
   */
  private static final class Broken extends RuntimeException {
    Broken() {
      super("the door failed", null, false, false);
    }
  }

  /**
   * The body, or null when it is longer than {@code max}: read no further than one byte past it, so
   * a body too long costs the pod that much and no more.
   */
  private static byte[] readAtMost(HttpServletRequest http, int max) throws IOException {
    if (http.getContentLengthLong() > max) {
      return null;
    }
    byte[] read = http.getInputStream().readNBytes(max + 1);
    return read.length > max ? null : read;
  }

  private static ResponseEntity<String> jsonRpc(HttpStatus status, Object id, JSONRPCError error) {
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_JSON)
        .body(JSON.writeValueAsString(DoorErrors.response(id, error)));
  }
}
