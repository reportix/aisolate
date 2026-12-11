package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.chat.HandlerCatalog;
import com.reportix.aisolate.airlock.domain.chat.Lenders;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.domain.door.DoorLimit;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeHandlerCatalog;
import com.reportix.aisolate.airlock.support.FakeLenders;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.sdk.Verdict;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The door as an MCP client meets it: the SDK's own client connects, lists and is refused what the
 * door does not serve. The tool server is a stub listing three tools, of which acme-hr's v1 lists
 * two, in another order. Its v1 borrows read_headcount from hr-contracts too, which borrowed.json
 * lends it.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = {AirlockTestConfig.class, DoorIntegrationTest.Documents.class})
@Import(DoorIntegrationTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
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

  /** What the MCP client's failure quotes: the person's token and the statement it ran. */
  private static final String TOKEN_IN_THE_FAILURE = "eyJhbGciOiJSUzI1NiJ9.a-persons-token";

  private static final String STATEMENT_IN_THE_FAILURE =
      "SELECT full_name, gross_salary FROM conf.compensation";

  /** How often a handler of the version ran, of any stage. */
  static final AtomicInteger HANDLERS_RUN = new AtomicInteger();

  /** How often the pod asked for the version's handlers. */
  static final AtomicInteger HANDLERS_ASKED = new AtomicInteger();

  /**
   * The security tests' documents, acme-hr's v1 borrowing hr-contracts' read_headcount after its
   * own two tools: a copy, so no other test's version borrows.
   */
  static final class Documents
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final String OWN_TOOLS = "  tools: [read_records, aggregate_records]\n  jar:";

    @Override
    public void initialize(ConfigurableApplicationContext context) {
      Path security = Path.of("src/test/resources/documents-security").toAbsolutePath();
      try {
        Path copy = Files.createTempDirectory("door-documents");
        // Deleted at exit in the reverse order: its files, then the directory
        copy.toFile().deleteOnExit();
        for (String file : List.of("space.yaml", "airlocks.yaml", "airlock-versions.yaml")) {
          Files.writeString(copy.resolve(file), Files.readString(security.resolve(file)))
              .toFile()
              .deleteOnExit();
        }
        Path versions = copy.resolve("airlock-versions.yaml");
        String written = Files.readString(versions);
        if (!written.contains(OWN_TOOLS)) {
          throw new IllegalStateException("acme-hr's v1 no longer lists " + OWN_TOOLS);
        }
        Files.writeString(
            versions,
            written.replace(
                OWN_TOOLS,
                "  tools: [read_records, aggregate_records, hr-contracts/read_headcount]\n  jar:"));
        TestPropertyValues.of(
                "aisolate.config.dir=" + copy,
                "aisolate.tool-server.url=http://hr-acme-acme-hr-mcp-server:8081/mcp")
            .applyTo(context);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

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
          .tool(
              "aggregate_records",
              AGGREGATE_SCHEMA,
              args -> {
                if (args.containsKey("boom")) {
                  // As an MCP client's failure may read: the request it was building, and more
                  throw new IllegalStateException(
                      "POST /mcp Authorization: Bearer "
                          + TOKEN_IN_THE_FAILURE
                          + " failed while running "
                          + STATEMENT_IN_THE_FAILURE);
                }
                return FakeToolClient.evidence(1);
              })
          .tool("read_all_records", READ_ALL_SCHEMA, args -> FakeToolClient.evidence(2))
          .tool("read_records", READ_SCHEMA, args -> FakeToolClient.evidence(1, "own-record"));
    }

    /** borrowed.json lends acme-hr read_headcount, which hr-contracts' list holds. */
    @Bean
    @Primary
    Lenders fakeLenders() {
      return new FakeLenders()
          .lending(FakeLenders.HR_CONTRACTS)
          .tool(
              "hr-contracts",
              "read_headcount",
              READ_ALL_SCHEMA,
              args -> FakeToolClient.evidence(1));
    }

    /**
     * The version's handlers, one of each stage, as its jar would give them: a question to its chat
     * runs them all, a call through its door must run none.
     */
    @Bean
    @Primary
    HandlerCatalog countingHandlerCatalog() {
      FakeHandlerCatalog handlers =
          new FakeHandlerCatalog()
              .contextPreparation(
                  "Preparation", 0, (exchange, aisolate) -> HANDLERS_RUN.incrementAndGet())
              .memory("Memory", 0, (exchange, aisolate) -> HANDLERS_RUN.incrementAndGet())
              .verifier(
                  "Verifier",
                  0,
                  (answer, evidence, aisolate) -> {
                    HANDLERS_RUN.incrementAndGet();
                    return Verdict.pass("counted");
                  });
      return airlock -> {
        HANDLERS_ASKED.incrementAndGet();
        return handlers.resolveHandlers(airlock);
      };
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String DOOR = "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/mcp";

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired ScriptedChatModel model;
  @Autowired McpToolClient toolServer;
  @Autowired Lenders lenders;

  /** The pod's own, spied on so one test can break it. */
  @MockitoSpyBean DoorLimit limit;

  @BeforeEach
  void reset() {
    model.reset();
    HANDLERS_RUN.set(0);
    HANDLERS_ASKED.set(0);
  }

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
  void givenAVersionThatBorrows_whenItsDoorIsListed_thenNoBorrowedToolIsThere() {
    // Arrange: acme-hr's v1 lists hr-contracts/read_headcount, which borrowed.json lends it
    try (McpSyncClient client = client(agents("eric"))) {
      client.initialize();

      // Act
      List<McpSchema.Tool> tools = client.listTools().tools();

      // Assert: its own tools alone, under no name of the borrowed one; no lending airlock was
      // asked, nor borrowed.json read
      assertThat(tools)
          .extracting(McpSchema.Tool::name)
          .containsExactly("read_records", "aggregate_records");
      FakeLenders fake = (FakeLenders) lenders;
      assertThat(fake.reads()).isZero();
      assertThat(fake.lists()).isEmpty();
      assertThat(fake.calls()).isEmpty();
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
  void givenAToolCaller_whenItCallsAListedTool_thenItGetsTheEvidenceTextAndItsStructuredContent() {
    // Arrange
    try (McpSyncClient client = client(agents("eric"))) {
      client.initialize();

      // Act
      McpSchema.CallToolResult result =
          client.callTool(
              new McpSchema.CallToolRequest("read_records", Map.of("entity", "hr.compensation")));

      // Assert: the server's text as it wrote it, its parse beside it, no _meta passed on
      String evidence = FakeToolClient.evidence(1, "own-record");
      assertThat(result.isError()).isFalse();
      assertThat(result.content())
          .singleElement()
          .isInstanceOfSatisfying(
              McpSchema.TextContent.class, text -> assertThat(text.text()).isEqualTo(evidence));
      assertThat(JSON.<JsonNode>valueToTree(result.structuredContent()))
          .isEqualTo(JSON.readTree(evidence));
      assertThat(result.meta()).isNull();
      assertThat(audit.events())
          .singleElement()
          .satisfies(line -> {
            assertThat(line.path("event").asString()).isEqualTo("tool_call");
            assertThat(line.path("outcome").asString()).isEqualTo("answered");
            assertThat(line.path("tools").path(0).path("rules"))
                .isEqualTo(JSON.readTree("[\"own-record\"]"));
          });
    }
  }

  @Test
  void givenTheMcpClientThrowsQuotingATokenAndAStatement_whenAToolCallerCalls_thenAFixedSentence(
      CapturedOutput log) {
    // Arrange: the client's failure quotes what it was sending; none of it may leave the pod or
    // reach its log
    String call =
        "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
            + "{\"name\":\"aggregate_records\",\"arguments\":{\"entity\":\"hr\",\"boom\":true}}}";

    // Act
    HttpResponse<String> response = post(agents("eric"), call);

    // Assert: the caller is told the pod's sentence, the log names the failure's type alone, the
    // line holds the call as failed
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\","
                    + "\"text\":\"the tool server could not be reached\"}],\"isError\":true}}"));
    // Named as the door's call, so the pod's log tells it from a lent one
    assertThat(log.getAll())
        .contains(
            "the door's call to tool aggregate_records of hr-acme/acme-hr/v1 failed:"
                + " IllegalStateException");
    assertThat(List.of(response.body(), log.getAll()))
        .allSatisfy(text ->
            assertThat(text).doesNotContain(TOKEN_IN_THE_FAILURE, STATEMENT_IN_THE_FAILURE));
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.path("outcome").asString()).isEqualTo("error");
          assertThat(line.path("tools").path(0).path("error").asString()).isEqualTo("failed");
          assertThat(line.path("tools").path(0).path("args").isNull()).isTrue();
        });
  }

  @Test
  void givenTheDoorBreaksUnexpectedly_whenAToolCallerCalls_then500AndTheFailuresTypeAlone(
      CapturedOutput log) {
    // Arrange: a bug past admission, whose message quotes what it held
    int relaysBefore = ((FakeToolClient) toolServer).relays().size();
    doThrow(new IllegalStateException("no window for " + TOKEN_IN_THE_FAILURE))
        .when(limit)
        .tryAcquire(anyString());
    String call =
        "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
            + "{\"name\":\"read_records\",\"arguments\":{\"entity\":\"hr.compensation\"}}}";

    // Act
    HttpResponse<String> response = post(agents("eric"), call);

    // Assert: the problem 500, as at the chat; the pod's log names the type alone, with no trace;
    // nothing was relayed, so no line
    assertThat(response.statusCode()).isEqualTo(500);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(JSON.readTree("{\"title\":\"Internal Server Error\",\"status\":500}"));
    String failed = "the door of hr-acme/acme-hr/v1 failed: IllegalStateException";
    assertThat(log.getAll()).contains(failed);
    // From the failure on: no frame of its trace (a context started for this test may log its own
    // before it)
    assertThat(log.getAll().substring(log.getAll().indexOf(failed))).doesNotContain("\tat ");
    assertThat(List.of(response.body(), log.getAll()))
        .allSatisfy(text -> assertThat(text).doesNotContain(TOKEN_IN_THE_FAILURE));
    assertThat(((FakeToolClient) toolServer).relays()).hasSize(relaysBefore);
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenArgumentsDeeperThanACallsLineHolds_whenAToolCallerCalls_then400AndNothingRelayed(
      CapturedOutput log) {
    // Arrange: 498 objects, one level more than the line holds below its root; eric through agents
    // is admitted, so only the reading stands between the call and its relay
    int relaysBefore = ((FakeToolClient) toolServer).relays().size();
    String call =
        "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
            + "{\"name\":\"read_records\",\"arguments\":"
            + "{\"a\":".repeat(498)
            + "1"
            + "}".repeat(498)
            + "}}";

    // Act
    HttpResponse<String> response = post(agents("eric"), call);

    // Assert: refused as a body that is no call, no id; on this pod, which writes its lines in
    // clear, nothing went out without its line: nothing relayed, counted, written or dropped
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.body())
        .isEqualTo(
            "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32602,"
                + "\"message\":\"Invalid params\"}}");
    assertThat(((FakeToolClient) toolServer).relays()).hasSize(relaysBefore);
    verify(limit, never()).tryAcquire(anyString());
    assertThat(audit.lines()).isEmpty();
    assertThat(log.getAll()).doesNotContain("audit line for", "{\"a\":{\"a\":");
  }

  @Test
  void
      givenAVersionWithAPreparatorAMemoryAndAVerifier_whenAToolCallerCalls_thenNoneRunsNorAModel() {
    // Arrange: the catalog serves the version one handler of each stage
    try (McpSyncClient client = client(agents("eric"))) {
      client.initialize();

      // Act
      McpSchema.CallToolResult result =
          client.callTool(
              new McpSchema.CallToolRequest("read_records", Map.of("entity", "hr.compensation")));

      // Assert: the call is the tool's alone; nothing else of an exchange runs
      assertThat(result.isError()).isFalse();
      assertThat(((FakeToolClient) toolServer).relays()).isNotEmpty();
      assertThat(HANDLERS_ASKED.get()).isZero();
      assertThat(HANDLERS_RUN.get()).isZero();
      assertThat(model.prompts()).isEmpty();
    }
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
