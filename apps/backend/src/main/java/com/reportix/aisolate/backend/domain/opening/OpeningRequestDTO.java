package com.reportix.aisolate.backend.domain.opening;

import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

/**
 * A request to read one person's audit text, as its requester sends it; {@link OpeningService}
 * checks it.
 *
 * @param keyId the person's key, as a line names it
 * @param from the period's first day, {@code yyyy-MM-dd}, in UTC
 * @param to its last day, included
 * @param space the only space whose lines to read; null for every space
 * @param airlock the only airlock of {@code space} whose lines to read; null for all of them
 * @param reason why, for the approver and the record
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OpeningRequestDTO(
    String keyId, String from, String to, String space, String airlock, String reason) {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * The body as sent. Read here rather than bound by Spring, which refuses a body it cannot bind
   * before the endpoint's role is checked and without naming a field.
   *
   * @param json the body; null when none was sent
   * @throws InvalidFormException 400: no JSON object ({@code body}), or a field that is neither
   *     text nor null
   */
  public static OpeningRequestDTO parse(String json) {
    JsonNode body = object(json);
    if (body == null) {
      throw new InvalidFormException(
          List.of("body: a JSON object of key_id, from, to, space, airlock and reason"));
    }
    List<String> errors = new ArrayList<>();
    OpeningRequestDTO form =
        new OpeningRequestDTO(
            text(body, "key_id", errors),
            text(body, "from", errors),
            text(body, "to", errors),
            text(body, "space", errors),
            text(body, "airlock", errors),
            text(body, "reason", errors));
    if (!errors.isEmpty()) {
      throw new InvalidFormException(errors);
    }
    return form;
  }

  /** The body's JSON object; null for no body, no JSON, or JSON that is no object. */
  static JsonNode object(String json) {
    JsonNode body;
    try {
      body = json == null || json.isBlank() ? null : JSON.readTree(json);
    } catch (JacksonException e) {
      // without its message, which quotes the body
      body = null;
    }
    return body != null && body.isObject() ? body : null;
  }

  /** The field's text; null when absent or null, and a problem when it is neither text nor null. */
  static String text(JsonNode body, String field, List<String> errors) {
    JsonNode value = body.get(field);
    if (value == null || value.isNull()) return null;
    if (value.isString()) return value.asString();
    errors.add(field + ": text, or null");
    return null;
  }
}
