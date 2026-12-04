package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.Documents;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.DiscoveredAirlock;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The discovery pod as the controller renders it: the discovery mount and no documents, so no
 * airlock's code, data source or model. Every user's token reaches it through the shared Service.
 * The mount holds the fixture's airlocks and tools-desk, whose tools agents reaches through the
 * door and whose chat is asked through the Acme chat.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {AirlockTestConfig.class, DiscoveryPodIntegrationTest.Pod.class})
@Import(ChatEndpointSecurityTest.Stubs.class)
class DiscoveryPodIntegrationTest {

  private static final String TOOLS_DESK =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: tools-desk}
      spec:
        space: hr-acme
        displayName: Tools desk
        access: {roles: [employee], callers: [acme-chat], toolCallers: [agents]}
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: tools-desk-v1}
      spec:
        airlock: tools-desk
        version: v1
        llm: qwen
        prompt: You answer through the door.
      """;

  /**
   * One space's file, as the controller projects it into the mount: the fixture's airlocks, tools
   * desk with its door, and a gateway of hr-assistant beside its v1. hr-assistant keeps
   * conversations.
   */
  static final class Pod implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      try {
        Path mount = Files.createTempDirectory("aisolate-discovery");
        // hr-assistant keeps conversations here; founders-finance says nothing of them
        Path documents = Files.createTempDirectory("aisolate-documents");
        try (var files = Files.list(Documents.DIR)) {
          for (Path file : files.toList()) {
            Files.writeString(
                documents.resolve(file.getFileName()),
                Files.readString(file)
                    .replace(
                        "displayName: Acme HR assistant",
                        "displayName: Acme HR assistant\n  conversations: {keep: true}"));
          }
        }
        Files.writeString(documents.resolve("tools-desk.yaml"), TOOLS_DESK);
        Files.writeString(
            documents.resolve("hr-assistant-gateway.yaml"),
            """
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: hr-assistant-gateway}
            spec:
              airlock: hr-assistant
              version: gateway
              gateway: {models: [qwen, nomic]}
            """);
        Files.writeString(
            mount.resolve("hr-acme.json"),
            DiscoveredAirlock.toJson(DiscoveredAirlock.of(ConfigurationLoader.load(documents))));
        TestPropertyValues.of("aisolate.config.discovery-dir=" + mount).applyTo(context);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort int port;
  @Autowired ScriptedChatModel model;

  private final String nora = Tokens.forUser("nora", "password");

  @Test
  void givenDiscoveryPod_whenListAirlocks_thenTheMountsAirlocksAdmittingTheToken() {
    // Arrange
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/airlocks")).GET();

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, nora).build());

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body())
        .contains("founders-finance")
        .contains("\"space\":\"hr-acme\"")
        .contains("/v1/spaces/hr-acme/airlocks/hr-assistant/versions/v1/chat");
  }

  @Test
  void givenDiscoveryPod_whenListAirlocks_thenConversationsFollowsDescription() {
    // Arrange
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/airlocks")).GET();

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, nora).build());

    // Assert: the airlock that keeps them says true, the other false, each right after its
    // description (founders-finance has none, so right after its name)
    assertThat(response.body())
        .contains(
            "\"description\":\"Answers people, pay and HR document questions.\","
                + "\"conversations\":true")
        .contains("\"name\":\"Founders finance\",\"description\":\"\",\"conversations\":false");
  }

  @Test
  void givenAChatVersionAndAGateway_whenListAirlocks_thenEachWithItsKindAndOnlyWhatItServes() {
    // Arrange
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/airlocks")).GET();

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, nora).build());

    // Assert: a gateway's endpoint is the base URL an OpenAI client is given, and it lists its
    // models where a chat version lists its tools; neither carries the other's field, so a reader
    // that knows chat versions alone reads one as before
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode versions =
        JSON.readTree(response.body())
            .valueStream()
            .filter(airlock -> airlock.path("id").asString().equals("hr-assistant"))
            .findFirst()
            .orElseThrow()
            .path("versions");
    assertThat(versions.size()).isEqualTo(2);
    JsonNode gateway = versions.get(0);
    assertThat(gateway.path("version").asString()).isEqualTo("gateway");
    assertThat(gateway.path("kind").asString()).isEqualTo("gateway");
    assertThat(gateway.path("endpoint").asString())
        .isEqualTo(
            "http://localhost:8080/v1/spaces/hr-acme/airlocks/hr-assistant/versions/gateway/openai/v1");
    assertThat(gateway.path("models").valueStream().map(JsonNode::asString))
        .containsExactly("qwen", "nomic");
    assertThat(gateway.has("tools")).isFalse();
    JsonNode chat = versions.get(1);
    assertThat(chat.path("version").asString()).isEqualTo("v1");
    assertThat(chat.path("kind").asString()).isEqualTo("chat");
    assertThat(chat.path("endpoint").asString())
        .isEqualTo(
            "http://localhost:8080/v1/spaces/hr-acme/airlocks/hr-assistant/versions/v1/chat");
    assertThat(chat.path("tools").valueStream().map(JsonNode::asString))
        .containsExactly("read_records", "aggregate_records");
    assertThat(chat.has("models")).isFalse();
  }

  @Test
  void givenAPersonThroughAToolCaller_whenListAirlocks_thenToolsDeskWithTheDoorBesideTheChat() {
    // Arrange: eric holds employee and comes through agents, tools-desk's one tool caller
    String eric = Tokens.forUser(Keycloak.usersIssuerUri(), "agents", "eric", "password");

    // Act
    HttpResponse<String> response = list(eric);

    // Assert: the door's endpoint where the door admits him, the chat's kept, and no door named on
    // hr-assistant, which its chat lists him on and which has no tool caller
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode airlocks = JSON.readTree(response.body());
    assertThat(airlocks.valueStream().map(airlock -> airlock.path("id").asString()))
        .containsExactly("hr-assistant", "tools-desk");
    JsonNode version = airlocks.get(1).path("versions").get(0);
    assertThat(version.path("endpoint").asString())
        .isEqualTo("http://localhost:8080/v1/spaces/hr-acme/airlocks/tools-desk/versions/v1/chat");
    assertThat(version.path("tools_endpoint").asString())
        .isEqualTo("http://localhost:8080/v1/spaces/hr-acme/airlocks/tools-desk/versions/v1/mcp");
    assertThat(airlocks.get(0).path("versions").get(0).has("tools_endpoint")).isFalse();
  }

  @Test
  void givenAPersonThroughACallerOfTheChatAlone_whenListAirlocks_thenNoDoorNamed() {
    // Arrange: eric again, through the Acme chat, which may ask tools-desk's chat and not its door
    String eric = Tokens.forUser("eric", "password");

    // Act
    HttpResponse<String> response = list(eric);

    // Assert: tools-desk is listed for its chat, and the key is absent rather than null
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(
            JSON.readTree(response.body())
                .valueStream()
                .map(airlock -> airlock.path("id").asString()))
        .containsExactly("hr-assistant", "tools-desk");
    assertThat(response.body())
        .contains("/v1/spaces/hr-acme/airlocks/tools-desk/versions/v1/chat")
        .doesNotContain("tools_endpoint")
        .doesNotContain("/mcp");
  }

  private HttpResponse<String> list(String bearer) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/airlocks")).GET();
    return Http.send(Http.bearer(request, bearer).build());
  }

  @Test
  void givenNoToken_whenListAirlocks_then401() {
    // Arrange
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/airlocks"))
            .GET()
            .build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert
    assertThat(response.statusCode()).isEqualTo(401);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/v1/spaces/hr-acme/airlocks/hr-assistant/versions/v1/chat",
        "/v1/spaces/hr-acme/airlocks/retired/versions/v1/chat"
      })
  void givenDiscoveryPod_whenChat_then404AndNoModelCall(String path) {
    // Arrange: a listed airlock whose own Ingress rule is missing, and one nobody lists
    model.reset();
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"what is my salary\"}"));

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, nora).build());

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.headers().firstValue("x-aisolate-revision")).isEmpty();
    assertThat(model.prompts()).isEmpty();
  }
}
