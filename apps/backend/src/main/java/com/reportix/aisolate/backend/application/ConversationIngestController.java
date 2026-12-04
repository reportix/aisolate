package com.reportix.aisolate.backend.application;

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
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * A pod's two calls for a person's conversation: the open, with its version's ingest token and the
 * person's token, and the append, with the ingest token and the ticket the open gave. No user calls
 * either, so neither has an AIsolate UI role: {@link ConversationService} checks the tokens and the
 * ticket, in the contract's order (C2, C4). Served on the ingest port alone ({@link
 * AuditIngestPort}); neither answer may be kept by a cache.
 */
@RestController
@RequiredArgsConstructor
public class ConversationIngestController {

  private static final String BEARER = "Bearer ";

  private final ConversationService conversations;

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
