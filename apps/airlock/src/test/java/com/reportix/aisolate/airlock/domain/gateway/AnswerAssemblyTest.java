package com.reportix.aisolate.airlock.domain.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.audit.AuditSeal;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The answer part's size, which {@code answer_bytes} records and {@code maxAnswerBytes} bounds: the
 * UTF-8 length of the canonical JSON of the assistant's message as delivered, as AuditSeal writes
 * the part.
 */
class AnswerAssemblyTest {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** As the model's server is read: decimals kept as written. */
  private static final JsonMapper EXACT =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  /** Escapes JSON writes: a quote, a backslash, a line break, a tab, a control character. */
  private static final String ESCAPES = "He said \"no\"\\\nthen\tleft\u0001 / done";

  /** Two and three bytes in UTF-8, and four for the seal outside the basic plane. */
  private static final String NON_ASCII = "Größe des Raums: 漢字 🦭";

  static Stream<Arguments> messages() {
    return Stream.of(
        arguments(named("text with escapes", message(ESCAPES))),
        arguments(named("text outside ASCII", message(NON_ASCII))),
        arguments(
            named(
                "tool calls as OpenAI writes them, content null",
                (ObjectNode)
                    JSON.readTree(
                        """
                        {"role":"assistant","content":null,"refusal":null,"annotations":[],
                         "tool_calls":[
                          {"id":"call_1","type":"function",
                           "function":{"name":"find_rooms","arguments":"{\\"wing\\":\\"Größe 🦭\\"}"}},
                          {"id":"call_2","type":"function",
                           "function":{"name":"book","arguments":"{\\"note\\":\\"a\\\\nb\\"}"}}]}
                        """))));
  }

  @ParameterizedTest
  @MethodSource("messages")
  void givenAPlainAnswersMessage_whenSet_thenItsSizeIsTheUtf8LengthOfItsCanonicalJson(
      ObjectNode message) {
    // Arrange
    AnswerAssembly assembly = new AnswerAssembly();

    // Act
    assembly.set(message);

    // Assert
    assertThat(assembly.message()).isEqualTo(message);
    assertThat(assembly.size()).isEqualTo(canonicalLength(message));
  }

  @Test
  void givenAPlainAnswersMessageWithADecimal_whenSet_thenItsSizeCountsTheDecimalWrittenInFull() {
    // Arrange: as the model's server is read, decimals kept as written; 1E+999 canonically, a
    // thousand characters as the backend stores a line in clear
    ObjectNode message =
        (ObjectNode)
            EXACT.readTree("{\"role\":\"assistant\",\"content\":\"Kestrel.\",\"x\":1e999}");
    AnswerAssembly assembly = new AnswerAssembly();

    // Act
    assembly.set(message);

    // Assert
    assertThat(assembly.size()).isEqualTo(canonicalLength(message) - "1E+999".length() + 1000);
  }

  @Test
  void givenAPlainAnswersMessageWithADecimalShorterWrittenInFull_whenSet_thenItsSizeIsCanonical() {
    // Arrange: 12e1 is 1.2E+2 canonically, as the line's part carries it, and 120 written in full
    ObjectNode message =
        (ObjectNode) EXACT.readTree("{\"role\":\"assistant\",\"content\":\"Kestrel.\",\"x\":12e1}");
    AnswerAssembly assembly = new AnswerAssembly();

    // Act
    assembly.set(message);

    // Assert: the longer form
    assertThat(assembly.size()).isEqualTo(canonicalLength(message));
  }

  static Stream<Arguments> streams() {
    return Stream.of(
        arguments(
            named(
                "text with escapes and outside ASCII, the role in every chunk as Ollama sends it",
                List.of(
                    chunk(delta().put("role", "assistant").put("content", "")),
                    chunk(delta().put("role", "assistant").put("content", ESCAPES)),
                    chunk(delta().put("role", "assistant").put("content", NON_ASCII)),
                    withUsage(chunk(delta()), 30, 12)))),
        arguments(
            named(
                "the seal split between two chunks, one half of its surrogate pair in each",
                List.of(
                    chunk(delta().put("role", "assistant").put("content", "A seal: \uD83E")),
                    chunk(delta().put("content", "\uDEAD and more"))))),
        arguments(
            named(
                "two tool calls interleaved by index, their arguments in pieces",
                List.of(
                    chunk(delta().put("role", "assistant").putNull("content")),
                    chunk(toolCalls(toolCall(0, "call_1", "find_rooms", "{\"wi"))),
                    chunk(toolCalls(toolCall(1, "call_2", "book", ""))),
                    chunk(toolCalls(toolCall(0, null, null, "ng\":\"Größe"))),
                    chunk(toolCalls(toolCall(1, null, null, "{\"note\":\"a\\nb\"}"))),
                    chunk(toolCalls(toolCall(0, null, null, " 🦭\"}"))),
                    withUsage(chunk(delta()), 9, 5)))),
        arguments(
            named(
                "a refusal",
                List.of(
                    chunk(delta().put("role", "assistant").put("refusal", "I can't ")),
                    chunk(delta().put("refusal", "help with \"that\"."))))));
  }

