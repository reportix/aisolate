package com.reportix.aisolate.backend.domain.opening;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a read within an opening serves of one line it covers (decision 9): the line's text, opened
 * whole, or that it cannot be opened, which says nothing more. An empty part is left out, so an
 * unreadable line is {@code {"status": "unreadable"}} and never carries partial text.
 *
 * @param status {@code opened} or {@code unreadable}
 * @param question the question; null when unreadable
 * @param answer the answer; null when unreadable or when the line has none. A gateway answer line's
 *     is the assistant message, written as JSON
 * @param grounding the grounding; null when unreadable or when the line has none
 * @param request a gateway request line's request, as its caller sent it; null when unreadable and
 *     on any other line
 * @param tools each tool call's arguments, in the line's order, a call without arguments null; null
 *     when unreadable
 * @param clearLine the line before sealing, for an export that reports from it; never served, never
 *     hashed, never presented as the line the pod wrote
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Opened(
    String status,
    String question,
    String answer,
    JsonNode grounding,
    JsonNode request,
    List<JsonNode> tools,
    @JsonIgnore ObjectNode clearLine) {

  private static final String OPENED = "opened";

  /** A covered line that did not open: nothing of it is answered. */
  public static final Opened UNREADABLE =
      new Opened("unreadable", null, null, null, null, null, null);

  /**
   * The line's text from the parts the opener gave.
   *
   * @param calls how many tool calls the line sealed, each with its arguments' part or none
   * @param clearLine the line before sealing, as the opener rebuilt it
   */
  static Opened of(Map<String, JsonNode> parts, int calls, ObjectNode clearLine) {
    List<JsonNode> tools = new ArrayList<>(calls);
    for (int call = 0; call < calls; call++) {
      tools.add(parts.getOrDefault("tools[" + call + "].args", NullNode.getInstance()));
    }
    return new Opened(
        OPENED,
        text(parts.get("question")),
        text(parts.get("answer")),
        parts.get("grounding"),
        parts.get("request"),
        List.copyOf(tools),
        clearLine);
  }

  @JsonIgnore
  public boolean isOpened() {
    return OPENED.equals(status);
  }

  /**
   * The status alone: a record's text would hold the question, the answer, the request, the
   * arguments and the whole line before sealing, and whatever logs a value logs its text (Spring at
   * TRACE logs a body so).
   */
  @Override
  public String toString() {
    return "Opened[status=" + status + "]";
  }

  /**
   * A part's text: an airlock's pod seals the question and the answer as strings, or null for none;
   * a gateway's answer is the assistant message, an object.
   */
  private static String text(JsonNode part) {
    if (part == null || part.isNull()) return null;
    // anything else a pod sealed is still its value, written as JSON rather than dropped
    return part.isString() ? part.asString() : part.toString();
  }
}
