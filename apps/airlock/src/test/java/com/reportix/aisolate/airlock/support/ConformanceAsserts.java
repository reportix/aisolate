package com.reportix.aisolate.airlock.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What "conforms" means for a runner of the door's and the lending entry's case files: objects with
 * the same keys, in the same order where the file says so, numbers as decimals; a call's result,
 * the call the MCP server received and the audit line, each checked as {@code
 * conformance/README.md} describes {@code door/door.json}'s {@code call}, {@code relayed} and
 * {@code line}.
 */
public final class ConformanceAsserts {

  /** Decimals exact, so a number compares by its value and the file's text keeps it. */
  public static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  /**
   * The case files, read as {@link #JSON} reads but deeper than Jackson's 500 levels: a case's
   * values sit below the file's own levels (its cases, a request, its {@code expect}, a line's
   * {@code tools}), so a value as deep as a pod reads or writes one is deeper in the file.
   */
  public static final JsonMapper CASE_FILES =
      JsonMapper.builder(
              JsonFactory.builder()
                  .streamReadConstraints(
                      StreamReadConstraints.builder().maxNestingDepth(1_000).build())
                  .build())
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .build();

  /** A line's fields that differ on every run: the runners do not compare them. */
  public static final List<String> VARYING = List.of("ts", "trace_id", "duration_ms");

  /** Objects with the same keys (in the same order when {@code ordered}), numbers as decimals. */
  public static void assertSame(String step, JsonNode actual, JsonNode expected, boolean ordered) {
    assertThat(same(actual, expected, ordered))
        .as("%s%n  was:      %s%n  expected: %s", step, actual, expected)
        .isTrue();
  }

  public static boolean same(JsonNode actual, JsonNode expected, boolean ordered) {
    if (actual == null) {
      return false;
    }
    if (expected.isNumber()) {
      return actual.isNumber() && actual.decimalValue().compareTo(expected.decimalValue()) == 0;
    }
    if (expected.isObject()) {
      if (!actual.isObject()) {
        return false;
      }
      List<String> names = new ArrayList<>(actual.propertyNames());
      List<String> wanted = new ArrayList<>(expected.propertyNames());
      if (ordered
          ? !names.equals(wanted)
          : !(names.size() == wanted.size() && names.containsAll(wanted))) {
        return false;
      }
      return wanted.stream().allMatch(name -> same(actual.get(name), expected.get(name), ordered));
    }
    if (expected.isArray()) {
      if (!actual.isArray() || actual.size() != expected.size()) {
        return false;
      }
      for (int item = 0; item < expected.size(); item++) {
        if (!same(actual.get(item), expected.get(item), ordered)) {
          return false;
        }
      }
      return true;
    }
    return actual.equals(expected);
  }

  /**
   * A call's result as {@code expect.call} pins it: its one content's text byte for byte, {@code
   * isError}, {@code structured} (its {@code structuredContent} the text's parse, or absent), and
   * no {@code _meta} passed on.
   */
  public static void assertCall(String step, JsonNode result, JsonNode call) {
    String text = result.path("content").path(0).path("text").asString();
    assertThat(result.path("content").size()).as(step + ": one content").isEqualTo(1);
    assertThat(text).as(step + ": the text, byte for byte").isEqualTo(call.path("text").asString());
    assertThat(result.path("isError").asBoolean())
        .as(step + ": isError")
        .isEqualTo(call.path("isError").asBoolean());
    boolean structured =
        result.has("structuredContent")
            && same(result.path("structuredContent"), JSON.readTree(text), false);
    assertThat(structured).as(step + ": structured").isEqualTo(call.path("structured").asBoolean());
    assertThat(result.has("_meta")).as(step + ": no _meta passed on").isFalse();
  }

  /**
   * The tools/call the MCP server received while the request ran, as {@code expect.relayed} pins
   * it, or none when it pins none; and the case's bearer on it, which the file cannot name.
   */
  public static void assertRelayed(
      String step, List<McpServerStub.Received> relays, JsonNode expect, String bearer) {
    if (!expect.has("relayed") || expect.path("relayed").isNull()) {
      assertThat(relays).as(step + ": nothing relayed").isEmpty();
      return;
    }
    JsonNode relayed = expect.path("relayed");
    assertThat(relays).as(step + ": one call relayed").hasSize(1);
    McpServerStub.Received received = relays.getFirst();
    assertThat(received.name())
        .as(step + ": relayed name")
        .isEqualTo(relayed.path("name").asString());
    assertSame(
        step + ": relayed arguments", received.arguments(), relayed.path("arguments"), false);
    assertSame(step + ": relayed _meta", received.meta(), relayed.path("_meta"), false);
    // Not in the file, which knows no token: the call goes as the person who made it
    assertThat(received.authorization()).as(step + ": bearer").isEqualTo("Bearer " + bearer);
  }

  /**
   * The one audit line the request left, as {@code expect.line} pins it, or none when it pins none:
   * as the pod prints it, in UTF-8, compared in wire order without {@link #VARYING}, which it must
   * hold.
   *
   * @return the line whole, its varying fields included; null when none was expected
   */
  public static JsonNode assertLine(String step, List<String> lines, JsonNode expect) {
    if (!expect.has("line") || expect.path("line").isNull()) {
      assertThat(lines).as(step + ": no line").isEmpty();
      return null;
    }
    assertThat(lines).as(step + ": one line").hasSize(1);
    // As the pod prints it, in UTF-8: an unpaired surrogate, which UTF-8 cannot hold, is ?
    String printed =
        new String(lines.getFirst().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    ObjectNode whole = (ObjectNode) JSON.readTree(printed);
    ObjectNode line = whole.deepCopy();
    VARYING.forEach(field -> assertThat(line.has(field)).as(step + ": " + field).isTrue());
    VARYING.forEach(line::remove);
    assertSame(step + ": line", line, expect.path("line"), true);
    return whole;
  }

  private ConformanceAsserts() {}
}
