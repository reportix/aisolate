package com.reportix.aisolate.toolserver.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.config.rules.RuleSet;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import com.reportix.aisolate.identity.TracingConfig;
import com.reportix.aisolate.sdk.Entity;
import com.reportix.aisolate.sdk.Tool;
import com.reportix.aisolate.sdk.ToolPlugin;
import com.reportix.aisolate.toolserver.conformance.ConformanceCases;
import com.reportix.aisolate.toolserver.domain.CustomerDataSources;
import com.reportix.aisolate.toolserver.domain.GovernedQueryService;
import com.reportix.aisolate.toolserver.domain.PluginCatalog;
import com.reportix.aisolate.toolserver.domain.PolicySource;
import com.reportix.aisolate.toolserver.domain.rules.RulesEvaluator;
import com.reportix.aisolate.toolserver.domain.sql.SqlCompiler;
import com.reportix.aisolate.toolserver.support.Containers;
import com.reportix.aisolate.toolserver.support.ToolServerTestConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.databind.JsonNode;

/**
 * {@code conformance/cases/errors/failure-log.json}: a tool call that fails on the real database,
 * or in the plugin's own code, through {@code GovernedToolsConfig}'s tool, and the pod's log it
 * leaves, and the spans, traced by {@code TracingConfig}'s handler as the pod traces them. Served
 * as the test documents' {@code hr-assistant/v1}, which admits the case's caller.
 */
@ExtendWith(OutputCaptureExtension.class)
class ToolFailureLogConformanceTest {

  private static final JsonNode FILE = ConformanceCases.file("errors", "failure-log.json");
  private static final JsonNode FIXTURE = FILE.path("fixture");

  private static HikariDataSource pool;
  private static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();
  private static SdkTracerProvider tracerProvider;
  private static AnnotationConfigApplicationContext tracing;
  private static ObservationRegistry observations;

  private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
  private Level rootLevel;

  static Stream<Arguments> cases() {
    return ConformanceCases.cases(FILE);
  }

  @BeforeAll
  static void seedAndConnect() throws SQLException {
    try (Connection owner = Containers.connect()) {
      seed(owner, FIXTURE.path("table"));
    }
    pool = new HikariDataSource();
    pool.setJdbcUrl(Containers.acme().getJdbcUrl());
    pool.setUsername(Containers.acme().getUsername());
    pool.setPassword(Containers.acme().getPassword());
    pool.setReadOnly(true);
  }