  @ParameterizedTest
  @MethodSource("streams")
  void givenAStream_whenEachChunkIsAdded_thenSizeWithPredictedTheSizeAndTheSizeIsCanonical(
      List<ObjectNode> chunks) {
    // Arrange
    AnswerAssembly assembly = new AnswerAssembly();

    for (ObjectNode chunk : chunks) {
      // Act
      long predicted = assembly.sizeWith(chunk);
      assembly.add(chunk);

      // Assert: the stream is cut on this prediction, before the chunk is sent
      assertThat(assembly.size()).isEqualTo(predicted);
      assertThat(assembly.size()).isEqualTo(canonicalLength(assembly.message()));
    }
  }

  @Test
  void givenTwoToolCallsInterleavedByIndex_whenAdded_thenEachIsAssembledWholeAndCounted() {
    // Arrange
    AnswerAssembly assembly = new AnswerAssembly();
    List<ObjectNode> chunks =
        List.of(
            chunk(delta().put("role", "assistant").putNull("content")),
            chunk(toolCalls(toolCall(0, "call_1", "find_rooms", "{\"wing\":"))),
            chunk(toolCalls(toolCall(1, "call_2", "book", "{}"))),
            chunk(toolCalls(toolCall(0, null, null, "\"north\"}"))),
            withUsage(chunk(delta()), 9, 5));

    // Act
    chunks.forEach(assembly::add);

    // Assert: the message as OpenAI's own client assembles it, without the stream's indexes
    assertThat(assembly.message())
        .isEqualTo(
            JSON.readTree(
                """
                {"role":"assistant","tool_calls":[
                  {"id":"call_1","type":"function",
                   "function":{"name":"find_rooms","arguments":"{\\"wing\\":\\"north\\"}"}},
                  {"id":"call_2","type":"function","function":{"name":"book","arguments":"{}"}}]}
                """));
    assertThat(assembly.toolCalls()).isEqualTo(2);
    assertThat(assembly.inputTokens()).isEqualTo(9);
    assertThat(assembly.outputTokens()).isEqualTo(5);
  }

  @Test
  void givenOnlyTheUsageAndAnEmptyDelta_whenAdded_thenNothingDeliveredAndTheCountsKept() {
    // Arrange
    AnswerAssembly assembly = new AnswerAssembly();

    // Act: the last chunk of a stream, then the usage chunk, which has no choice
    assembly.add(chunk(delta()).put("finish_reason", "stop"));
    ObjectNode usageAlone = NODES.objectNode().put("object", "chat.completion.chunk");
    usageAlone.putArray("choices");
    assembly.add(withUsage(usageAlone, 4, 0));

    // Assert
    assertThat(assembly.message()).isNull();
    assertThat(assembly.size()).isZero();
    assertThat(assembly.toolCalls()).isZero();
    assertThat(assembly.inputTokens()).isEqualTo(4);
    assertThat(assembly.outputTokens()).isZero();
  }

  @Test
  void givenAPlainAnswer_whenItsMessageAndUsageAreSet_thenItsToolCallsAndTheServersCounts() {
    // Arrange
    AnswerAssembly assembly = new AnswerAssembly();
    ObjectNode message =
        (ObjectNode)
            JSON.readTree(
                """
                {"role":"assistant","content":"","tool_calls":[
                  {"id":"call_1","type":"function","function":{"name":"a","arguments":"{}"}},
                  {"id":"call_2","type":"function","function":{"name":"b","arguments":"{}"}}]}
                """);

    // Act
    assembly.set(message);
    assembly.usage(usage(21, 7));

    // Assert
    assertThat(assembly.toolCalls()).isEqualTo(2);
    assertThat(assembly.inputTokens()).isEqualTo(21);
    assertThat(assembly.outputTokens()).isEqualTo(7);
  }

  @Test
  void givenNoUsage_whenRead_thenNoCounts() {
    // Arrange
    AnswerAssembly assembly = new AnswerAssembly();

    // Act
    assembly.set(message("Kestrel is free."));

    // Assert: the server reported none, which the line says as null rather than zero
    assertThat(assembly.inputTokens()).isNull();
    assertThat(assembly.outputTokens()).isNull();
  }

