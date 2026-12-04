package com.reportix.aisolate.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code unauthorized} case of {@code conformance/cases/openai/answer.json}: the 401 of a
 * request without a usable token on a version's OpenAI paths, shared with the Python airlock. It
 * runs here, beside {@link SecurityConfig}, whose entry point writes that answer for every Java
 * pod; the airlock's {@code CompletionsConformanceTest} runs the file's other cases.
 */
class OpenAiUnauthorizedConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void givenTheUnauthorizedCase_whenARequestHasNoUsableToken_thenTheCasesStatusChallengeAndBody()
      throws Exception {
    // Arrange: the case must be there, or the file pins no 401 for either runtime
    List<JsonNode> cases = new ArrayList<>();
    read()
        .path("cases")
        .forEach(c -> {
          if (c.path("kind").asString().equals("unauthorized")) {
            cases.add(c);
          }
        });
    assertThat(cases).hasSize(1);
    JsonNode unauthorized = cases.getFirst();
    String path = unauthorized.get("path").asString();
    MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
    request.setRequestURI(path);
    MockHttpServletResponse response = new MockHttpServletResponse();
    JsonNode expect = unauthorized.get("expect");

    // Act
    SecurityConfig.unauthorized(unauthorized.get("public_url").asString())
        .commence(request, response, new BadCredentialsException("no token"));

    // Assert
    assertThat(expect.propertyNames())
        .containsExactlyInAnyOrder("status", "www_authenticate", "body");
    assertThat(response.getStatus()).isEqualTo(expect.get("status").asInt());
    assertThat(response.getHeader("WWW-Authenticate"))
        .isEqualTo(expect.get("www_authenticate").asString());
    assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo(expect.get("body").asString());
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "openai", "answer.json").toFile());
  }
}
