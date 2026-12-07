package com.reportix.aisolate.airlock.application;

import static com.reportix.aisolate.airlock.support.LentFixture.OTHER_SECRET;
import static com.reportix.aisolate.airlock.support.LentFixture.SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.door.DoorCalls;
import com.reportix.aisolate.airlock.domain.door.DoorLimit;
import com.reportix.aisolate.airlock.infrastructure.config.RevisionHeaderFilter;
import com.reportix.aisolate.airlock.infrastructure.lending.LendingGate;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.LentFixture;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import com.reportix.aisolate.airlock.support.TestIssuer;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.DiscoveredAirlock;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.identity.TracingConfig;
import com.reportix.aisolate.identity.testing.Http;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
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
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The lending entry as a borrowing airlock's pod meets it, on the pod's lending port: the SDK's own
 * MCP client with a person's token, a lending's secret and the stated version, the version's MCP
 * server a fake that records each relay. The pod lends from hr-acme/hr-contracts/v2, whose access a
 * test may change; lent.json is lent-file.json's: workforce-cost is lent read_records and
 * count_records, which the MCP server does not list, budget-view aggregate_records. Its own issuer
 * gives any claims, so a test asks with a machine client or a person through any client.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = LendingEntryIntegrationTest.Pod.class)
@Import(LendingEntryIntegrationTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
class LendingEntryIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  static final TestIssuer ISSUER = TestIssuer.start();

  /** The versions the pod serves: the lender alone, unless a test serves others. */
  static final AtomicReference<List<AirlockDefinition>> SERVED =
      new AtomicReference<>(List.of(lender(List.of("acme-chat"), List.of("agents"))));

  /** The pod's clock, which the door's limit reads: each test moves it a day on. */
  static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-05T10:00:00Z"));

  /** Every token the pod decoded, so that a test shows none was looked at. */
  static final AtomicInteger DECODED = new AtomicInteger();

  private static final String NOT_FOUND = "{\"status\":404,\"title\":\"Not Found\"}";

  /**
   * What the lending port's 404 may carry: the HTTP server's own framing, no header of the pod's.
   */
  private static final Set<String> FRAMING =
      Set.of("content-type", "content-length", "date", "connection", "keep-alive");

  private static final String DOOR = "/v1/spaces/hr-acme/airlocks/hr-contracts/versions/v2/mcp";

  /** The version's MCP server's silent deny: its empty result, no rows, no rule matched. */
  private static final String SILENT_DENY =
      "{\"entity\":\"\",\"row_count\":0,\"columns\":[],\"rows\":[],\"rule_version\":\"7b2280eab4b5\","
          + "\"rules\":[],\"sql_hash\":\"\",\"labels\":null,\"obligations_hash\":\"\","
          + "\"data_source\":\"acme_hr\"}";

  /** What the MCP client's failure quotes: the person's token. */
  private static final String TOKEN_IN_THE_FAILURE = "eyJhbGciOiJSUzI1NiJ9.a-persons-token";

  private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";

  @TempDir static Path lending;

  static final class Pod implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(ISSUER.properties())
          .and(AirlockTestConfig.LLMS)
          .and(
              // Documents the start reads; the served versions replace them (Stubs)
              "aisolate.config.dir="
                  + Path.of("src/test/resources/documents-security").toAbsolutePath(),
              "aisolate.tool-server.url=http://hr-acme-hr-contracts-mcp-server:8081/mcp",
              "aisolate.tools.calls-per-minute=2")
          .applyTo(context);
    }
  }

  @DynamicPropertySource
  static void lendingPort(DynamicPropertyRegistry properties) {
    properties.add("aisolate.lending.dir", lending::toString);
    properties.add("aisolate.lending.port", () -> "0");
  }

  @TestConfiguration
  static class Stubs {
    @Bean
    @Primary
    ScriptedChatModel scriptedChatModel() {
      return new ScriptedChatModel();
    }

    /**
     * The version's MCP server: read_records answers a person's row, its silent deny for a call
     * that asks for it, a text that is no evidence for one that asks for that, or fails as an MCP
     * client's failure reads for one that asks for that.
     */
    @Bean
    @Primary
    McpToolClient fakeToolClient() {
      return new FakeToolClient()
          .tool(
              "read_records",
              args -> {
                if (args.containsKey("deny")) {
                  return SILENT_DENY;
                }
                if (args.containsKey("unreadable")) {
                  return "entity,row_count";
                }
                if (args.containsKey("boom")) {
                  throw new IllegalStateException(
                      "POST /mcp Authorization: Bearer "
                          + TOKEN_IN_THE_FAILURE
                          + " AIsolate-Lending: "
                          + SECRET
                          + " failed");
                }
                return FakeToolClient.evidence(1, "own-record");
              })
          .tool("aggregate_records", args -> FakeToolClient.evidence(1));
    }

    @Bean
    @Primary
    AirlockCatalog servedVersions() {
      return new AirlockCatalog() {
        @Override
        public Optional<AirlockDefinition> findAirlock(String id, String version) {
          return SERVED.get().stream()
              .filter(served -> served.id().equals(id) && served.version().equals(version))
              .findFirst();
        }

        @Override
        public List<DiscoveredAirlock> listAirlocks() {
          return List.of();
        }

        @Override
        public List<AirlockDefinition> served() {
          return SERVED.get();
        }

        @Override
        public String revision() {
          return "7b2280eab4b5";
        }
      };
    }

    @Bean
    InstantSource podClock() {
      return NOW::get;
    }

    /** The spans the pod would send to the OTLP endpoint. */
    @Bean
    InMemorySpanExporter spans() {
      return InMemorySpanExporter.create();
    }

    /** The resource server's decoder, counting each call before it decodes. */
    @Bean
    static BeanPostProcessor countedJwtDecoder() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
          if (bean instanceof JwtDecoder decoder) {
            return (JwtDecoder)
                token -> {
                  DECODED.incrementAndGet();
                  return decoder.decode(token);
                };
          }
          return bean;
        }
      };
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired Connector lendingConnector;
  @Autowired McpToolClient toolServer;
  @Autowired ScriptedChatModel model;
  @Autowired InMemorySpanExporter spans;
  @Autowired SdkTracerProvider tracerProvider;

  @Autowired MeterRegistry meters;

  /** The pod's own, spied on so a test can fill its buffer. */
  @MockitoSpyBean AuditLog auditLog;

  /** The pod's own, spied on so a test can break it. */
  @MockitoSpyBean DoorLimit limit;

  private final String eric =
      ISSUER.person("u-eric", "eric@example.com", "workforce-chat", List.of("employee"));
  private final String jasmine =
      ISSUER.person("u-jasmine", "jasmine@example.com", "workforce-chat", List.of());

  @BeforeEach
  void theLender() throws IOException {
    SERVED.set(List.of(lender(List.of("acme-chat"), List.of("agents"))));
    LentFixture.write(lending);
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
    model.reset();
    spans.reset();
    fake().relays().clear();
  }

  @AfterAll
  static void stop() {
    ISSUER.close();
  }

  @Test
  void
      givenALendingsSecretAndAPersonsToken_whenTheSdksClientListsAndCalls_thenTheLentToolsAndTheirRows() {
    // Arrange: eric holds a role hr-contracts lists, through a client no list of it names
    try (McpSyncClient client = client(eric, SECRET)) {

      // Act
      McpSchema.InitializeResult initialized = client.initialize();
      List<McpSchema.Tool> tools = client.listTools().tools();
      McpSchema.CallToolResult result =
          client.callTool(
              new McpSchema.CallToolRequest("read_records", Map.of("entity", "hr.compensation")));

      // Assert: the version's door, named as at its own; the tools lent to workforce-cost that
      // the version and its server list; the rows, relayed with the borrower's mark, as eric
      assertThat(initialized.serverInfo().name()).isEqualTo("hr-acme/hr-contracts");
      assertThat(initialized.serverInfo().version()).isEqualTo("v2");
      assertThat(tools).extracting(McpSchema.Tool::name).containsExactly("read_records");
      String evidence = FakeToolClient.evidence(1, "own-record");
      assertThat(result.isError()).isFalse();
      assertThat(result.content())
          .singleElement()
          .isInstanceOfSatisfying(
              McpSchema.TextContent.class, text -> assertThat(text.text()).isEqualTo(evidence));
      assertThat(JSON.<JsonNode>valueToTree(result.structuredContent()))
          .isEqualTo(JSON.readTree(evidence));
      assertThat(fake().relays())
          .singleElement()
          .satisfies(relay -> {
            assertThat(relay.borrower()).isEqualTo("workforce-cost");
            assertThat(relay.airlock()).isEqualTo("hr-contracts");
            assertThat(relay.version()).isEqualTo("v2");
          });
      assertThat(audit.events())
          .singleElement()
          .satisfies(line -> {
            assertThat(line.path("event").asString()).isEqualTo("tool_call");
            assertThat(line.path("client").asString()).isEqualTo("workforce-chat");
            assertThat(line.path("borrower"))
                .isEqualTo(
                    JSON.readTree(
                        "{\"space\":\"planning\",\"airlock\":\"workforce-cost\",\"version\":\"v1\"}"));
          });
      assertThat(model.prompts()).isEmpty();
    }
  }

  @Test
  void givenTwoBorrowers_whenEachLists_thenEachGetsItsOwnToolsAlone() {
    // Arrange: one person, through both borrowing airlocks
    try (McpSyncClient workforceCost = client(eric, SECRET);
        McpSyncClient budgetView = client(eric, OTHER_SECRET)) {
      workforceCost.initialize();
      budgetView.initialize();

      // Act
      List<McpSchema.Tool> lentToWorkforceCost = workforceCost.listTools().tools();
      List<McpSchema.Tool> lentToBudgetView = budgetView.listTools().tools();

      // Assert: neither learns what is lent to the other
      assertThat(lentToWorkforceCost)
          .extracting(McpSchema.Tool::name)
          .containsExactly("read_records");
      assertThat(lentToBudgetView)
          .extracting(McpSchema.Tool::name)
          .containsExactly("aggregate_records");
      assertThat(audit.lines()).isEmpty();
    }
  }

  @Test
  void givenAPersonWithoutARole_whenTheyList_thenNoToolsNoLineAndTheMcpServerIsNotAsked() {
    // Arrange
    int listingsBefore = fake().listings();

    // Act
    HttpResponse<String> response = entry(jasmine, SECRET, list());

    // Assert: nothing tells them why, as a rule that gives nothing tells nothing
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("result").path("tools"))
        .isEqualTo(JSON.readTree("[]"));
    assertThat(fake().listings()).isEqualTo(listingsBefore);
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenAPersonWithoutARole_whenTheyCall_thenAnEmptyResultOneRefusalAndNothingRelayed() {
    // Act
    HttpResponse<String> response =
        entry(jasmine, SECRET, call("read_records", "{\"entity\":\"hr\"}"));

    // Assert: the pod's own empty result, as the MCP server's silent deny; one refusal, the
    // borrower and the arguments on it
    assertTheSilentDeny(response);
    assertThat(fake().relays()).isEmpty();
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.path("event").asString()).isEqualTo("refusal");
          assertThat(line.path("reason").asString()).isEqualTo("role");
          assertThat(line.path("borrower").path("airlock").asString()).isEqualTo("workforce-cost");
          assertThat(line.path("tools").path(0).path("name").asString()).isEqualTo("read_records");
          assertThat(line.path("tools").path(0).path("args"))
              .isEqualTo(JSON.readTree("{\"entity\":\"hr\"}"));
        });
  }

  @Test
  void givenAnAirlockWhoseCallersAndToolCallersAreEmpty_whenAPersonWithARoleCalls_thenServed() {
    // Arrange: the lending stands where both lists would; a list consulted would refuse eric's
    // client
    SERVED.set(List.of(lender(List.of(), List.of())));

    // Act
    HttpResponse<String> response = entry(eric, SECRET, call("read_records", "{}"));

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("result").path("isError").asBoolean()).isFalse();
    assertThat(fake().relays())
        .singleElement()
        .extracting(FakeToolClient.Relay::borrower)
        .isEqualTo("workforce-cost");
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> assertThat(line.path("event").asString()).isEqualTo("tool_call"));
  }

  @Test
  void givenAnAirlockWhoseToolCallersNameTheClient_whenAPersonWithoutARoleCalls_thenRefused() {
    // Arrange: a token with no e-mail and no role, through a client both lists name and the
    // airlock's clients do not: a list consulted as the machine clients' would admit it
    SERVED.set(List.of(lender(List.of("workforce-chat"), List.of("workforce-chat"))));
    String machine = ISSUER.token(Map.of("sub", "sa-workforce-chat", "azp", "workforce-chat"));

    // Act
    HttpResponse<String> response = entry(machine, SECRET, call("read_records", "{}"));

    // Assert
    assertTheSilentDeny(response);
    assertThat(fake().relays()).isEmpty();
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> assertThat(line.path("reason").asString()).isEqualTo("role"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"the entry", "the door"})
  void
      givenCallsThroughTheDoorAndTheEntry_whenTheyPassTheLimitTogether_thenTheNextIsRefusedAtEither(
          String next) {
    // Arrange: two calls a minute; eric holds the role and comes through agents, the door's tool
    // caller, which the entry consults nothing of
    String throughAgents =
        ISSUER.person("u-eric", "eric@example.com", "agents", List.of("employee"));
    HttpResponse<String> atTheDoor = door(throughAgents, call("read_records", "{}"));
    HttpResponse<String> atTheEntry = entry(throughAgents, SECRET, call("read_records", "{}"));

    // Act
    HttpResponse<String> third =
        "the door".equals(next)
            ? door(throughAgents, call("read_records", "{}"))
            : entry(throughAgents, SECRET, call("read_records", "{}"));

    // Assert: one window, by the token's sub, wherever the calls come from
    assertThat(List.of(atTheDoor, atTheEntry))
        .allSatisfy(answer ->
            assertThat(JSON.readTree(answer.body()).path("result").path("isError").asBoolean())
                .isFalse());
    assertThat(JSON.readTree(third.body()).path("error"))
        .isEqualTo(
            JSON.readTree(
                "{\"code\":-32000,\"message\":\"Tool call limit reached: 2 calls per minute\"}"));
    assertThat(fake().relays()).hasSize(2);
    assertThat(audit.events().getLast().path("reason").asString()).isEqualTo("limit");
  }

  @ParameterizedTest
  @ValueSource(strings = {"eric", "jasmine"})
  void givenAFullBuffer_whenALentToolIsCalled_then503NothingRelayedAndNoLine(String who) {
    // Arrange: failing closed, the pod cannot keep another line; eric holds a role, jasmine none,
    // so her call would be refused with a line: the buffer is asked before the person is judged
    doReturn(false).when(auditLog).accepting();
    String person = "eric".equals(who) ? eric : jasmine;

    // Act
    HttpResponse<String> response = entry(person, SECRET, call("read_records", "{}"));

    // Assert: no lent call without its record
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                "{\"title\":\"Service Unavailable\",\"status\":503,\"detail\":\"audit"
                    + " unavailable\"}"));
    assertThat(fake().relays()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenAFullBuffer_whenTheLentToolsAreListed_thenAnswered() {
    // Arrange: a list leaves no line, so it asks nothing of the buffer
    doReturn(false).when(auditLog).accepting();

    // Act
    HttpResponse<String> response = entry(eric, SECRET, list());

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(names(response)).containsExactly("read_records");
  }

  @Test
  void givenTheEntryBreaksUnexpectedly_whenALentToolIsCalled_then500AndTheFailuresTypeAlone(
      CapturedOutput log) {
    // Arrange: a bug past admission and the tool, whose message quotes what it held
    doThrow(new IllegalStateException("no window for " + TOKEN_IN_THE_FAILURE + " " + SECRET))
        .when(limit)
        .tryAcquire(anyString());

    // Act
    HttpResponse<String> response = entry(eric, SECRET, call("read_records", "{}"));

    // Assert: the problem 500, as at the door; the pod's log names the type alone, with no trace,
    // so neither the token nor the secret reaches it or the error page; nothing was relayed, so
    // no line
    assertThat(response.statusCode()).isEqualTo(500);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(JSON.readTree("{\"title\":\"Internal Server Error\",\"status\":500}"));
    String failed = "the lending entry of hr-acme/hr-contracts/v2 failed: IllegalStateException";
    assertThat(log.getAll()).contains(failed);
    assertThat(log.getAll().substring(log.getAll().indexOf(failed))).doesNotContain("\tat ");
    assertThat(List.of(response.body(), log.getAll()))
        .allSatisfy(text ->
            assertThat(text).doesNotContain(TOKEN_IN_THE_FAILURE, SECRET, Lent.sha256Hex(SECRET)));
    assertThat(fake().relays()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  /** One request at the entry, and the state of the pod it is sent to. */
  record Sent(String who, String secret, String body, boolean fullBuffer) {}

  static Stream<Arguments> requestsAndTheCountersTheyMove() {
    return Stream.of(
        arguments(
            named("a call served", new Sent("eric", SECRET, call("read_records", "{}"), false)),
            1,
            null),
        arguments(
            named(
                "a call refused for the role",
                new Sent("jasmine", SECRET, call("read_records", "{}"), false)),
            0,
            "role"),
        arguments(
            named(
                "a call refused for the tool",
                new Sent("eric", SECRET, call("aggregate_records", "{}"), false)),
            0,
            "tool"),
        arguments(named("a list", new Sent("eric", SECRET, list(), false)), 0, null),
        arguments(
            named(
                "a 404",
                new Sent("eric", LentFixture.UNKNOWN_SECRET, call("read_records", "{}"), false)),
            0,
            null),
        arguments(
            named("a 503", new Sent("eric", SECRET, call("read_records", "{}"), true)), 0, null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsAndTheCountersTheyMove")
  void givenARequestAtTheEntry_whenItEnds_thenTheLendingCountersMoveByItsLine(
      Sent sent, int calls, String refusedFor) {
    // Arrange: the counters as the pod exports them, before
    if (sent.fullBuffer()) {
      doReturn(false).when(auditLog).accepting();
    }
    double callsBefore = counted(AuditLog.LENDING_CALLS);
    double refusalsBefore = counted(AuditLog.LENDING_REFUSALS);
    double servedBefore = servedCalls();
    double refusedBefore = refusedFor == null ? 0 : refusals(refusedFor);

    // Act
    entry("eric".equals(sent.who()) ? eric : jasmine, sent.secret(), sent.body());

    // Assert: a served call once in the lending's calls, by its borrower and tool; a refusal once
    // in its refusals, under its reason; anything without a line in neither
    assertThat(counted(AuditLog.LENDING_CALLS) - callsBefore).isEqualTo(calls);
    assertThat(servedCalls() - servedBefore).isEqualTo(calls);
    assertThat(counted(AuditLog.LENDING_REFUSALS) - refusalsBefore)
        .isEqualTo(refusedFor == null ? 0 : 1);
    if (refusedFor != null) {
      assertThat(refusals(refusedFor) - refusedBefore).isEqualTo(1);
    }
  }

  @Test
  void givenTheMcpServerDeniesALentCall_whenRelayed_thenAnEmptyResultAndAToolCallLineWithNoRows() {
    // Arrange: the two pods read lent.json a moment apart, and the MCP server admits eric no more

    // Act
    HttpResponse<String> response =
        entry(eric, SECRET, call("read_records", "{\"entity\":\"hr\",\"deny\":true}"));

    // Assert: relayed as any result, and recorded as a call that returned no rows, never an error
    // that says why
    JsonNode result = JSON.readTree(response.body()).path("result");
    assertThat(result.path("isError").asBoolean()).isFalse();
    assertThat(result.path("content").path(0).path("text").asString()).isEqualTo(SILENT_DENY);
    assertThat(fake().relays()).hasSize(1);
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.path("event").asString()).isEqualTo("tool_call");
          assertThat(line.path("outcome").asString()).isEqualTo("answered");
          assertThat(line.path("tools").path(0).path("rows").asInt()).isZero();
          assertThat(line.path("tools").path(0).path("error").isNull()).isTrue();
        });
  }

  @Test
  void
      givenTheMcpClientThrowsQuotingATokenAndTheSecret_whenALentToolIsCalled_thenAFixedSentenceAndTheTypeAloneInTheLog(
          CapturedOutput log) {
    // Act
    HttpResponse<String> response =
        entry(eric, SECRET, call("read_records", "{\"entity\":\"hr\",\"boom\":true}"));

    // Assert: the borrower is told the pod's sentence, the log names the failure's type alone,
    // the line holds the call as failed
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\","
                    + "\"text\":\"the tool server could not be reached\"}],\"isError\":true}}"));
    // Named as a lent call, by its borrower, so the lending pod's log tells it from a door call
    assertThat(log.getAll())
        .contains(
            "the lent call from \"workforce-cost\" to tool read_records of hr-acme/hr-contracts/v2"
                + " failed: IllegalStateException");
    assertThat(List.of(response.body(), log.getAll()))
        .allSatisfy(text ->
            assertThat(text).doesNotContain(TOKEN_IN_THE_FAILURE, SECRET, Lent.sha256Hex(SECRET)));
    assertThat(audit.events())
        .singleElement()
        .satisfies(line -> {
          assertThat(line.path("outcome").asString()).isEqualTo("error");
          assertThat(line.path("tools").path(0).path("error").asString())
              .isEqualTo(ToolCallFailedException.FAILED);
        });
  }

  @Test
  void givenTheMcpServerAnswersNoEvidence_whenALentToolIsCalled_thenTheLogNamesTheLentCall(
      CapturedOutput log) {
    // Act
    HttpResponse<String> response =
        entry(eric, SECRET, call("read_records", "{\"entity\":\"hr\",\"unreadable\":true}"));

    // Assert: the borrower is told the pod's sentence; the log names the call by its borrower and
    // the parser's failure by its type, never the text, which holds rows
    assertThat(response.body()).contains(DoorCalls.UNREADABLE);
    assertThat(log.getAll())
        .contains(
            "the lent call from \"workforce-cost\" to tool read_records of hr-acme/hr-contracts/v2"
                + " returned no evidence: ")
        .doesNotContain("entity,row_count");
  }

  @Test
  void givenABorrowersIdHoldingALineBreak_whenItsLentCallFails_thenTheLogNamesItOnOneLine(
      CapturedOutput log) throws IOException {
    // Arrange: the lent file's reader takes any non-empty string as the borrowing airlock's id
    LentFixture.write(
        lending,
        LentFixture.TEXT.replace("\"workforce-cost\"", "\"workforce-cost\\nforged line\""));

    // Act
    entry(eric, SECRET, call("read_records", "{\"entity\":\"hr\",\"boom\":true}"));

    // Assert: escaped as a JSON string, so the id starts no line of its own on stdout
    assertThat(log.getAll())
        .contains(
            "the lent call from \"workforce-cost\\nforged line\" to tool read_records of"
                + " hr-acme/hr-contracts/v2 failed: IllegalStateException")
        .doesNotContain("\nforged line");
  }

  static Stream<Arguments> requestsAtTheEntry() {
    return Stream.of(
        arguments(named("a handshake", Ask.of(true, true, initialize()))),
        arguments(named("a list", Ask.of(true, true, list()))),
        arguments(named("a call served", Ask.of(true, true, call("read_records", "{}")))),
        arguments(
            named("a call refused for the role", Ask.of(false, true, call("read_records", "{}")))),
        arguments(
            named(
                "a call refused for the tool",
                Ask.of(true, true, call("aggregate_records", "{}")))),
        arguments(
            named(
                "a call that failed", Ask.of(true, true, call("read_records", "{\"boom\":true}")))),
        arguments(named("a request with no stated version", Ask.of(true, false, list()))));
  }

  /** One request at the entry: by a person with a role or not, stating a version or not. */
  record Ask(boolean withARole, boolean statingAVersion, String body) {
    static Ask of(boolean withARole, boolean statingAVersion, String body) {
      return new Ask(withARole, statingAVersion, body);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsAtTheEntry")
  void givenAnyRequestAtTheEntry_whenItEnds_thenNoLogLineSpanOrLineHoldsTheSecret(
      Ask ask, CapturedOutput log) {
    // Arrange: a traceparent too, so the request's spans are the ones searched
    String person = ask.withARole() ? eric : jasmine;
    HttpRequest.Builder request =
        entryRequest(person, SECRET, ask.body())
            .header("traceparent", "00-" + TRACE + "-00f067aa0ba902b7-01");
    if (ask.statingAVersion()) {
      request.header(LendingGate.VERSION_HEADER, "v1");
    }

    // Act
    HttpResponse<String> response = Http.send(request.build());

    // Assert: neither the secret nor its hash, in the log, the spans, the line or the answer
    assertThat(response.statusCode()).isIn(200, 400);
    tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
    List<String> exposed =
        Stream.of(
                Stream.of(log.getAll(), response.body()),
                audit.lines().stream(),
                spans.getFinishedSpanItems().stream().map(LendingEntryIntegrationTest::exposed))
            .flatMap(text -> text)
            .toList();
    assertThat(spans.getFinishedSpanItems()).isNotEmpty();
    assertThat(exposed)
        .allSatisfy(text -> assertThat(text).doesNotContain(SECRET, Lent.sha256Hex(SECRET)));
  }

  @Test
  void
      givenAProvenPodsTraceparent_whenItCalls_thenTheLinesTraceIsThatTraceAndTheRootIsNamedLending() {
    // Arrange: the borrowing exchange's trace, as the borrowing pod sends it
    HttpRequest.Builder request =
        entryRequest(eric, SECRET, call("read_records", "{}"))
            .header(LendingGate.VERSION_HEADER, "v1")
            .header("traceparent", "00-" + TRACE + "-00f067aa0ba902b7-01");

    // Act
    HttpResponse<String> response = Http.send(request.build());

    // Assert: both pods' records joined by one trace; the lending's root names the borrower
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(audit.events().getFirst().path("trace_id").asString()).isEqualTo(TRACE);
    tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
    List<SpanData> trace =
        spans.getFinishedSpanItems().stream()
            .filter(span -> span.getTraceId().equals(TRACE))
            .toList();
    SpanData root =
        trace.stream()
            .filter(span -> span.getName().equals("lending hr-acme/hr-contracts"))
            .findFirst()
            .orElseThrow(() ->
                new AssertionError(
                    "no lending root among " + trace.stream().map(SpanData::getName).toList()));
    assertThat(root.getAttributes().get(AttributeKey.stringKey("aisolate.borrower")))
        .isEqualTo("workforce-cost");
    assertThat(trace).extracting(SpanData::getName).contains("admission", "tool read_records");
  }

  @Test
  void givenALentCall_whenItsSpansAreExported_thenEachNamesThisPodsOneInstance() {
    // Arrange: the borrowing exchange's trace, so the call's spans are the ones read
    HttpRequest.Builder request =
        entryRequest(eric, SECRET, call("read_records", "{}"))
            .header(LendingGate.VERSION_HEADER, "v1")
            .header("traceparent", "00-" + TRACE + "-00f067aa0ba902b7-01");

    // Act
    HttpResponse<String> response = Http.send(request.build());
    tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);

    // Assert: the trace store sees one process of this pod's alone, whichever span it reads
    assertThat(response.statusCode()).isEqualTo(200);
    List<String> instances =
        spans.getFinishedSpanItems().stream()
            .filter(span -> span.getTraceId().equals(TRACE))
            .map(span -> span.getResource().getAttribute(TracingConfig.INSTANCE))
            .toList();
    assertThat(instances).isNotEmpty().doesNotContainNull();
    assertThat(Set.copyOf(instances))
        .singleElement()
        .satisfies(id -> assertThat(UUID.fromString(id).version()).isEqualTo(4));
  }

  static Stream<Arguments> podsThatLendFromNoVersion() {
    AirlockDefinition lender = lender(List.of("acme-chat"), List.of("agents"));
    AirlockDefinition gateway =
        new AirlockDefinition(
            "hr-contracts",
            "models",
            "",
            "7b2280eab4b5",
            "hr-acme",
            "hr-contracts",
            lender.access(),
            null,
            List.of(),
            List.of(),
            List.of(),
            null,
            TestAirlocks.NO_HANDLERS,
            false,
            null,
            new AirlockVersionDocument.Gateway(List.of("granite"), List.of()));
    AirlockDefinition v3 =
        new AirlockDefinition(
            "hr-contracts",
            "v3",
            lender.description(),
            lender.revision(),
            lender.spaceId(),
            lender.name(),
            lender.access(),
            lender.model(),
            lender.tools(),
            lender.borrowed(),
            lender.dataSources(),
            lender.systemPrompt(),
            lender.handlers(),
            false,
            null,
            null);
    return Stream.of(
        arguments(named("several versions", List.of(lender, v3))),
        arguments(named("a gateway", List.of(gateway))),
        arguments(named("none", List.of())));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("podsThatLendFromNoVersion")
  void
      givenAPodThatLendsFromNoVersion_whenTheEntryIsAskedWithTheRightSecretAndAValidToken_thenTheLendingPortsOwn404(
          List<AirlockDefinition> served) {
    // Arrange: a lending directory all the same, which the controller gives no such pod
    SERVED.set(served);
    int decodedBefore = DECODED.get();
    HttpRequest request =
        entryRequest(eric, SECRET, call("read_records", "{}"))
            .header(LendingGate.VERSION_HEADER, "v1")
            .build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert: the port's own 404, decided before the token is looked at, as for an unknown secret
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.headers().allValues("Content-Type"))
        .containsExactly("application/problem+json");
    assertThat(response.body()).isEqualTo(NOT_FOUND);
    assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    assertThat(response.headers().firstValue(RevisionHeaderFilter.HEADER)).isEmpty();
    assertThat(
            response.headers().map().keySet().stream()
                .map(name -> name.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet()))
        .isSubsetOf(FRAMING);
    assertThat(DECODED.get() - decodedBefore).isZero();
    assertThat(fake().relays()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  /**
   * hr-acme/hr-contracts/v2: employee by its own roles, reporter its one machine client,
   * read_records, aggregate_records and count_records its tools.
   */
  private static AirlockDefinition lender(List<String> callers, List<String> toolCallers) {
    return new AirlockDefinition(
        "hr-contracts",
        "v2",
        "",
        "7b2280eab4b5",
        "hr-acme",
        "hr-contracts",
        new AirlockDocument.Access(List.of("employee"), callers, List.of("reporter"), toolCallers),
        "granite",
        List.of("read_records", "aggregate_records", "count_records"),
        List.of(),
        List.of(),
        "",
        TestAirlocks.NO_HANDLERS,
        false,
        null,
        null);
  }

  /** Every series of one meter, summed. */
  private double counted(String meter) {
    return meters.find(meter).counters().stream().mapToDouble(Counter::count).sum();
  }

  /** The lent calls workforce-cost made to read_records and were answered. */
  private double servedCalls() {
    return meters
        .find(AuditLog.LENDING_CALLS)
        .tags(
            "airlock",
            "hr-contracts",
            "version",
            "v2",
            "borrower",
            "workforce-cost",
            "tool",
            "read_records",
            "outcome",
            "answered")
        .counters()
        .stream()
        .mapToDouble(Counter::count)
        .sum();
  }

  /** workforce-cost's calls the entry refused for this reason. */
  private double refusals(String reason) {
    return meters
        .find(AuditLog.LENDING_REFUSALS)
        .tags(
            "airlock",
            "hr-contracts",
            "version",
            "v2",
            "borrower",
            "workforce-cost",
            "reason",
            reason)
        .counters()
        .stream()
        .mapToDouble(Counter::count)
        .sum();
  }

  private static void assertTheSilentDeny(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode result = JSON.readTree(response.body()).path("result");
    String text = DoorCalls.emptyEvidence("7b2280eab4b5");
    assertThat(result.path("isError").asBoolean()).isFalse();
    assertThat(result.path("content").path(0).path("text").asString()).isEqualTo(text);
    assertThat(result.path("structuredContent")).isEqualTo(JSON.readTree(text));
  }

  private FakeToolClient fake() {
    return (FakeToolClient) toolServer;
  }

  /** The SDK's client at the entry, as a borrowing airlock's pod would build it. */
  private McpSyncClient client(String bearer, String secret) {
    return McpClient.sync(
            HttpClientStreamableHttpTransport.builder(
                    "http://localhost:" + lendingConnector.getLocalPort())
                .endpoint(LendingGate.PATH)
                .httpRequestCustomizer((request, method, uri, body, context) -> {
                  request.header("Authorization", "Bearer " + bearer);
                  request.header(LendingGate.SECRET_HEADER, secret);
                  request.header(LendingGate.VERSION_HEADER, "v1");
                })
                .build())
        .requestTimeout(Duration.ofSeconds(20))
        .build();
  }

  /** A request at the entry with the three headers. */
  private HttpResponse<String> entry(String bearer, String secret, String body) {
    return Http.send(
        entryRequest(bearer, secret, body).header(LendingGate.VERSION_HEADER, "v1").build());
  }

  /** A request at the entry with the token and the secret, and no stated version yet. */
  private HttpRequest.Builder entryRequest(String bearer, String secret, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:" + lendingConnector.getLocalPort() + LendingGate.PATH))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header(LendingGate.SECRET_HEADER, secret)
            .POST(HttpRequest.BodyPublishers.ofString(body));
    return Http.bearer(request, bearer);
  }

  /** A request through the version's own door, on the pod's own port. */
  private HttpResponse<String> door(String bearer, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + DOOR))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build());
  }

  private static String initialize() {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
        + "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},"
        + "\"clientInfo\":{\"name\":\"a borrowing airlock\",\"version\":\"1.0\"}}}";
  }

  private static String list() {
    return "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
  }

  private static String call(String tool, String arguments) {
    return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\""
        + tool
        + "\",\"arguments\":"
        + arguments
        + "}}";
  }

  private static List<String> names(HttpResponse<String> response) {
    return JSON.readTree(response.body())
        .path("result")
        .path("tools")
        .valueStream()
        .map(tool -> tool.path("name").asString())
        .toList();
  }

  /** What a span carries out of the pod: its name, its attributes, its events, its status. */
  private static String exposed(SpanData span) {
    String events =
        span.getEvents().stream()
            .map(event -> event.getName() + " " + event.getAttributes())
            .collect(Collectors.joining(" "));
    return span.getName()
        + " "
        + span.getAttributes()
        + " "
        + events
        + " "
        + span.getStatus().getDescription();
  }
}
