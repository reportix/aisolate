package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The door as an MCP client meets it: the SDK's own client connects, lists and is refused what the
 * door does not serve. The tool server is a stub listing three tools, of which acme-hr's v1 lists
 * two, in another order.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {AirlockTestConfig.class, ChatEndpointSecurityTest.Documents.class})
@Import(DoorIntegrationTest.Stubs.class)
class DoorIntegrationTest {

  private static final String READ_SCHEMA =
      "{\"type\":\"object\",\"properties\":{\"entity\":{\"type\":\"string\","
          + "\"description\":\"the entity to read\"}},\"required\":[\"entity\"],"
          + "\"additionalProperties\":false}";

  private static final String AGGREGATE_SCHEMA =
      "{\"type\":\"object\",\"properties\":{\"entity\":{\"type\":\"string\"},"
          + "\"group_by\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},"
          + "\"required\":[\"entity\"]}";

  private static final String READ_ALL_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

  @TestConfiguration
  static class Stubs {
    @Bean
    @Primary
    ScriptedChatModel scriptedChatModel() {
      return new ScriptedChatModel();
    }

    /**
     * The server's order differs from the version's, and it lists one tool the version does not.
     */
    @Bean
    @Primary
    McpToolClient fakeToolClient() {
      return new FakeToolClient()
          .tool("aggregate_records", AGGREGATE_SCHEMA, args -> FakeToolClient.evidence(1))
          .tool("read_all_records", READ_ALL_SCHEMA, args -> FakeToolClient.evidence(2))
          .tool("read_records", READ_SCHEMA, args -> FakeToolClient.evidence(1, "own-record"));
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String DOOR = "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/mcp";

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired ScriptedChatModel model;

  @Test
  void givenAToolCaller_whenItConnectsAndLists_thenItGetsTheVersionsToolsAlone() {
    // Arrange: eric holds a role of hr-acme and comes through agents, acme-hr's tool caller
    try (McpSyncClient client = client(agents("eric"))) {

      // Act
      McpSchema.InitializeResult initialized = client.initialize();
      List<McpSchema.Tool> tools = client.listTools().tools();

      // Assert: the version's tools in its order, each as its server lists it; nothing else
      assertThat(initialized.protocolVersion()).isEqualTo("2025-11-25");
      assertThat(initialized.serverInfo().name()).isEqualTo("hr-acme/acme-hr");
      assertThat(initialized.serverInfo().version()).isEqualTo("v1");
      assertThat(initialized.capabilities().tools().listChanged()).isFalse();
      assertThat(tools)
          .extracting(
              McpSchema.Tool::name, McpSchema.Tool::description, McpSchema.Tool::inputSchema)
          .containsExactly(
              tuple("read_records", "read_records description", schema(READ_SCHEMA)),
              tuple(
                  "aggregate_records", "aggregate_records description", schema(AGGREGATE_SCHEMA)));
      // Neither a line nor a model call: the door lists, it does not exchange
      assertThat(audit.lines()).isEmpty();
      assertThat(model.prompts()).isEmpty();
    }
  }

  @Test
  void givenAToolCallerOfTheHandshakesFirstEra_whenItConnects_thenItsVersionIsKept() {
    // Arrange: an initialize of 2024-11-05, as the oldest client of the handshake era sends it
    String initialize =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
            + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"an agent\",\"version\":\"1.0\"}}}";

    // Act
    HttpResponse<String> response = post(agents("eric"), initialize);

    // Assert: answered in that version, the door's name and capabilities as the design gives them
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2024-11-05\","
                    + "\"capabilities\":{\"tools\":{\"listChanged\":false}},"
                    + "\"serverInfo\":{\"name\":\"hr-acme/acme-hr\",\"version\":\"v1\"}}}"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"7", "5000000000", "9223372036854775807", "\"q-7\""})
  void givenAToolCaller_whenItListsWithAnyIdTheDoorTakes_thenTheAnswerCarriesThatId(String id) {
    // Arrange: an int, a long, the largest long and a string; one past a long is a 400
    String list = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/list\"}";

    // Act
    HttpResponse<String> response = post(agents("eric"), list);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("id")).isEqualTo(JSON.readTree(id));
    assertThat(JSON.readTree(response.body()).path("result").path("tools").isArray()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"ping", "server/discover", "resources/list", "notifications/initialized"})
  void givenAToolCaller_whenAMethodTheDoorDoesNotServe_thenMethodNotFoundAndNoLine(String method) {
    // Arrange: the SDK's server would answer ping itself; the door serves its three methods alone,
    // and a notification's name sent as a request is no notification
    String request = "{\"jsonrpc\":\"2.0\",\"id\":\"q-7\",\"method\":\"" + method + "\"}";

    // Act
    HttpResponse<String> response = post(agents("eric"), request);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":\"q-7\",\"error\":{\"code\":-32601,"
                    + "\"message\":\"Method not found: "
                    + method
                    + "\"}}"));
    assertThat(audit.lines()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"notifications/initialized", "notifications/cancelled"})
  void givenAToolCaller_whenItNotifies_then202WithNoBodyAndNoLine(String method) {
    // Arrange: a notification has no id, and nothing answers it
    String notification = "{\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\"}";

    // Act
    HttpResponse<String> response = post(agents("eric"), notification);

    // Assert
    assertThat(response.statusCode()).isEqualTo(202);
    assertThat(response.body()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenStartedPod_whenTheSdksServerWouldLogAtInfoOrWarn_thenNothingIsLogged() {
    // Arrange: it logs a caller's client info, and a call's structured content, as given: a
    // newline in either could start a line that reads as audit on stdout
    Logger server =
        LoggerFactory.getLogger("io.modelcontextprotocol.server.McpStatelessAsyncServer");

    // Act
    boolean warns = server.isWarnEnabled();

    // Assert
    assertThat(warns).isFalse();
  }

  private McpSyncClient client(String bearer) {
    return McpClient.sync(
            HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .endpoint(DOOR)
                .httpRequestCustomizer((request, method, uri, body, context) ->
                    request.header("Authorization", "Bearer " + bearer))
                .build())
        .requestTimeout(Duration.ofSeconds(20))
        .build();
  }

  private HttpResponse<String> post(String bearer, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + DOOR))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build());
  }

  /** A person's token through agents, acme-hr's one tool caller. */
  private static String agents(String username) {
    return Tokens.forUser(Keycloak.usersIssuerUri(), "agents", username, "password");
  }

  private static Map<String, Object> schema(String json) {
    return JSON.readValue(json, new TypeReference<Map<String, Object>>() {});
  }
}
