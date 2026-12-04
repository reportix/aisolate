package com.reportix.aisolate.airlock.domain.openai;

/**
 * A request in OpenAI's chat completion format that an airlock turns away, or an exchange it could
 * not complete: the HTTP status and the {@code type}, {@code code} and {@code param} of OpenAI's
 * error object, whose {@code message} is this exception's.
 *
 * <p>The message is the caller's. It names a path of the body and never a value from it; nor is a
 * cause chained, whose message, a parser's, may quote the body. The path of a {@code field} refusal
 * ends in the key the caller sent, since that is what the caller must remove: such a refusal goes
 * back to the caller and nowhere else, never to a log line, a span or a metric.
 */
public final class CompletionRefusal extends RuntimeException {

  private static final String INVALID_REQUEST = "invalid_request_error";

  private final int status;
  private final String type;
  private final String code;
  private final String param;

  private CompletionRefusal(int status, String type, String code, String param, String message) {
    super(message);
    this.status = status;
    this.type = type;
    this.code = code;
    this.param = param;
  }

  /**
   * 400 {@code invalid}: a body that is not one JSON object in Unicode, a value of the wrong shape,
   * or a question the airlock does not take.
   *
   * @param param the path of the value at fault, for example {@code messages[2].content}; null for
   *     the body as a whole
   * @param message the caller's message, naming that path and no value
   */
  public static CompletionRefusal invalid(String param, String message) {
    return new CompletionRefusal(400, INVALID_REQUEST, "invalid", param, message);
  }

  /** 400 {@code field}: a key the airlock does not take, at {@code path}. */
  public static CompletionRefusal field(String path) {
    return new CompletionRefusal(
        400, INVALID_REQUEST, "field", path, path + " is not a field this airlock takes");
  }

  /**
   * 400 {@code unsupported}: a key the airlock knows and refuses, or a value it does not honour.
   *
   * @param path the key or the value, for example {@code messages[0].content[1].type}
   * @param why what the airlock does instead, for example {@code an airlock runs its own tools}
   */
  public static CompletionRefusal unsupported(String path, String why) {
    return new CompletionRefusal(400, INVALID_REQUEST, "unsupported", path, path + ": " + why);
  }

  /** 404 {@code model_not_found}: the one model an airlock answers as is its own id. */
  public static CompletionRefusal modelNotFound() {
    return new CompletionRefusal(
        404, INVALID_REQUEST, "model_not_found", "model", "model: not this airlock's id");
  }

  /** 404 {@code not_found}: a path no version of the pod serves. */
  public static CompletionRefusal notFound() {
    return new CompletionRefusal(
        404, INVALID_REQUEST, "not_found", null, "no airlock version answers at this path");
  }

  /**
   * 403 {@code forbidden}: admission refused the request, for a role, a caller, a client or a
   * tester.
   */
  public static CompletionRefusal forbidden() {
    return new CompletionRefusal(403, "permission_error", "forbidden", null, "forbidden");
  }

  /**
   * 503 {@code audit_unavailable}: the audit trail could not take the exchange's line, its buffer
   * or the person's key failing, so the exchange does not run.
   */
  public static CompletionRefusal auditUnavailable() {
    return new CompletionRefusal(
        503, "server_error", "audit_unavailable", null, "audit unavailable");
  }

  /**
   * 502 {@code exchange_failed}: the exchange began and could not complete.
   *
   * @param sentence the airlock's own sentence for it, the one its chat endpoint tells
   */
  public static CompletionRefusal exchangeFailed(String sentence) {
    return new CompletionRefusal(502, "server_error", "exchange_failed", null, sentence);
  }

  public int status() {
    return status;
  }

  /** OpenAI's error {@code type}. */
  public String type() {
    return type;
  }

  /** OpenAI's error {@code code}. */
  public String code() {
    return code;
  }

  /** The path of the key or value at fault; null when none is. */
  public String param() {
    return param;
  }
}
