package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.support.BuildLab.SPACE_ID;
import static com.reportix.aisolate.backend.support.BuildLab.form;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.deploy.PythonArtifacts;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.BuildLab;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.plugins.testing.PluginJars;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.json.JsonMapper;

/**
 * A version's pods fetch its code from the ingest port by digest, with the version's code token:
 * any other token is refused, other code is not found, and neither port answers the other's paths.
 * The pods of a version built in the AIsolate UI fetch, with their own version's token, the current
 * code of the version it follows, and only while their version runs.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=code")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CodeIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  static final String KEY = BackendTestConfig.INGEST_KEY;

  /** Version v1 of the Python airlock hr-assistant, its code the HR manifest's zip. */
  static final String PROJECT =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: hr-assistant-v1}
      spec:
        airlock: hr-assistant
        version: v1
        preLLM:
          contextPreparator:
            handlers: [HandbookPreparator]
        llm: granite
        prompt: You are the HR assistant.
        tools: [read_records, aggregate_records]
      """;

  static final String SPACE_FORM =
      """
      {"id":"%s","name":"Code lab","llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
       "developers":["jasmine@example.com"],
       "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                        "secret_ref":"%s-ds-acme-hr-abc123"}]}
      """;

  private final byte[] zip = PythonArtifacts.zip();
  private final String jasmine = Tokens.forOperator("jasmine", "password");
  private final String rita = Tokens.forOperator("andrew", "password");

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;
  private String digest;

  /** Where the built versions of this class stand: build-lab, an airlock of its own per test. */
  private final BuildLab lab = new BuildLab(() -> port, () -> db);

  /** Other code than the lab's, publishing the two tools its versions list. */
  private final byte[] stricterCode = PluginJars.buildPluginJar(PluginJars.STRICT_HR_TOOLS);

  @BeforeAll
  void deploy() {
    send(port, "POST", "/v1/spaces", rita, SPACE_FORM.formatted("code-lab", "code-lab"));
    send(
        port,
        "POST",
        "/v1/spaces/code-lab/airlocks",
        rita,
        "{\"id\":\"hr-assistant\",\"name\":\"HR assistant\"}");
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.zip", zip));
    parts.put("language", "python");
    parts.put("documents", PROJECT);
    HttpResponse<String> deployed =
        Http.send(
            Http.bearer(
                    Http.multipart(
                        HttpRequest.newBuilder(uri(port, "/v1/spaces/code-lab/deploy")),
                        "POST",
                        parts),
                    jasmine)
                .build());
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    digest = JSON.readTree(deployed.body()).path("jar").path("digest").asString();
  }

  @BeforeAll
  void createTheBuildersSpace() {
    lab.createTheSpace();
  }

  @AfterEach
  void stopWhatRunsInTheSharedSpace() {
    lab.stopWhatRunsInTheSharedSpace();
  }

  @Test
  void givenTheVersionsCodeToken_whenFetched_thenTheDeployedBytesWithTheirLength() {
    // Arrange
    String token = AuditIngestToken.ofCode(KEY, "code-lab", "hr-assistant", "v1");

    // Act
    HttpResponse<byte[]> response = fetch(code("hr-assistant", digest), token);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(zip);
    assertThat(response.headers().firstValueAsLong("content-length")).hasValue(zip.length);
    assertThat(response.headers().firstValue("content-type")).hasValue("application/octet-stream");
  }

  @Test
  void givenNoToken_whenFetched_then401() {
    // Arrange
    String path = code("hr-assistant", digest);

    // Act
    HttpResponse<byte[]> response = fetch(path, null);

    // Assert
    assertThat(response.statusCode()).isEqualTo(401);
  }

  static Stream<Arguments> tokensNotTheVersionsCodeToken() {
    String developer = Tokens.forOperator("jasmine", "password");
    return Stream.of(
        arguments(
            named(
                "another airlock's code token",
                AuditIngestToken.ofCode(KEY, "code-lab", "other-assistant", "v1"))),
        arguments(
            named(
                "another version's code token",
                AuditIngestToken.ofCode(KEY, "code-lab", "hr-assistant", "v2"))),
        arguments(
            named(
                "the version's audit ingest token",
                AuditIngestToken.of(KEY, "code-lab", "hr-assistant", "v1"))),
        arguments(
            named(
                "another install's",
                AuditIngestToken.ofCode("other-key", "code-lab", "hr-assistant", "v1"))),
        arguments(named("a developer's own token", developer)));
  }

  @ParameterizedTest
  @MethodSource("tokensNotTheVersionsCodeToken")
  void givenATokenNotTheVersionsCodeToken_whenFetched_then403(String token) {
    // Arrange
    String path = code("hr-assistant", digest);

    // Act
    HttpResponse<byte[]> response = fetch(path, token);

    // Assert
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(new String(response.body())).doesNotContain("PK");
  }

  static Stream<Arguments> codeNotHeld() {
    return Stream.of(
        arguments(named("a stale digest", "hr-assistant"), "v1", "sha256:" + "0".repeat(64)),
        arguments(named("a version without a row", "hr-assistant"), "v9", null),
        arguments(named("an airlock without a row", "nobody"), "v1", null));
  }

  @ParameterizedTest
  @MethodSource("codeNotHeld")
  void givenItsTokenButCodeTheVersionDoesNotHold_whenFetched_then404(
      String airlock, String version, String otherDigest) {
    // Arrange
    String token = AuditIngestToken.ofCode(KEY, "code-lab", airlock, version);

    // Act
    HttpResponse<byte[]> response =
        fetch(
            "/v1/code/code-lab/"
                + airlock
                + "/"
                + version
                + "/"
                + (otherDigest == null ? digest : otherDigest),
            token);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
  }

  @Test
  void givenAnotherSpacesNameAndItsToken_whenFetched_then404() {
    // Arrange: the airlock exists, in code-lab only
    String token = AuditIngestToken.ofCode(KEY, "other-lab", "hr-assistant", "v1");

    // Act
    HttpResponse<byte[]> response = fetch("/v1/code/other-lab/hr-assistant/v1/" + digest, token);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
  }

  @Test
  void givenTheVersionsCodeToken_whenFetchedOnTheApiPort_then404() {
    // Arrange
    String token = AuditIngestToken.ofCode(KEY, "code-lab", "hr-assistant", "v1");

    // Act
    HttpResponse<String> response = send(port, "GET", code("hr-assistant", digest), token, null);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
  }

  static Stream<Arguments> notOnTheIngestPort() {
    return Stream.of(
        arguments("GET", "/v1/spaces"),
        arguments("POST", "/v1/code/code-lab/hr-assistant/v1/sha256:00"),
        arguments("GET", "/v1/codex"));
  }

  @ParameterizedTest
  @MethodSource("notOnTheIngestPort")
  void givenAnyOtherRequest_whenSentToTheIngestPort_then404(String method, String path) {
    // Arrange
    int ingest = auditIngestConnector.getLocalPort();

    // Act
    HttpResponse<String> response = send(ingest, method, path, jasmine, "{}");

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
  }

  // A built version has no code of its own. Its pods ask under its own name, with its own token,
  // for the digest its document carries: that of the code the version it follows holds now.
  @Test
  void
      givenABuiltVersion_whenItsPodFetchesTheOpenedVersionsCurrentDigestWithItsOwnToken_thenTheOpenedVersionsBytes() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.built(lab.guest, form(airlock, "summer"));
    String token = AuditIngestToken.ofCode(KEY, SPACE_ID, airlock, "summer");

    // Act
    HttpResponse<byte[]> response = fetch(builtCode(airlock, "summer", digestOf(airlock)), token);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(BuildLab.CODE);
    assertThat(response.headers().firstValueAsLong("content-length"))
        .hasValue(BuildLab.CODE.length);
    assertThat(response.headers().firstValue("content-type")).hasValue("application/octet-stream");
  }

  // What was built never keeps the code its developer replaced: the rules ship in the code.
  @Test
  void givenTheOpenedVersionRedeployed_whenTheOldDigestIsFetched_then404AndTheNewOneIsServed() {
    // Arrange: v1 deployed again with other code that publishes the tools it lists
    String airlock = lab.openedAirlock();
    lab.built(lab.guest, form(airlock, "summer"));
    String token = AuditIngestToken.ofCode(KEY, SPACE_ID, airlock, "summer");
    String oldDigest = digestOf(airlock);
    HttpResponse<String> redeployed =
        lab.deploy(
            SPACE_ID,
            stricterCode,
            BuildLab.PROJECT.formatted(airlock, "v1", "granite", "mistral"),
            lab.jasmine);
    assertThat(redeployed.statusCode()).as(redeployed.body()).isEqualTo(200);
    String newDigest = digestOf(airlock);

    // Act
    HttpResponse<byte[]> old = fetch(builtCode(airlock, "summer", oldDigest), token);
    HttpResponse<byte[]> current = fetch(builtCode(airlock, "summer", newDigest), token);

    // Assert
    assertThat(newDigest).isNotEqualTo(oldDigest);
    assertThat(old.statusCode()).isEqualTo(404);
    assertThat(new String(old.body())).doesNotContain("PK");
    assertThat(current.statusCode()).isEqualTo(200);
    assertThat(current.body()).isEqualTo(stricterCode);
  }

  // Code is served only to what runs: a version that was stopped or withdrawn, or that no longer
  // fits the version it follows, has pods no more, and its token fetches nothing.
  @ParameterizedTest
  @ValueSource(strings = {"stopped", "withdrawn", "invalid"})
  void givenABuiltVersionThatDoesNotRun_whenItsTokenFetchesTheCode_then404(String why) {
    // Arrange: by SQL: nothing stops or withdraws a version yet
    String airlock = lab.openedAirlock();
    lab.built(lab.guest, form(airlock, "summer"));
    String token = AuditIngestToken.ofCode(KEY, SPACE_ID, airlock, "summer");
    String path = builtCode(airlock, "summer", digestOf(airlock));
    int whileItRan = fetch(path, token).statusCode();
    if (why.equals("invalid")) {
      lab.setInvalid(airlock, "summer", "tools: read_records is not a tool v1 offers");
    } else {
      lab.setState(airlock, "summer", why);
    }

    // Act
    HttpResponse<byte[]> response = fetch(path, token);

    // Assert
    assertThat(whileItRan).isEqualTo(200);
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(new String(response.body())).doesNotContain("PK");
  }

  // The token is the built version's own and opens its own path alone: not the path of the
  // version it follows, whose code it is, nor another built version's.
  @Test
  void givenABuiltVersionsToken_whenItFetchesAnotherVersionsCode_thenRefusedAsToday() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.built(lab.guest, form(airlock, "summer"));
    lab.built(lab.guest, form(airlock, "autumn"));
    String token = AuditIngestToken.ofCode(KEY, SPACE_ID, airlock, "summer");
    String currentDigest = digestOf(airlock);

    // Act
    HttpResponse<byte[]> followed = fetch(builtCode(airlock, "v1", currentDigest), token);
    HttpResponse<byte[]> sibling = fetch(builtCode(airlock, "autumn", currentDigest), token);

    // Assert
    assertThat(List.of(followed.statusCode(), sibling.statusCode())).containsOnly(403);
    assertThat(new String(followed.body()) + new String(sibling.body())).doesNotContain("PK");
  }

  /** Where the pods of a version of an airlock of build-lab ask for code. */
  private static String builtCode(String airlock, String version, String digest) {
    return "/v1/code/" + SPACE_ID + "/" + airlock + "/" + version + "/" + digest;
  }

  /** The digest of the code v1 of the airlock in build-lab holds now. */
  private String digestOf(String airlock) {
    return lab.version(airlock).path("jar").path("digest").asString();
  }

  private static String code(String airlock, String digest) {
    return "/v1/code/code-lab/" + airlock + "/v1/" + digest;
  }

  private HttpResponse<byte[]> fetch(String path, String token) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(uri(auditIngestConnector.getLocalPort(), path)).GET();
    if (token != null) {
      Http.bearer(request, token);
    }
    return Http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
  }

  private static HttpResponse<String> send(
      int port, String method, String path, String bearer, String json) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(uri(port, path))
            .header("Content-Type", "application/json")
            .method(
                method,
                json == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json));
    return Http.send(Http.bearer(request, bearer).build());
  }

  private static URI uri(int port, String path) {
    return URI.create("http://localhost:" + port + path);
  }
}
