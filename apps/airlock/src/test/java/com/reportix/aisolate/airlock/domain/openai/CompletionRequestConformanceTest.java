package com.reportix.aisolate.airlock.domain.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.audit.RequestFormat;
import com.reportix.aisolate.sdk.PastQuestion;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/openai/request.json}: OpenAI's chat completion request as an airlock
 * reads it, or the refusal of its first fault. Shared with the Python airlock.
 */
class CompletionRequestConformanceTest {

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final JsonNode FILE = read();

  static Stream<Arguments> cases() {
    List<Arguments> cases = new ArrayList<>();
    FILE.path("cases").forEach(c -> cases.add(arguments(named(c.path("id").asString(), c))));
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenACase_whenParsed_thenAsTheCaseSays(JsonNode request) {
    // Arrange
    byte[] body =
        request.has("body_base64")
            ? Base64.getDecoder().decode(request.path("body_base64").asString())
            : request.path("body").asString().getBytes(StandardCharsets.UTF_8);
    String airlock = FILE.path("airlock").asString();
    JsonNode expect = request.path("expect");

    // Act
    Object outcome;
    try {
      outcome = CompletionRequest.parse(body, airlock);
    } catch (CompletionRefusal refused) {
      outcome = refused;
    }

    // Assert
    if (expect.has("status")) {
      assertThat(outcome).isInstanceOf(CompletionRefusal.class);
      CompletionRefusal refusal = (CompletionRefusal) outcome;
      assertThat(refusal.status()).isEqualTo(expect.path("status").asInt());
      assertThat(refusal.type()).isEqualTo(expect.path("type").asString());
      assertThat(refusal.code()).isEqualTo(expect.path("code").asString());
      assertThat(expect.has("param")).as("the case gives param, null when none").isTrue();
      assertThat(refusal.param()).isEqualTo(text(expect.get("param")));
      assertThat(refusal.getMessage()).isEqualTo(expect.path("message").asString());
      // A parser's exception may quote the body: none is chained
      assertThat(refusal.getCause()).isNull();
      return;
    }
    assertThat(outcome).isInstanceOf(CompletionRequest.class);
    CompletionRequest read = (CompletionRequest) outcome;
    List<String> earlier = strings(expect.path("earlier"));
    assertThat(read.question()).isEqualTo(expect.path("question").asString());
    assertThat(read.earlierQuestions()).isEqualTo(earlier);
    assertThat(read.callerSystemText()).isEqualTo(expect.path("caller_system_text").asBoolean());
    assertThat(read.stream()).isEqualTo(expect.path("stream").asBoolean());
    // What a handler is handed, and what the audit line names
    assertThat(read.conversation().view().questions())
        .extracting(PastQuestion::text)
        .isEqualTo(earlier);
    assertThat(read.format()).isEqualTo(RequestFormat.openAi(read.callerSystemText()));
  }

  private static String text(JsonNode node) {
    return node.isNull() ? null : node.asString();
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
    return JSON.readTree(Path.of(cases, "openai", "request.json").toFile());
  }
}
