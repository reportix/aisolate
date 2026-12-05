package com.reportix.aisolate.airlock.domain.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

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
            ? Base64.getDecoder().decode(request.get("body_base64").asString())
            : request.get("body").asString().getBytes(StandardCharsets.UTF_8);
    String airlock = FILE.get("airlock").asString();
    JsonNode expect = request.get("expect");

    // Act
    Object outcome;
    try {
      outcome = CompletionRequest.parse(body, airlock);
    } catch (CompletionRefusal refused) {
      outcome = refused;
    }

    // Assert
    if (expect.has("status")) {
      assertThat(expect.propertyNames())
          .containsExactlyInAnyOrder("status", "type", "code", "param", "message");
      assertThat(outcome).isInstanceOf(CompletionRefusal.class);
      CompletionRefusal refusal = (CompletionRefusal) outcome;
      assertThat(refusal.status()).isEqualTo(expect.get("status").asInt());
      assertThat(refusal.type()).isEqualTo(expect.get("type").asString());
      assertThat(refusal.code()).isEqualTo(expect.get("code").asString());
      assertThat(refusal.param()).isEqualTo(text(expect.get("param")));
      assertThat(refusal.callerMessage()).isEqualTo(expect.get("message").asString());
      // What a log line or a span may print with the exception: the code, one of a closed set, and
      // the status, so neither the caller's sentence nor a key the caller chose
      assertThat(refusal.getMessage())
          .isEqualTo(refusal.code() + " (" + refusal.status() + ")")
          .doesNotContain(refusal.callerMessage());
      assertThat(refusal.toString()).doesNotContain(refusal.callerMessage());
      if ("field".equals(refusal.code())) {
        // The param ends in the caller's key here; elsewhere it is a word of the airlock's own
        // (model, n) that the code may hold
        assertThat(refusal.toString()).doesNotContain(refusal.param());
      }
      // A parser's exception may quote the body: none is chained
      assertThat(refusal.getCause()).isNull();
      return;
    }
    assertThat(expect.propertyNames())
        .containsExactlyInAnyOrder("question", "earlier", "caller_system_text", "stream");
    assertThat(outcome).isInstanceOf(CompletionRequest.class);
    CompletionRequest read = (CompletionRequest) outcome;
    List<String> earlier = strings(expect.get("earlier"));
    boolean systemText = expect.get("caller_system_text").asBoolean();
    assertThat(read.question()).isEqualTo(expect.get("question").asString());
    assertThat(read.earlierQuestions()).isEqualTo(earlier);
    assertThat(read.callerSystemText()).isEqualTo(systemText);
    assertThat(read.stream()).isEqualTo(expect.get("stream").asBoolean());
    // What a handler is handed, and what the audit line names
    assertThat(read.conversation().view().questions())
        .extracting(PastQuestion::text)
        .isEqualTo(earlier);
    assertThat(read.format().format()).isEqualTo("openai");
    assertThat(read.format().callerSystemText()).isEqualTo(systemText ? "ignored" : null);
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
