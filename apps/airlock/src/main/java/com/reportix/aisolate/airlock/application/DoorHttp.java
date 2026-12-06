package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.door.DoorErrors;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
import com.reportix.aisolate.airlock.infrastructure.door.DoorTransport;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the door and the lending entry share of HTTP, so the two answer alike: the body read within
 * its bound, the protocol header and the JSON-RPC message, before anything else is asked of a
 * request; the methods both serve; the answers each writes itself; and the 500 of a request that
 * broke past its checks.
 */
final class DoorHttp {

  /** A request's bound, in bytes: a call's arguments, not a document. */
  static final int MAX_BODY_BYTES = 65_536;

  /** The methods served; every other is not found. */
  static final Set<String> SERVED = Set.of("initialize", "tools/list", "tools/call");

  static final String TOOLS_LIST = "tools/list";

  /** A call's refusals after admission, as their lines name them. */
  static final String TOOL = "tool";

  static final String LIMIT = "limit";

  /** The bodies written here, null id included, whatever the pod's mapper is set to leave out. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** A request as read, or the answer that refuses it; exactly one of the two. */
  record Read(DoorRequest request, ResponseEntity<?> refusal) {}

  /**
   * The body's bound (413), the protocol header (400) and the message itself (400), in that order,
   * each answered with no line, since nothing of the request is looked at before.
   */
  static Read read(HttpServletRequest http, String protocolVersion) throws IOException {
    byte[] bytes = readAtMost(http, MAX_BODY_BYTES);
    if (bytes == null) {
      return new Read(
          null,
          ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
              .body(
                  ProblemDetail.forStatusAndDetail(
                      HttpStatus.CONTENT_TOO_LARGE,
                      "the body is over " + MAX_BODY_BYTES + " bytes")));
    }
    // A 2026-07-28 client's probe names its era here: refused, it falls back to the handshake
    if (protocolVersion != null && !DoorTransport.PROTOCOL_VERSIONS.contains(protocolVersion)) {
      return new Read(
          null,
          jsonRpc(
              HttpStatus.BAD_REQUEST,
              null,
              DoorErrors.unsupportedProtocolVersion(protocolVersion)));
    }
    try {
      return new Read(DoorRequest.parse(DoorRequest.text(bytes)), null);
    } catch (DoorRequest.Malformed malformed) {
      return new Read(
          null, jsonRpc(HttpStatus.valueOf(malformed.status()), null, malformed.error()));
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

  /** A JSON-RPC error written here, not by the SDK's server. */
  static ResponseEntity<String> jsonRpc(HttpStatus status, Object id, JSONRPCError error) {
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_JSON)
        .body(JSON.writeValueAsString(DoorErrors.response(id, error)));
  }

  /** An answer the SDK's server wrote, as it wrote it. */
  static ResponseEntity<String> answered(String json) {
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(json);
  }

  /** The 500 of a request that broke past its checks: a bug, already logged by its type. */
  static ResponseEntity<ProblemDetail> broken() {
    return ResponseEntity.internalServerError()
        .body(ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR));
  }

  /**
   * A request that failed to be answered, for a reason already logged: its message is fixed and it
   * carries no trace, so the span that records it holds nothing of the request.
   */
  static final class Broken extends RuntimeException {
    Broken(String what) {
      super(what + " failed", null, false, false);
    }
  }

  private DoorHttp() {}
}