  static Stream<Arguments> unreadableChunks() {
    return Stream.of(
        arguments(named("choices that are no list", chunkOf("{\"choices\":{\"index\":0}}"))),
        arguments(named("a choice that is no object", chunkOf("{\"choices\":[\"stop\"]}"))),
        arguments(named("a delta that is no object", withDelta("\"Kestrel\""))),
        arguments(named("a role that is no text", withDelta("{\"role\":1}"))),
        arguments(named("content that is no text", withDelta("{\"content\":42}"))),
        arguments(named("a refusal that is no text", withDelta("{\"refusal\":[\"no\"]}"))),
        arguments(
            named("tool calls that are no list", withDelta("{\"tool_calls\":{\"index\":0}}"))),
        arguments(
            named("a tool call that is no object", withDelta("{\"tool_calls\":[\"call_1\"]}"))),
        arguments(
            named(
                "an index that is no integer", withDelta("{\"tool_calls\":[{\"index\":\"0\"}]}"))),
        arguments(named("an id that is no text", withDelta("{\"tool_calls\":[{\"id\":7}]}"))),
        arguments(
            named(
                "a function that is no object",
                withDelta("{\"tool_calls\":[{\"function\":\"f\"}]}"))),
        arguments(
            named(
                "arguments that are no text",
                withDelta("{\"tool_calls\":[{\"function\":{\"arguments\":{}}}]}"))));
  }

  @ParameterizedTest
  @MethodSource("unreadableChunks")
  void givenAChunkWithAFieldOfAnotherType_whenChecked_thenNotReadable(ObjectNode chunk) {
    // Act
    boolean readable = AnswerAssembly.readable(chunk);

    // Assert: relayed, it would reach the caller but not the line
    assertThat(readable).isFalse();
  }

  static Stream<Arguments> readableChunks() {
    return Stream.of(
        arguments(named("text", chunk(delta().put("role", "assistant").put("content", "Hi")))),
        arguments(
            named(
                "nulls, as OpenAI writes them", withDelta("{\"content\":null,\"refusal\":null}"))),
        arguments(named("a tool call's piece", chunk(toolCalls(toolCall(0, "call_1", "f", "{}"))))),
        arguments(named("the usage alone", chunkOf("{\"choices\":[],\"usage\":{}}"))),
        arguments(named("an error", chunkOf("{\"error\":{\"message\":\"overloaded\"}}"))));
  }

  @ParameterizedTest
  @MethodSource("readableChunks")
  void givenAChunkAsTheServersWriteOne_whenChecked_thenReadable(ObjectNode chunk) {
    // Act
    boolean readable = AnswerAssembly.readable(chunk);

    // Assert
    assertThat(readable).isTrue();
  }

  @Test
  void givenAChunkWhoseToolCallsAreNoList_whenAdded_thenNothingOfThemIsAssembled() {
    // Arrange
    AnswerAssembly assembly = new AnswerAssembly();
    ObjectNode chunk = withDelta("{\"role\":\"assistant\",\"tool_calls\":{\"index\":0}}");

    // Act
    long predicted = assembly.sizeWith(chunk);
    assembly.add(chunk);

    // Assert: the assembly reads what it can and never fails on the rest
    assertThat(assembly.message()).isEqualTo(JSON.readTree("{\"role\":\"assistant\"}"));
    assertThat(assembly.size()).isEqualTo(predicted).isEqualTo(canonicalLength(assembly.message()));
    assertThat(assembly.toolCalls()).isZero();
  }

  /** What AuditSeal seals as the answer part, in bytes; nothing is none. */
  private static long canonicalLength(JsonNode message) {
    return message == null ? 0 : AuditSeal.canonical(message).length;
  }

  private static ObjectNode message(String content) {
    return NODES.objectNode().put("role", "assistant").put("content", content);
  }

  private static ObjectNode delta() {
    return NODES.objectNode();
  }

  /** A {@code chat.completion.chunk} of one choice with this delta. */
  private static ObjectNode chunk(ObjectNode delta) {
    ObjectNode chunk = NODES.objectNode().put("object", "chat.completion.chunk");
    ObjectNode choice = chunk.putArray("choices").addObject().put("index", 0);
    choice.set("delta", delta);
    choice.putNull("finish_reason");
    return chunk;
  }

  private static ObjectNode chunkOf(String json) {
    return (ObjectNode) JSON.readTree(json);
  }

  /** A chunk of one choice whose delta is this JSON, of whatever type. */
  private static ObjectNode withDelta(String delta) {
    return chunkOf("{\"choices\":[{\"index\":0,\"delta\":" + delta + ",\"finish_reason\":null}]}");
  }

  private static ObjectNode toolCalls(ObjectNode... calls) {
    ObjectNode delta = delta();
    ArrayNode array = delta.putArray("tool_calls");
    for (ObjectNode call : calls) array.add(call);
    return delta;
  }

  /** One tool call's piece as OpenAI streams it: the id, type and name in its first alone. */
  private static ObjectNode toolCall(int index, String id, String name, String arguments) {
    ObjectNode call = NODES.objectNode().put("index", index);
    if (id != null) call.put("id", id).put("type", "function");
    ObjectNode function = call.putObject("function");
    if (name != null) function.put("name", name);
    function.put("arguments", arguments);
    return call;
  }

  private static ObjectNode withUsage(ObjectNode chunk, int prompt, int completion) {
    chunk.set("usage", usage(prompt, completion));
    return chunk;
  }

  private static ObjectNode usage(int prompt, int completion) {
    return NODES
        .objectNode()
        .put("prompt_tokens", prompt)
        .put("completion_tokens", completion)
        .put("total_tokens", prompt + completion);
  }
}
