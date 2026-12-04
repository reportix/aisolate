package com.reportix.aisolate.airlock.domain.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.ChatEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/openai/answer.json}: an airlock's answer in OpenAI's chat completion
 * format and the bodies of its refusals, byte for byte. Shared with the Python airlock. The {@code
 * unauthorized} case is the identity library's 401, run beside it ({@code
 * OpenAiUnauthorizedConformanceTest}).
 */
class CompletionsConformanceTest {

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final JsonNode FILE = read();

  /** As the pod's: it writes every body, a refusal's and the model list's too. */
  private static final JsonMapper POD = JsonMapper.builder().build();

  private final Completions completions = new Completions(POD);

  static Stream<Arguments> cases() {
    List<Arguments> cases = new ArrayList<>();
    FILE.path("cases")
        .forEach(c -> {
          if (!c.path("kind").asString().equals("unauthorized")) {
            cases.add(arguments(named(c.path("id").asString(), c)));
          }
        });
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenACase_whenWritten_thenTheCaseBytes(JsonNode answer) {
    // Arrange
    JsonNode shared = FILE.get("header");
    Completions.Header header =
        new Completions.Header(
            shared.get("id").asString(),
            shared.get("created").asLong(),
            shared.get("model").asString());
    byte[] document = FILE.get("document").asString().getBytes(StandardCharsets.UTF_8);
    JsonNode expect = answer.get("expect");
    if (answer.has("sentence")) {
      // The case's sentence is the airlock's own, which its chat endpoint tells too
      assertThat(answer.get("sentence").asString())
          .isEqualTo(ChatEvent.Error.MODEL_UNAVAILABLE.message());
    }

    // Act
    Written written =
        switch (answer.get("kind").asString()) {
          case "completion" ->
              Written.body(
                  completions.completion(
                      header,
                      answer.get("content").asString(),
                      count(answer.get("prompt_tokens")),
                      count(answer.get("completion_tokens")),
                      document));
          case "content_chunk" ->
              Written.body(completions.contentChunk(header, answer.get("content").asString()));
          case "last_chunk" ->
              Written.body(
                  completions.lastChunk(
                      header,
                      count(answer.get("prompt_tokens")),
                      count(answer.get("completion_tokens")),
                      document));
          case "model_list" ->
              Written.body(
                  POD.writeValueAsBytes(completions.modelList(strings(answer.get("ids")))));
          case "error" -> {
            CompletionRefusal refusal = refusal(answer);
            yield new Written(refusal.status(), POD.writeValueAsBytes(completions.error(refusal)));
          }
          default -> throw new IllegalArgumentException("no such kind of answer");
        };

    // Assert: bytes compared as their UTF-8 text, which no other bytes decode to
    if (expect.isString()) {
      assertThat(written.text()).isEqualTo(expect.asString());
    } else {
      assertThat(expect.propertyNames()).containsExactlyInAnyOrder("status", "body");
      assertThat(written.status()).isEqualTo(expect.get("status").asInt());
      assertThat(written.text()).isEqualTo(expect.get("body").asString());
    }
  }

  /** What a case writes: its status, for a refusal, and its bytes. */
  private record Written(Integer status, byte[] bytes) {

    static Written body(byte[] bytes) {
      return new Written(null, bytes);
    }

    static Written body(String text) {
      return body(text.getBytes(StandardCharsets.UTF_8));
    }

    String text() {
      return new String(bytes, StandardCharsets.UTF_8);
    }
  }

  private static CompletionRefusal refusal(JsonNode answer) {
    return switch (answer.get("refusal").asString()) {
      case "forbidden" -> CompletionRefusal.forbidden();
      case "audit_unavailable" -> CompletionRefusal.auditUnavailable();
      case "not_found" -> CompletionRefusal.notFound();
      case "model_not_found" -> CompletionRefusal.modelNotFound();
      case "exchange_failed" -> CompletionRefusal.exchangeFailed(answer.get("sentence").asString());
      default -> throw new IllegalArgumentException("no such refusal");
    };
  }

  private static Integer count(JsonNode node) {
    return node.isNull() ? null : node.asInt();
  }

  private static List<String> strings(JsonNode array) {
    List<String> strings = new ArrayList<>();
    array.forEach(element -> strings.add(element.asString()));
    return strings;
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "openai", "answer.json").toFile());
  }
}
