package com.reportix.aisolate.airlock.domain.door;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * How deep a call's arguments may nest when the door reads it: as deep as the call's line holds
 * them, and no deeper. The line puts three levels above them (the line, its {@code tools} and the
 * call's entry), one more than the request does, and Jackson writes 500 levels at most.
 */
class DoorRequestTest {

  static Stream<Arguments> deepArguments() {
    return Stream.of(
        arguments("497 objects", nested(497, "1"), 497),
        arguments("496 objects around a list", nested(496, "[1]"), 497),
        arguments("248 objects around a list around 248 objects", nestedAroundAList(248, 248), 497),
        arguments("1 object", nested(1, "1"), 1),
        arguments("an object holding a list of objects", "{\"a\":[{\"a\":1}]}", 3),
        arguments("497 levels behind an object's first value", besideAScalar(497), 497),
        arguments("497 levels behind a list's first item", behindAListsFirstItem(497), 497));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("deepArguments")
  void givenArgumentsAtMostAsDeepAsTheLineHolds_whenRead_thenTheCallIsRead(
      String shape, String arguments, int levels) {
    // Act
    DoorRequest request = DoorRequest.parse(call(arguments));

    // Assert: read whole, the deepest value where it was sent
    assertThat(request.tool()).isEqualTo("read_records");
    assertThat(levels(request.arguments())).isEqualTo(levels);
  }

  static Stream<Arguments> tooDeepArguments() {
    return Stream.of(
        arguments("498 objects", nested(498, "1")),
        arguments("497 objects around a list", nested(497, "[1]")),
        arguments("248 objects around a list around 249 objects", nestedAroundAList(248, 249)),
        arguments("498 levels behind an object's first value", besideAScalar(498)),
        arguments("498 levels behind a list's first item", behindAListsFirstItem(498)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tooDeepArguments")
  void givenArgumentsOneLevelDeeperThanTheLineHolds_whenRead_thenMalformed400InvalidParams(
      String shape, String arguments) {
    // Act
    Throwable refused = catchThrowable(() -> DoorRequest.parse(call(arguments)));

    // Assert: refused as a body that is no call is, so nothing after the reading runs; the
    // refusal's message is the error's, never the arguments
    assertThat(refused).isInstanceOf(DoorRequest.Malformed.class);
    DoorRequest.Malformed malformed = (DoorRequest.Malformed) refused;
    assertThat(malformed.status()).isEqualTo(400);
    assertThat(malformed.error()).isEqualTo(DoorErrors.INVALID_PARAMS);
    assertThat(malformed.getMessage()).isEqualTo("Invalid params");
  }

  /** A call of read_records with these arguments. */
  private static String call(String arguments) {
    return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":"
        + "\"read_records\",\"arguments\":"
        + arguments
        + "}}";
  }

  /** That many objects, {@code {"a":{"a":…}}}, around {@code innermost}. */
  private static String nested(int objects, String innermost) {
    return "{\"a\":".repeat(objects) + innermost + "}".repeat(objects);
  }

  /** {@code outer} objects around a list that holds {@code inner} objects. */
  private static String nestedAroundAList(int outer, int inner) {
    return nested(outer, "[" + nested(inner, "1") + "]");
  }

  /**
   * {@code levels} in all, the deep branch the object's second value, after a scalar: {@code
   * {"b":1,"a":{"a":…}}}.
   */
  private static String besideAScalar(int levels) {
    return "{\"b\":1,\"a\":" + nested(levels - 1, "1") + "}";
  }

  /**
   * {@code levels} in all, the deep branch a list's second item, after a scalar: {@code
   * {"a":[1,{"a":…}]}}.
   */
  private static String behindAListsFirstItem(int levels) {
    return "{\"a\":[1," + nested(levels - 2, "1") + "]}";
  }

  /**
   * Levels of objects and lists along the deepest branch, the outermost counted, as Jackson does.
   */
  private static int levels(Map<String, Object> arguments) {
    int deepest = 0;
    Deque<Map.Entry<Collection<?>, Integer>> pending = new ArrayDeque<>();
    pending.push(Map.entry(arguments.values(), 1));
    while (!pending.isEmpty()) {
      Map.Entry<Collection<?>, Integer> next = pending.pop();
      deepest = Math.max(deepest, next.getValue());
      for (Object child : next.getKey()) {
        if (child instanceof Map<?, ?> object) {
          pending.push(Map.entry(object.values(), next.getValue() + 1));
        } else if (child instanceof List<?> list) {
          pending.push(Map.entry(list, next.getValue() + 1));
        }
      }
    }
    return deepest;
  }
}
