package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.infrastructure.conversation.BackendConversations;
import com.reportix.aisolate.airlock.infrastructure.conversation.ConversationsFactory;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A person's own conversations in the version this pod serves (H4), beside its chat endpoint: the
 * list, one conversation's exchanges, the delete of one and of all. The person is the token's
 * {@code sub}, which the backend reads from the token itself: no parameter names anyone.
 *
 * <p>In this order, the first that fails answers: a valid token (Spring Security's 401); {@code
 * limit} and {@code cursor} (400, the limit first); the version, in that space and no gateway,
 * which keeps no conversations (404); admission, as a question's, without its audit line (403); the
 * airlock keeps conversations and the pod has the backend's URL (404); the id of a request that
 * names one (404). Only then is the backend asked (H5), and its answer relayed (H6). No handler
 * runs and the model is not asked. Every answer, refusals included, carries {@code no-store}: the
 * pod's own here, Spring Security's on its 401 and on the 403 and 404 of admission.
 */
@RestController
@RequiredArgsConstructor
public class ConversationHistoryController {

  /** The person's conversations in an airlock version. */
  public static final String CONVERSATIONS =
      "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/conversations";

  /** One of them. */
  public static final String CONVERSATION = CONVERSATIONS + "/{id}";

  /** A page's size as the backend reads it: 1 to 100, never with a leading zero. */
  private static final Pattern LIMIT = Pattern.compile("[1-9][0-9]{0,2}");

  private static final int MAX_LIMIT = 100;

  /** Where a page starts, the backend's own opaque text: base64url without its padding. */
  private static final Pattern CURSOR = Pattern.compile("[A-Za-z0-9_-]{1,200}");

  private static final Pattern ID = Pattern.compile(ChatController.CONVERSATION_ID);

  /** The conversation of every request that named none. */
  private static final String DEFAULT = "default";

  private final AirlockAdmissionService airlockAdmission;
  private final ConversationsFactory conversations;

  @GetMapping(CONVERSATIONS)
  public ResponseEntity<?> list(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @RequestParam(required = false) String limit,
      @RequestParam(required = false) String cursor,
      @AuthenticationPrincipal Jwt jwt) {
    return serve("GET", spaceId, airlockId, version, jwt, null, limit, cursor);
  }

  @GetMapping(CONVERSATION)
  public ResponseEntity<?> read(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @PathVariable String id,
      @RequestParam(required = false) String limit,
      @RequestParam(required = false) String cursor,
      @AuthenticationPrincipal Jwt jwt) {
    return serve("GET", spaceId, airlockId, version, jwt, id, limit, cursor);
  }

  /** Takes no limit and no cursor: keys of its query are ignored, as any key nobody reads. */
  @DeleteMapping(CONVERSATION)
  public ResponseEntity<?> delete(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @PathVariable String id,
      @AuthenticationPrincipal Jwt jwt) {
    return serve("DELETE", spaceId, airlockId, version, jwt, id, null, null);
  }

  @DeleteMapping(CONVERSATIONS)
  public ResponseEntity<?> deleteAll(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @AuthenticationPrincipal Jwt jwt) {
    return serve("DELETE", spaceId, airlockId, version, jwt, null, null, null);
  }

  /**
   * H4 from its second check on, the token being valid. A key given twice is one value to Spring,
   * the two joined by a comma, which no limit and no cursor holds: refused, neither value taken.
   *
   * @param id the conversation a request names; null for the list and the delete of all
   */
  private ResponseEntity<?> serve(
      String method,
      String spaceId,
      String airlockId,
      String version,
      Jwt jwt,
      String id,
      String limit,
      String cursor) {
    if (limit != null
        && !(LIMIT.matcher(limit).matches() && Integer.parseInt(limit) <= MAX_LIMIT)) {
      return refused(HttpStatus.BAD_REQUEST, "limit");
    }
    if (cursor != null && !CURSOR.matcher(cursor).matches()) {
      return refused(HttpStatus.BAD_REQUEST, "cursor");
    }
    // 404 then 403, thrown as a question's are, and answered alike
    AirlockDefinition airlock = airlockAdmission.admitToHistory(spaceId, airlockId, version, jwt);
    Optional<BackendConversations> backend =
        airlock.keepsConversations() ? conversations.backend() : Optional.empty();
    if (backend.isEmpty()) {
      return refused(HttpStatus.NOT_FOUND, "no conversation history");
    }
    // Checked before it goes into the backend's URL: an id that is none names no conversation
    if (id != null && !id.equals(DEFAULT) && !ID.matcher(id).matches()) {
      return refused(HttpStatus.NOT_FOUND, "no such conversation");
    }
    BackendConversations.Relayed relayed =
        backend.get().history(method, airlock, jwt, id, limit, cursor);
    return switch (relayed.status()) {
      case 200 ->
          ResponseEntity.ok()
              .cacheControl(CacheControl.noStore())
              .contentType(MediaType.APPLICATION_JSON)
              .body(relayed.body());
      case 204 -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
      // The backend refused the cursor: the pod checked the limit and the id, not what a cursor
      // decodes to
      case 400 -> refused(HttpStatus.BAD_REQUEST, "cursor");
      case 401 -> refused(HttpStatus.UNAUTHORIZED, "token refused");
      case 404 -> refused(HttpStatus.NOT_FOUND, "no such conversation");
      default -> refused(HttpStatus.SERVICE_UNAVAILABLE, "conversation history unavailable");
    };
  }

  /** A problem document of the pod's own, as the exception handler writes one, kept by no cache. */
  private static ResponseEntity<ProblemDetail> refused(HttpStatus status, String detail) {
    return ResponseEntity.status(status)
        .cacheControl(CacheControl.noStore())
        .body(ProblemDetail.forStatusAndDetail(status, detail));
  }
}
