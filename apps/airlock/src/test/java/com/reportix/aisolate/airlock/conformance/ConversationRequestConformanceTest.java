package com.reportix.aisolate.airlock.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/conversations/request.json}: the chat request's {@code conversation}, as
 * the served airlock reads it and as its audit line names it. Shared with the Python airlock.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {AirlockTestConfig.class, ConversationRequestConformanceTest.Documents.class})
@Import(ConversationRequestConformanceTest.Stubs.class)
class ConversationRequestConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** short-app admits Eric through its space's roles and has no tools: its model answers alone. */
  private static final String PATH = "/v1/spaces/hr-acme/airlocks/short-app/versions/v1/chat";

  static final class Documents
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(
              "aisolate.config.dir="
                  + Path.of("src/test/resources/documents-security").toAbsolutePath())
          .applyTo(context);
    }
  }

  @TestConfiguration
  static class Stubs {
    @Bean
    @Primary
    ScriptedChatModel scriptedChatModel() {
      return new ScriptedChatModel();
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired ScriptedChatModel model;

  @BeforeEach
  void resetModel() {
    model.reset();
  }

  static Stream<Arguments> cases() {
    List<Arguments> cases = new ArrayList<>();
    read().path("cases").forEach(c -> cases.add(arguments(named(c.path("id").asString(), c))));
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenARequestBody_whenChat_thenRefusedBeforeAnyLineOrTheLineNamesItsConversation(
      JsonNode request) {
    // Arrange: one answer for each way of asking
    model.answer("Hello.").answer("Hello.");
    String eric = Tokens.forUser("eric", "password");
    String body = request.path("body").asString();

    // Act: the stream and the JSON answer are two handlers, and each reads the request
    List<HttpResponse<String>> responses =
        Stream.of("text/event-stream", "application/json")
            .map(accept -> chat(eric, accept, body))
            .toList();

    // Assert
    JsonNode expect = request.path("expect");
    if (expect.has("status")) {
      assertThat(responses)
          .extracting(HttpResponse::statusCode)
          .containsExactly(expect.path("status").asInt(), expect.path("status").asInt());
      if (expect.has("detail")) {
        assertThat(responses)
            .extracting(response -> JSON.readTree(response.body()).path("detail").asString())
            .containsExactly(expect.path("detail").asString(), expect.path("detail").asString());
      }
      assertThat(audit.lines()).isEmpty();
      assertThat(model.prompts()).isEmpty();
    } else {
      assertThat(responses).extracting(HttpResponse::statusCode).containsExactly(200, 200);
      assertThat(audit.events())
          .hasSize(2)
          .allSatisfy(line -> {
            assertThat(line.path("outcome").asString()).isEqualTo("answered");
            // get, not path: a line without the key fails, as one with another value does
            assertThat(line.get("conversation")).isEqualTo(expect.get("conversation"));
          });
    }
  }

  private HttpResponse<String> chat(String bearer, String accept, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + PATH))
            .header("Content-Type", "application/json")
            .header("Accept", accept)
            .POST(HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build());
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "conversations", "request.json").toFile());
  }
}
