package com.reportix.aisolate.airlock.domain.gateway;

import java.util.Map;

/**
 * A request a gateway turns away: the HTTP status, the error {@code code} and {@code param} of
 * OpenAI's error format and the reason its refusal line records, one of a closed set. The status
 * and the code follow from the reason, so that a refusal answers alike wherever it is made.
 *
 * <p>Its message is the caller's message. It names the gateway's own paths, never a value or a key
 * from the body, since an exception's message may reach a log; nor is a cause chained, whose
 * message, a parser's, may quote the body.
 */
public final class GatewayRefusal extends RuntimeException {

  /** 400: not a JSON object, a key twice, not UTF-8. */
  public static final String INVALID = "invalid";

  /** 400: a field the gateway does not admit, or a shape it does not take. */
  public static final String FIELD = "field";

  /** 400: a field the model's provider cannot honour. */
  public static final String UNSUPPORTED = "unsupported";

  /** 404: a model the gateway does not offer. */
  public static final String MODEL = "model";

  /** 413: a body past the gateway's limit. */
  public static final String SIZE = "size";

  /** 403: a client the gateway's {@code onBehalfOf} does not list named a person. */
  public static final String ON_BEHALF_OF_UNLISTED = "on_behalf_of_unlisted";

  /** 400: a person's own token named someone else. */
  public static final String ON_BEHALF_OF_PERSON = "on_behalf_of_person";

  /** 400: the header names no one subject. */
  public static final String ON_BEHALF_OF_INVALID = "on_behalf_of_invalid";

  /** The closed set of reasons, with the status each answers. */
  private static final Map<String, Integer> STATUS =
      Map.ofEntries(
          Map.entry("role", 403),
          Map.entry("client", 403),
          Map.entry(ON_BEHALF_OF_UNLISTED, 403),
          Map.entry(ON_BEHALF_OF_PERSON, 400),
          Map.entry(ON_BEHALF_OF_INVALID, 400),
          Map.entry(INVALID, 400),
          Map.entry(FIELD, 400),
          Map.entry(UNSUPPORTED, 400),
          Map.entry(MODEL, 404),
          Map.entry(SIZE, 413));

  private final int status;
  private final String reason;
  private final String param;

  /**
   * @param reason one of the closed set
   * @param param the path of the field refused, for example {@code messages[2].content[0].type};
   *     null when no field is. It may hold a key the caller chose, so it goes back to the caller
   *     and nowhere else.
   * @param message the caller's message
   * @throws IllegalArgumentException for a reason outside it
   */
  public GatewayRefusal(String reason, String param, String message) {
    super(message);
    Integer status = STATUS.get(reason);
    if (status == null) {
      throw new IllegalArgumentException("not a refusal reason: " + reason);
    }
    this.status = status;
    this.reason = reason;
    this.param = param;
  }

  public int status() {
    return status;
  }

  /** What the refusal line records; never the field's name. */
  public String reason() {
    return reason;
  }

  /**
   * OpenAI's error code: the reason for a 400, {@code forbidden} for a 403 (whose reason stays in
   * the line), {@code model_not_found} for a 404 and {@code request_too_large} for a 413.
   */
  public String code() {
    return switch (status) {
      case 403 -> "forbidden";
      case 404 -> "model_not_found";
      case 413 -> "request_too_large";
      default -> reason;
    };
  }

  public String param() {
    return param;
  }

  /** 413 {@code size}: the body, or the value its request line seals, past the gateway's limit. */
  public static GatewayRefusal tooLarge() {
    return new GatewayRefusal(SIZE, null, "the request is larger than this gateway takes");
  }
}