  /** The pod's span handler, {@code TracingConfig}'s, over an in-memory exporter. */
  @BeforeAll
  static void trace() {
    tracerProvider =
        SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(SPANS)).build();
    Tracer tracer =
        new OtelTracer(
            tracerProvider.get("aisolate.toolserver"), new OtelCurrentTraceContext(), event -> {});
    tracing = new AnnotationConfigApplicationContext();
    tracing.registerBean(Tracer.class, () -> tracer);
    tracing.register(TracingConfig.class);
    tracing.refresh();
    observations = ObservationRegistry.create();
    observations
        .observationConfig()
        .observationHandler(tracing.getBean("errorTypeTracingHandler", ObservationHandler.class));
  }

  @AfterAll
  static void close() {
    pool.close();
    tracing.close();
    tracerProvider.close();
  }

  /**
   * The pod logs at INFO, Spring Boot's default; a test JVM may log lower, and the JDBC layer's
   * DEBUG lines are not the pod's.
   */
  @BeforeEach
  void logAsThePod() {
    rootLevel = root.getLevel();
    root.setLevel(Level.INFO);
    SPANS.reset();
  }

  @AfterEach
  void restore() {
    root.setLevel(rootLevel);
    SecurityContextHolder.clearContext();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenToolCallFailingWithMessagesThatQuoteData_whenCalled_thenTheLogGivesTypesAndSqlstateOnly(
      JsonNode testCase, CapturedOutput output) {
    // Arrange
    String tool = FIXTURE.path("tool").asString();
    SyncToolSpecification served = serve(testCase);
    McpSchema.CallToolRequest request = request();
    JsonNode expect = testCase.path("expect");

    // Act
    CallToolResult result = served.callHandler().apply(McpTransportContext.EMPTY, request);

    // Assert: the model and the airlock get what they got before
    assertThat(result.isError()).isTrue();
    assertThat(((McpSchema.TextContent) result.content().getFirst()).text())
        .isEqualTo(expect.path("text").asString());
    assertThat(result.meta())
        .isEqualTo(
            Map.of(
                "error",
                expect.path("error").asString(),
                "data_source",
                FIXTURE.path("data_source").asString()));
    // The record's lines without its frames, each type followed by where it was raised
    List<String> lines = failureRecord(output.getOut() + output.getErr(), tool);
    List<String> named = lines.stream().filter(line -> !line.startsWith("\t")).toList();
    assertThat(named).containsExactlyElementsOf(strings(expect.path("log").path("java")));
    for (int i = 1; i < lines.size(); i++) {
      if (!lines.get(i).startsWith("\t")) {
        assertThat(lines).element(i + 1).asString().startsWith("\tat ");
      }
    }
    // Nor anywhere else in what the pod printed
    for (JsonNode absent : expect.path("absent")) {
      assertThat(output.getAll()).doesNotContain(absent.asString());
    }
    // The spans: the failure by its type, never its message, no exception event
    tracerProvider.forceFlush();
    List<SpanData> spans = SPANS.getFinishedSpanItems();
    SpanData query =
        spans.stream()
            .filter(span -> span.getName().equals("governed query " + tool))
            .findFirst()
            .orElseThrow();
    assertThat(query.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    assertThat(query.getAttributes().get(AttributeKey.stringKey("error.type")))
        .isEqualTo(expect.path("span").path("java").asString());
    for (SpanData span : spans) {
      assertThat(span.getEvents()).noneMatch(event -> event.getName().equals("exception"));
      for (JsonNode absent : expect.path("absent")) {
        assertThat(exposed(span)).doesNotContain(absent.asString());
      }
    }
  }

  /**
   * A JVM out of memory or broken is not the call's failure: the error leaves the tool as thrown,
   * for the JVM and the server to handle, and AIsolate writes no line of its own for it. (A {@code
   * StackOverflowError}, the one {@code VirtualMachineError} a plugin's code causes alone, is the
   * call's failure: case {@code plugin-stack-overflow}.) Java alone: Python has no such errors.
   */
  @ParameterizedTest
  @ValueSource(strings = {"out-of-memory", "internal"})
  void givenJvmErrorInThePluginsCode_whenCalled_thenRethrownAndNoLineOfAIsolates(
      String kind, CapturedOutput output) {
    // Arrange
    SyncToolSpecification served =
        serve(
            ConformanceCases.JSON
                .createObjectNode()
                .set(
                    "raises",
                    ConformanceCases.JSON
                        .createObjectNode()
                        .put("kind", kind)
                        .put("message", "the payslip of Eric Lindholm")));

    // Act
    Throwable thrown =
        catchThrowable(() -> served.callHandler().apply(McpTransportContext.EMPTY, request()));

    // Assert
    assertThat(thrown).isInstanceOf(VirtualMachineError.class);
    assertThat(output.getAll()).doesNotContain("tool " + FIXTURE.path("tool").asString());
  }

  /** Everything a span carries to the collector besides its name and timings. */
  private static String exposed(SpanData span) {
    String events =
        span.getEvents().stream()
            .map(event -> event.getName() + " " + event.getAttributes())
            .collect(Collectors.joining(" "));
    return span.getAttributes() + " " + events + " " + span.getStatus().getDescription();
  }

  /** The case's tool as {@code GovernedToolsConfig} serves it, to the case's caller, signed in. */
  private SyncToolSpecification serve(JsonNode testCase) {
    String tool = FIXTURE.path("tool").asString();
    PluginCatalog catalog =
        new PluginCatalog(
            List.of(plugin(testCase)), List.of(RuleSet.parse(FIXTURE.path("rule_set").toString())));
    PolicySource policies =
        new PolicySource(ConfigurationLoader.load(ToolServerTestConfig.DOCUMENTS));
    GovernedQueryService governedQuery =
        new GovernedQueryService(
            policies,
            () -> Lent.NOTHING,
            new CustomerDataSources(
                Map.of(FIXTURE.path("data_source").asString(), JdbcClient.create(pool))),
            new RulesEvaluator(),
            new SqlCompiler(),
            catalog,
            observations,
            new SimpleMeterRegistry(),
            new IdentityProperties(null, Principal.DEFAULT_ROLES_CLAIM, null));
    signIn(FIXTURE.path("claims"));
    return new GovernedToolsConfig(governedQuery, catalog, policies)
        .toolSpecifications().stream()
            .filter(spec -> spec.tool().name().equals(tool))
            .findFirst()
            .orElseThrow();
  }

  /** The call an airlock pod of this release makes for {@code hr-assistant/v1}. */
  private static McpSchema.CallToolRequest request() {
    return McpSchema.CallToolRequest.builder(FIXTURE.path("tool").asString())
        .arguments(Map.of())
        .meta(
            Map.of(
                "airlock",
                "hr-assistant",
                "version",
                "v1",
                "revision",
                ToolServerTestConfig.REVISION))
        .build();
  }

  /** The record from its first line on, up to the next record's first line. */
  private static List<String> failureRecord(String log, String tool) {
    String head = "tool " + tool + " ";
    assertThat(log).containsOnlyOnce(head);
    String[] rest = log.substring(log.indexOf(head)).split("\\R", -1);
    List<String> lines = new ArrayList<>(List.of(rest[0]));
    for (int i = 1; i < rest.length; i++) {
      boolean ofTheRecord = i == 1 || rest[i].startsWith("\t") || rest[i].startsWith("Caused by: ");
      if (!ofTheRecord) {
        break;
      }
      lines.add(rest[i]);
    }
    return lines;
  }

  /**
   * A plugin of the case: its entity on the fixture's data source, its identity join, and a tool
   * that reads the entity, returns something else, or fails in the plugin's own code.
   */
  private static ToolPlugin plugin(JsonNode testCase) {
    Entity entity =
        ConformanceCases.entity(
            testCase.has("entity") ? testCase.path("entity") : FIXTURE.path("entity"));
    String identityJoin = testCase.path("identity_join").asString(null);
    JsonNode raises = testCase.path("raises");
    JsonNode returns = testCase.path("returns");
    Tool.Handler handler =
        !returns.isMissingNode()
            ? (query, args) -> ConformanceCases.value(returns)
            : raises.isMissingNode()
                ? (query, args) -> query.read(entity.name(), List.of(), 100)
                : (query, args) -> sneakyThrow(failure(raises));
    return new CasePlugin(
        FIXTURE.path("data_source").asString(),
        entity,
        identityJoin,
        FIXTURE.path("identity_attribute").asString(),
        new Tool(FIXTURE.path("tool").asString(), "The case's tool", Map.of(), handler));
  }

  /** What the plugin's code throws, by the case's kind. */
  private static Throwable failure(JsonNode raises) {
    String message = raises.path("message").asString();
    return switch (raises.path("kind").asString("runtime")) {
      case "runtime" -> new IllegalStateException(message, cause(raises));
      case "checked" -> new Exception(message, cause(raises));
      case "assertion" -> new AssertionError(message, cause(raises));
      case "stack-overflow" -> (Throwable) new StackOverflowError(message).initCause(cause(raises));
      case "out-of-memory" -> new OutOfMemoryError(message);
      case "internal" -> new InternalError(message, cause(raises));
      default -> throw new IllegalArgumentException(raises.toString());
    };
  }

  /**
   * Throws a checked exception the handler does not declare, as Lombok's {@code @SneakyThrows} or a
   * plugin in another JVM language does.
   */
  @SuppressWarnings("unchecked")
  private static <T extends Throwable> Object sneakyThrow(Throwable failure) throws T {
    throw (T) failure;
  }

  /** A database error as the plugin's code may wrap one, its SQLSTATE whatever it was given. */
  private static SQLException cause(JsonNode raises) {
    JsonNode cause = raises.path("cause");
    return cause.isMissingNode()
        ? null
        : new SQLException(cause.path("message").asString(), cause.path("sqlstate").asString());
  }

  private record CasePlugin(
      String dataSource, Entity entity, String identityJoin, String identityAttribute, Tool tool)
      implements ToolPlugin {
    @Override
    public String name() {
      return "case-tools";
    }

    @Override
    public List<Entity> entities() {
      return List.of(entity);
    }

    @Override
    public List<Tool> tools() {
      return List.of(tool);
    }
  }

  /** The validated token of this request, as the resource server leaves it. */
  @SuppressWarnings("unchecked")
  private static void signIn(JsonNode claims) {
    Jwt jwt =
        Jwt.withTokenValue("token")
            .header("alg", "RS256")
            .claims(all -> all.putAll((Map<String, Object>) ConformanceCases.value(claims)))
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
  }

  private static List<String> strings(JsonNode array) {
    List<String> out = new ArrayList<>();
    array.forEach(item -> out.add(item.asString()));
    return out;
  }

  /** The fixture's table, created anew in the shared container. */
  private static void seed(Connection connection, JsonNode table) throws SQLException {
    String name = table.path("name").asString();
    List<String> columns = new ArrayList<>(table.path("columns").propertyNames());
    try (Statement ddl = connection.createStatement()) {
      ddl.execute("CREATE SCHEMA IF NOT EXISTS " + name.substring(0, name.indexOf('.')));
      ddl.execute("DROP TABLE IF EXISTS " + name);
      ddl.execute(
          "CREATE TABLE "
              + name
              + " ("
              + String.join(
                  ", ",
                  columns.stream()
                      .map(c -> c + " " + table.path("columns").path(c).asString())
                      .toList())
              + ")");
    }
    String insert =
        "INSERT INTO "
            + name
            + " ("
            + String.join(", ", columns)
            + ") VALUES ("
            + String.join(", ", columns.stream().map(c -> "?").toList())
            + ")";
    try (PreparedStatement statement = connection.prepareStatement(insert)) {
      for (JsonNode row : table.path("rows")) {
        for (int i = 0; i < columns.size(); i++) {
          statement.setObject(i + 1, ConformanceCases.value(row.path(columns.get(i))));
        }
        statement.executeUpdate();
      }
    }
  }
}
