package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.airlock.infrastructure.lending.LendingGate;
import com.reportix.aisolate.airlock.support.OutsideToolServer.TokenCheck;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.catalina.connector.Connector;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

/**
 * A connector's pod as the controller renders one, in an install with a backend, shared by the
 * tests of its lending entry ({@link ConnectorPodTest}) so that Spring starts it once: records'
 * archive v1, a connector of its airlock's tool server archive, with no model and no MCP server of
 * its own. Its tool server is {@link #SERVER}, which takes a token meant for {@code archive-api}
 * and issued to {@code aisolate}, verified against the test Keycloak; its identity provider's token
 * endpoint is {@link #IDENTITY_PROVIDER}, which forwards to Keycloak's users realm, where {@code
 * aisolate} exchanges with its secret. Its lines are sealed for each person with {@link #BACKEND}'s
 * keys. A person may make {@value #CALLS_PER_MINUTE} calls a minute, and an answer may hold {@value
 * #MAX_ANSWER_BYTES} bytes.
 *
 * <p>Everything here outlives each test, as the Spring context does: a test resets the fake, the
 * stub and the backend, and asks with a token of its own, since the pod keeps each person's
 * exchanged token. The tests of one class ask as one person, so that no class reaches another's
 * limit within a minute.
 */
public final class ConnectorPod {

  /** The exchange client's secret in the test realm. */
  public static final String CLIENT_SECRET = "aisolate-exchange-secret";

  public static final int CALLS_PER_MINUTE = 40;

  public static final int MAX_ANSWER_BYTES = 65_536;

  /** The tool server's id, the connector's block's and every result's {@code data_source}. */
  public static final String TOOL_SERVER = "archive";

  /**
   * What the lending lends workforce-cost: every tool of the fake but not_lent_search, in an order
   * of the lending's own, as the documents' lending has it.
   */
  public static final List<String> LENT =
      List.of(
          "asking_search",
          "broken_search",
          "failing_search",
          "garbled_search",
          "huge_search",
          "list_minutes",
          "long_minute",
          "many_minutes",
          "minute_pages",
          "minute_record",
          "minute_scan",
          "moved_search",
          "nested_minutes",
          "own_minutes",
          "read_minute",
          "scan_only",
          "search_minutes",
          "slow_search",
          "unmarked_search",
          "verbose_search",
          "wide_minutes",
          "writing_search");

  public static final OutsideToolServer SERVER =
      OutsideToolServer.start(
          TokenCheck.keycloak(
              Keycloak.usersIssuerUri() + "/protocol/openid-connect/certs",
              Keycloak.usersIssuerUri(),
              "archive-api",
              "aisolate"));

  public static final TokenEndpointStub IDENTITY_PROVIDER =
      TokenEndpointStub.forwardingToKeycloak();

  /** The backend's key and ingest endpoints. */
  public static final AuditBackendStub BACKEND = AuditBackendStub.start();

  /** The pod's lending directory, where the controller mounts lent.json. */
  public static final Path LENDING = directory("aisolate-connector-lending");

  /** The version's ingest token and the buffer, as the controller mounts them. */
  private static final Path POD = directory("aisolate-connector-pod");

  static {
    try {
      Files.writeString(POD.resolve("token"), "the-ingest-token\n");
      Files.writeString(LENDING.resolve(Borrowed.FILE), "{\"from\":[]}");
      lend();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The pod's variables, as the controller renders them for archive v1. */
  public static final class Initializer
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(
              "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + Keycloak.usersIssuerUri(),
              "aisolate.config.dir="
                  + Path.of("src/test/resources/documents-connector").toAbsolutePath(),
              "aisolate.airlock=archive",
              "aisolate.version=v1",
              "aisolate.lending.dir=" + LENDING,
              "aisolate.lending.port=0",
              "aisolate.audit.url=" + BACKEND.ingestUrl(),
              "aisolate.audit.token-file=" + POD.resolve("token"),
              "aisolate.audit.buffer-dir=" + POD.resolve("buffer"),
              "AISOLATE_TOOLS_CALLS_PER_MINUTE=" + CALLS_PER_MINUTE,
              "AISOLATE_TOOLS_PODS=1",
              "AISOLATE_CONNECTOR_TOOL_SERVER=" + TOOL_SERVER,
              "AISOLATE_CONNECTOR_URL=" + SERVER.url(),
              "AISOLATE_CONNECTOR_AUDIENCE=archive-api",
              "AISOLATE_CONNECTOR_TOKEN_URI=" + IDENTITY_PROVIDER.tokenUri(),
              "AISOLATE_CONNECTOR_CLIENT_SECRET=" + CLIENT_SECRET,
              "AISOLATE_CONNECTOR_MAX_ANSWER_BYTES=" + MAX_ANSWER_BYTES)
          .applyTo(context);
    }
  }

  /** The spans the pod would send to the OTLP endpoint. */
  @TestConfiguration(proxyBeanMethods = false)
  public static class Spans {
    @Bean
    InMemorySpanExporter spans() {
      return InMemorySpanExporter.create();
    }
  }

  /** lent.json as the controller writes it: {@link #LENT} to workforce-cost, by its secret. */
  public static void lend() throws IOException {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("space", "planning");
    entry.put("airlock", "workforce-cost");
    entry.put("tools", LENT);
    entry.put("secretSha256", Lent.sha256Hex(LentFixture.SECRET));
    LentFixture.write(
        LENDING, JsonMapper.builder().build().writeValueAsString(Map.of("to", List.of(entry))));
  }

  /** The fake, the stub and the backend as they start, each with nothing received. */
  public static void reset() throws IOException {
    SERVER.reset();
    IDENTITY_PROVIDER.reset();
    BACKEND.reset();
    lend();
  }

  /**
   * A request at the entry as workforce-cost's pod sends it: its secret, the version it states, and
   * the person's token.
   */
  public static HttpResponse<String> entry(Connector lendingPort, String bearer, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create("http://localhost:" + lendingPort.getLocalPort() + LendingGate.PATH))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header(LendingGate.SECRET_HEADER, LentFixture.SECRET)
            .header(LendingGate.VERSION_HEADER, "v1")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build());
  }

  public static String initialize() {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
        + "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
        + "\"clientInfo\":{\"name\":\"a borrowing airlock\",\"version\":\"1.0\"}}}";
  }

  public static String list() {
    return "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
  }

  /** A call of that tool with those arguments, a JSON object as written. */
  public static String call(String tool, String arguments) {
    return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\""
        + tool
        + "\",\"arguments\":"
        + arguments
        + "}}";
  }

  private static Path directory(String prefix) {
    try {
      return Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private ConnectorPod() {}
}
