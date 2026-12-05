package com.reportix.aisolate.airlock.infrastructure.handler;

import com.reportix.aisolate.airlock.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.airlock.domain.airlock.AuditUnavailableException;
import com.reportix.aisolate.airlock.domain.airlock.ForbiddenException;
import com.reportix.aisolate.airlock.domain.chat.ChatEvent;
import com.reportix.aisolate.airlock.domain.chat.ExchangeFailedException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.HandlerMapping;

/** RFC 9457 problem details. Bodies stay generic; the reasons live in the log. */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

  /**
   * The audit trail has a question's refusal reason as data; the log names it too, the body says
   * nothing. The line names the route the request matched, never its path: a history request's path
   * holds the conversation's id, which no line may carry.
   */
  @ExceptionHandler(ForbiddenException.class)
  ProblemDetail forbidden(ForbiddenException denied, HttpServletRequest request) {
    log.warn("403 {} {}: {}", request.getMethod(), route(request), denied.getMessage());
    return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "forbidden");
  }

  /**
   * The pattern the request matched; a fixed word where none did. {@code AirlockOpenAi} names it in
   * its own 403 line, which answers in OpenAI's format and never reaches this handler.
   */
  public static String route(HttpServletRequest request) {
    Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
    return pattern == null ? "(no route)" : pattern.toString();
  }

  /** Failing closed: no exchange the audit trail could not keep. */
  @ExceptionHandler(AuditUnavailableException.class)
  ProblemDetail auditUnavailable() {
    return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "audit unavailable");
  }

  @ExceptionHandler(AirlockNotFoundException.class)
  ProblemDetail unknownAirlock() {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "unknown airlock");
  }

  /**
   * Names the field at fault, never its value: a rejected value is the client's text. The message
   * is judged first, so a request wrong in both answers the same whatever order the validator
   * reports them in.
   */
  @ExceptionHandler(MethodArgumentNotValidException.class)
  ProblemDetail invalid(MethodArgumentNotValidException invalid) {
    Set<String> fields =
        invalid.getBindingResult().getFieldErrors().stream()
            .map(FieldError::getField)
            .collect(Collectors.toSet());
    String detail =
        !fields.contains("message") && fields.contains("conversation")
            ? "conversation is not 8 to 64 letters, digits, - or _"
            : "message is blank or too long";
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
  }

  /**
   * A method the path does not take: the chat's and the door's take POST alone, which {@code Allow}
   * says. The door is stateless, so a client's GET for a stream or DELETE of a session is this.
   */
  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  ResponseEntity<ProblemDetail> methodNotAllowed(HttpRequestMethodNotSupportedException refused) {
    return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
        .headers(refused.getHeaders())
        .body(ProblemDetail.forStatus(HttpStatus.METHOD_NOT_ALLOWED));
  }

  /** The chat's and the door's bodies are JSON; {@code Accept} names what is taken. */
  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ResponseEntity<ProblemDetail> unsupportedMediaType(HttpMediaTypeNotSupportedException refused) {
    return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
        .headers(refused.getHeaders())
        .body(
            ProblemDetail.forStatusAndDetail(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE, "the body is not application/json"));
  }

  /** Only a synchronous answer gets here: a stream says the same in its {@code error} event. */
  @ExceptionHandler(ExchangeFailedException.class)
  ProblemDetail exchangeFailed(ExchangeFailedException failed) {
    boolean modelUnavailable =
        failed.getError().equals(ChatEvent.Error.MODEL_UNAVAILABLE)
            || failed.getError().equals(ChatEvent.Error.NO_MODEL_ENDPOINT);
    return ProblemDetail.forStatusAndDetail(
        modelUnavailable ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.INTERNAL_SERVER_ERROR,
        failed.getMessage());
  }
}
