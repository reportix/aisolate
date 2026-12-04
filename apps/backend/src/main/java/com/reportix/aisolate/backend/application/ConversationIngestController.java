package com.reportix.aisolate.backend.application;

import com.reportix.aisolate.backend.domain.conversation.ConversationException;
import com.reportix.aisolate.backend.domain.conversation.ConversationHistoryService;
import com.reportix.aisolate.backend.domain.conversation.ConversationHistoryService.Asked;
import com.reportix.aisolate.backend.domain.conversation.ConversationService;
import com.reportix.aisolate.backend.infrastructure.audit.AuditIngestPort;
import com.reportix.aisolate.backend.infrastructure.security.UserTokens;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A pod's calls for a person's conversations: the open, with its version's ingest token and the
 * person's token; the append, with the ingest token and the ticket the open gave; and the person's
 * history (H5), list, read, delete one and delete all, with the ingest token and the person's token
 * as the open. No user calls any of them, so none has an AIsolate UI role: {@link
 * ConversationService} and {@link ConversationHistoryService} check the tokens and the ticket, in
 * the contracts' order (C2, C4, H5). Served on the ingest port alone ({@link AuditIngestPort}); no
 * answer, refusals included, may be kept by a cache.
 *
 * <p>The history's parameters are all optional text, so that the service judges each in its
 * contract's order: a value Spring refused would answer before the token is looked at.
 */
@RestController
@RequiredArgsConstructor
public class ConversationIngestController {

  private static final String BEARER = "Bearer ";

  private static final String HISTORY = AuditIngestPort.CONVERSATIONS_PATH + "/{space}/{airlock}";

  private final ConversationService conversations;
  private final ConversationHistoryService history;

  @PostMapping(AuditIngestPort.CONVERSATIONS_PATH + "/open")
  public ResponseEntity<ConversationService.Opened> open(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestHeader(name = UserTokens.HEADER, required = false) String userToken,
      HttpServletRequest request)
      throws IOException {
    ConversationService.Opened opened =
        conversations.open(
            bearer(authorization), userToken, body(request, ConversationService.MAX_BODY_BYTES));
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(opened);
  }

  @PostMapping(AuditIngestPort.CONVERSATIONS_PATH + "/exchanges")
  public ResponseEntity<Map<String, Long>> append(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      HttpServletRequest request)
      throws IOException {
    ConversationService.Appended appended =
        conversations.append(bearer(authorization), body(request, conversations.appendBodyLimit()));
    return ResponseEntity.status(appended.repeat() ? HttpStatus.OK : HttpStatus.CREATED)
        .cacheControl(CacheControl.noStore())
        .body(Map.of("position", appended.position()));
  }

  /** The person's conversations in that airlock, newest first. */
  @GetMapping(HISTORY)
  public ResponseEntity<ConversationHistoryService.Listing> list(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestHeader(name = UserTokens.HEADER, required = false) String userToken,
      @PathVariable String space,
      @PathVariable String airlock,
      @RequestParam(required = false) String version,
      @RequestParam(required = false) String limit,
      @RequestParam(required = false) String cursor) {
    Asked asked = new Asked(bearer(authorization), userToken, space, airlock, version);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(history.list(asked, limit, cursor));
  }

  /** One conversation's exchanges, oldest first. */
  @GetMapping(HISTORY + "/{id}")
  public ResponseEntity<ConversationHistoryService.Read> read(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestHeader(name = UserTokens.HEADER, required = false) String userToken,
      @PathVariable String space,
      @PathVariable String airlock,
      @PathVariable String id,
      @RequestParam(required = false) String version,
      @RequestParam(required = false) String limit,
      @RequestParam(required = false) String cursor) {
    Asked asked = new Asked(bearer(authorization), userToken, space, airlock, version);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(history.read(asked, id, limit, cursor));
  }

  @DeleteMapping(HISTORY + "/{id}")
  public ResponseEntity<Void> delete(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestHeader(name = UserTokens.HEADER, required = false) String userToken,
      @PathVariable String space,
      @PathVariable String airlock,
      @PathVariable String id,
      @RequestParam(required = false) String version) {
    history.delete(new Asked(bearer(authorization), userToken, space, airlock, version), id);
    return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
  }

  @DeleteMapping(HISTORY)
  public ResponseEntity<Void> deleteAll(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestHeader(name = UserTokens.HEADER, required = false) String userToken,
      @PathVariable String space,
      @PathVariable String airlock,
      @RequestParam(required = false) String version) {
    history.deleteAll(new Asked(bearer(authorization), userToken, space, airlock, version));
    return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
  }

  /**
   * These calls' refusals as {@code GlobalExceptionHandler} words them, a fixed sentence or a
   * field's name, and with {@code no-store} as their answers have it: here, ahead of the advice,
   * which answers the API's refusals as well.
   */
  @ExceptionHandler(ConversationException.class)
  ResponseEntity<ProblemDetail> refused(ConversationException e) {
    return ResponseEntity.status(e.getStatus())
        .cacheControl(CacheControl.noStore())
        .body(ProblemDetail.forStatusAndDetail(e.getStatus(), e.getMessage()));
  }

  private static String bearer(String authorization) {
    return authorization != null && authorization.startsWith(BEARER)
        ? authorization.substring(BEARER.length()).strip()
        : null;
  }

  /**
   * One byte past the most the service reads of that call, so that it tells a body too large; the
   * rest is never held. Read whatever its content type: a 415 or a 400 of Spring's would answer
   * before the token is looked at, and the order of the checks is the contract's.
   */
  private static byte[] body(HttpServletRequest request, int limit) throws IOException {
    return request.getInputStream().readNBytes(limit + 1);
  }
}
