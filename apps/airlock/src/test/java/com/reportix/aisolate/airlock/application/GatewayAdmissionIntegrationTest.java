package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.openai.client.OpenAIClient;
import com.openai.core.JsonValue;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.models.Model;
import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.openai.setup.OpenAiSetup;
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
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Who may ask a gateway, through OpenAI's own client and real Keycloak tokens, in a pod as the
 * controller renders one: pinned to its gateway, its models alone in its catalogue and no main
 * model, an ingest and its key endpoint (a stub). The tests stop where the request would reach the
 * model: every answer here is a model list or a refusal.
 *
 * <p>team-models' gateway lets {@code reporting} name the person and its airlock does not admit
 * that client as itself; report-models ({@link AClientTheAirlockAdmits}) is the other way round.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = GatewayAdmissionIntegrationTest.GatewayPod.class)
@TestPropertySource(properties = {"aisolate.airlock=team-models", "aisolate.version=v1"})
@Import(GatewayAdmissionIntegrationTest.Clock.class)
@ExtendWith(OutputCaptureExtension.class)
class GatewayAdmissionIntegrationTest {

  /** Small, so that a test passes it cheaply. */
  static final int MAX_REQUEST_BYTES = 4096;

  static final String ON_BEHALF_OF = "AIsolate-On-Behalf-Of";

  /** A subject as the identity provider issues it, of a person no token here has shown. */
  static final String ASSERTED = "f3a9c1d2-5b7e-4c1a-9d3f-2e8b6a4c0d17";

  /** The backend's ingest port: it outlives each test, as the Spring contexts do. */
  static final AuditBackendStub BACKEND = AuditBackendStub.start();

  /** The catalogue's models' server: no request of these tests may reach it. */
  static final List<String> MODEL_CALLS = new CopyOnWriteArrayList<>();

  static final int MODEL_PORT = modelServer();

  /** The pod's clock for its key cache, which each test moves past the hour. */
  static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-04T10:00:00Z"));

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * As the controller renders a gateway's pod: the documents, an ingest with its token and a buffer
   * of its own, and the catalogue of its models alone, with no {@code AISOLATE_LLM}.
   */
  static final class GatewayPod
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      Path pod;
      try {
        pod = Files.createTempDirectory("gateway-pod");
        Files.writeString(pod.resolve("token"), "the-ingest-token\n");
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      String models = "http://127.0.0.1:" + MODEL_PORT;
      TestPropertyValues.of(
              "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + Keycloak.usersIssuerUri(),
              "aisolate.config.dir="
                  + Path.of("src/test/resources/documents-gateway").toAbsolutePath(),
              "aisolate.audit.url=" + BACKEND.ingestUrl(),
              "aisolate.audit.token-file=" + pod.resolve("token"),
              "aisolate.audit.buffer-dir=" + pod.resolve("buffer"),
              "aisolate.gateway.max-request-bytes=" + MAX_REQUEST_BYTES,
              "AISOLATE_LLM_0_ID=granite",
              "AISOLATE_LLM_0_PROVIDER=ollama",
              "AISOLATE_LLM_0_URL=" + models,
              "AISOLATE_LLM_0_MODEL=granite4.1:8b",
              "AISOLATE_LLM_1_ID=qwen",
              "AISOLATE_LLM_1_PROVIDER=ollama",
              "AISOLATE_LLM_1_URL=" + models,
              "AISOLATE_LLM_1_MODEL=qwen3:8b")
          .applyTo(context);
    }
  }

  @TestConfiguration
  static class Clock {
    @Bean
    InstantSource auditKeysClock() {
      return NOW::get;
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;

  @BeforeEach
  void reset() {
    BACKEND.reset();
    MODEL_CALLS.clear();
    // Every test asks for its keys afresh: what was cached an hour ago is not kept
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
  }

  @Test
  void givenAPerson_whenTheModelListIsAsked_thenTheGatewaysModelsInItsOrderAndNoLine() {
    // Arrange
    String eric = Tokens.forUser("eric", "password");

    // Act
    List<Model> models = modelsOf(port, "team-models", eric, null);

    // Assert: the gateway's order, not the catalogue's; nothing refused, so nothing written
    assertThat(models).extracting(Model::id).containsExactly("qwen", "granite");
    assertThat(models)
        .allSatisfy(model -> {
          assertThat(model.created()).isZero();
          assertThat(model.ownedBy()).isEqualTo("aisolate");
          assertThat(model._object_()).isEqualTo(JsonValue.from("model"));
        });
    assertThat(audit.lines()).isEmpty();
    assertThat(keyRequestSubjects()).containsExactly(subjectOf(eric));
  }

  @ParameterizedTest
  @ValueSource(strings = {"models", "chat/completions"})
  void givenAVersionThisPodDoesNotServe_whenAsked_then404NotFoundInOpenAisFormatAndNoLine(
      String path) {
    // Arrange: this pod serves team-models' v1 alone; a chat version answers these paths too, so
    // the sentence names no gateway
    String eric = Tokens.forUser("eric", "password");
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:"
                        + port
                        + "/v1/spaces/hr-acme/airlocks/team-models/versions/v2/openai/v1/"
                        + path))
            .header("Content-Type", "application/json");
    if (path.equals("models")) {
      request.GET();
    } else {
      request.POST(
          HttpRequest.BodyPublishers.ofString(
              "{\"model\":\"qwen\",\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}]}"));
    }

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, eric).build());

    // Assert: OpenAI's error object; nothing admitted or refused, nothing sent on
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.body())
        .isEqualTo(
            "{\"error\":{\"message\":\"no airlock version answers at this path\","
                + "\"type\":\"invalid_request_error\",\"param\":null,\"code\":\"not_found\"}}");
    assertThat(audit.lines()).isEmpty();
    assertThat(MODEL_CALLS).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"models", "chat/completions"})
  void givenAPersonTheAirlockDoesNotAdmit_whenAsked_then403AndALineRoleSealedForThem(String path)
      throws Exception {
    // Arrange: ivy is an intern, a role the airlock's space does not list
    String ivy = Tokens.forUser("ivy", "password");

    // Act
    OpenAIServiceException refused = ask(path, ivy, null);

    // Assert: OpenAI's permission error says forbidden; the reason is in the line alone
    assertThat(refused.statusCode()).isEqualTo(403);
    assertThat(refused.type()).hasValue("permission_error");
    assertThat(refused.code()).hasValue("forbidden");
    assertThat(refused.getMessage()).doesNotContain("role", "intern");
    JsonNode line = refusalLine("role");
    assertThat(line.path("user").asString()).isEqualTo("ivy@example.com");
    assertThat(line.path("client").asString()).isEqualTo("acme-chat");
    assertThat(keyRequestSubjects()).containsExactly(subjectOf(ivy));
    assertThat(MODEL_CALLS).isEmpty();
  }

  @Test
  void givenAPersonsOwnToken_whenTheHeaderNamesSomeoneElse_then400AndALineOfTheTokenAlone()
      throws Exception {
    // Arrange: a token with an e-mail is a person's, who may name nobody
    String eric = Tokens.forUser("eric", "password");

    // Act
    OpenAIServiceException refused = ask("models", eric, ASSERTED);

    // Assert: the line is eric's, sealed for him; no key was asked for the one he named
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(refused.type()).hasValue("invalid_request_error");
    assertThat(refused.code()).hasValue("on_behalf_of_person");
    JsonNode line = refusalLine("on_behalf_of_person");
    assertThat(line.path("user").asString()).isEqualTo("eric@example.com");
    assertThat(line.toString()).doesNotContain(ASSERTED);
    assertThat(keyRequestSubjects()).containsExactly(subjectOf(eric));
  }

  @Test
  void givenTheListedClientWithoutTheHeader_whenAsked_then403AndALineOfTheClient()
      throws Exception {
    // Arrange: onBehalfOf lists reporting, the airlock's clients do not
    String reporting = reporting();

    // Act
    OpenAIServiceException refused = ask("models", reporting, null);

    // Assert: judged as any token the airlock's clients do not list, by its roles first: its
    // service account holds none the airlock lists (the conformance case
    // unlisted-machine-client-refused)
    assertThat(refused.statusCode()).isEqualTo(403);
    assertThat(refused.code()).hasValue("forbidden");
    JsonNode line = refusalLine("role");
    assertThat(line.path("user").asString()).isEqualTo(subjectOf(reporting));
    assertThat(line.path("client").asString()).isEqualTo("reporting");
  }

  static Stream<Arguments> assertedSubjects() {
    return Stream.of(
        arguments(named("a subject as the identity provider issues it", ASSERTED)),
        arguments(named("255 visible characters, the longest", visible(255))));
  }

  @ParameterizedTest
  @MethodSource("assertedSubjects")
  void givenTheListedClientNamingAPerson_whenTheModelListIsAsked_thenAnsweredAndNoLine(
      String subject) {
    // Arrange
    String reporting = reporting();

    // Act
    List<Model> models = modelsOf(port, "team-models", reporting, subject);

    // Assert: the model list stops after admission, so only the client's own key was asked
    assertThat(models).extracting(Model::id).containsExactly("qwen", "granite");
    assertThat(audit.lines()).isEmpty();
    assertThat(keyRequestSubjects()).containsExactly(subjectOf(reporting));
  }

  static Stream<Arguments> headersThatNameNoOnePerson() {
    return Stream.of(
        arguments(named("256 characters", List.of(visible(256)))),
        arguments(named("a space", List.of("eric lindholm"))),
        arguments(named("sent twice", List.of(ASSERTED, "b8e2d4f6-0a1c-4e3b-8d5f-7c9a1b3e5d20"))));
  }

  @ParameterizedTest
  @MethodSource("headersThatNameNoOnePerson")
  void givenTheListedClient_whenTheHeaderNamesNoOnePerson_then400AndALineWithoutIt(
      List<String> values) throws Exception {
    // Arrange: a subject is 1 to 255 visible ASCII characters, sent once
    String reporting = reporting();
    HttpRequest.Builder request =
        Http.bearer(
            HttpRequest.newBuilder(URI.create(baseUrl(port, "team-models") + "/models")),
            reporting);
    values.forEach(value -> request.header(ON_BEHALF_OF, value));

    // Act
    HttpResponse<String> response = Http.send(request.GET().build());

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("error").path("code").asString())
        .isEqualTo("on_behalf_of_invalid");
    JsonNode line = refusalLine("on_behalf_of_invalid");
    assertThat(line.path("user").asString()).isEqualTo(subjectOf(reporting));
    assertThat(line.path("client").asString()).isEqualTo("reporting");
    values.forEach(value -> assertThat(line.toString()).doesNotContain(value));
    assertThat(keyRequestSubjects()).containsExactly(subjectOf(reporting));
  }

  static Stream<Arguments> bodiesTheGatewayRefuses() {
    return Stream.of(
        arguments(
            named("a model it does not offer", completion("no-such-model", params -> {})),
            404,
            "model_not_found",
            "model",
            "model",
            "no-such-model"),
        arguments(
            named(
                "a field it does not take",
                completion(
                    "qwen",
                    params ->
                        params.putAdditionalBodyProperty(
                            "walrus_hint", JsonValue.from("the walrus clause")))),
            400,
            "field",
            "walrus_hint",
            "field",
            "walrus_hint"),
        arguments(
            named("a user beside the token", completion("qwen", params -> params.user("mallory"))),
            400,
            "field",
            "user",
            "field",
            "mallory"));
  }

  @ParameterizedTest
  @MethodSource("bodiesTheGatewayRefuses")
  void givenABodyTheGatewayRefuses_whenCompleted_thenRefusedAndALineWithNoTextAndNoName(
      ChatCompletionCreateParams body,
      int status,
      String code,
      String param,
      String reason,
      String callersText,
      CapturedOutput log)
      throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");

    // Act
    OpenAIServiceException refused =
        refused(
            port, "team-models", eric, null, client -> client.chat().completions().create(body));

    // Assert: the caller is told which field; the line and the log keep the reason alone, nothing
    // the caller wrote, a key it chose included
    assertThat(refused.statusCode()).isEqualTo(status);
    assertThat(refused.type()).hasValue("invalid_request_error");
    assertThat(refused.code()).hasValue(code);
    assertThat(refused.param()).hasValue(param);
    JsonNode line = refusalLine(reason);
    assertThat(line.path("user").asString()).isEqualTo("eric@example.com");
    assertThat(line.toString()).doesNotContain(callersText);
    assertThat(log.getAll()).doesNotContain(callersText);
    assertThat(MODEL_CALLS).isEmpty();
  }

  @Test
  void givenTheListedClientNamingAPerson_whenTheBodyIsRefused_thenTheClientsLineAndNoKeyForThem()
      throws Exception {
    // Arrange: past admission, a person named; the body names a model the gateway does not offer
    String reporting = reporting();

    // Act
    OpenAIServiceException refused =
        refused(
            port,
            "team-models",
            reporting,
            ASSERTED,
            client ->
                client.chat().completions().create(completion("no-such-model", params -> {})));

    // Assert: still the token's line, sealed with its key; the person's key was never asked
    assertThat(refused.statusCode()).isEqualTo(404);
    JsonNode line = refusalLine("model");
    assertThat(line.path("user").asString()).isEqualTo(subjectOf(reporting));
    assertThat(line.path("client").asString()).isEqualTo("reporting");
    assertThat(line.toString()).doesNotContain(ASSERTED);
    assertThat(keyRequestSubjects()).containsExactly(subjectOf(reporting));
  }

  static Stream<Arguments> bodiesPastTheLimit() {
    String chunk =
        Integer.toHexString(MAX_REQUEST_BYTES + 1)
            + "\r\n"
            + "x".repeat(MAX_REQUEST_BYTES + 1)
            + "\r\n";
    return Stream.of(
        arguments(
            named("declared by its Content-Length", "Content-Length: " + (MAX_REQUEST_BYTES + 1)),
            named("none of it", "")),
        arguments(
            named("chunked", "Transfer-Encoding: chunked"),
            named("one chunk of the limit plus one byte", chunk)));
  }

  /**
   * The caller sends the head and at most the limit plus one byte, then holds the connection open
   * without ending the body: a gateway that read past what it needs to refuse would wait for more,
   * and no status would come back in time.
   */
  @ParameterizedTest
  @MethodSource("bodiesPastTheLimit")
  void givenABodyPastTheLimit_whenCompleted_then413AndALineSizeAndNotReadPastTheLimitPlusOne(
      String framing, String sent) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");

    // Act
    RawResponse response = postHeldOpen(eric, framing, sent);

    // Assert
    assertThat(response.status()).isEqualTo(413);
    JsonNode error = JSON.readTree(response.body()).path("error");
    assertThat(error.path("type").asString()).isEqualTo("invalid_request_error");
    assertThat(error.path("code").asString()).isEqualTo("request_too_large");
    JsonNode line = refusalLine("size");
    assertThat(line.path("user").asString()).isEqualTo("eric@example.com");
    assertThat(MODEL_CALLS).isEmpty();
  }

  /**
   * A body within the limit as it came, whose canonical form, which its request line would seal, is
   * past it: 1e-6 is written 0.000001. Refused like a body past the limit, before any line of the
   * call, so no request line can be longer than the backend takes.
   */
  @Test
  void givenABodyWithinTheLimitWhoseSealedFormIsPastIt_whenCompleted_then413AndALineSize()
      throws Exception {
    // Arrange: a valid request, its tool's parameters padded with numbers
    String eric = Tokens.forUser("eric", "password");
    String frame =
        "{\"model\":\"qwen\",\"messages\":[{\"role\":\"user\",\"content\":\"Hello\"}],"
            + "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"f\",\"parameters\":"
            + "{\"enum\":[%s]}}}]}";
    String body = frame.formatted(",1e-6".repeat(700).substring(1));
    assertThat(body.length()).isLessThanOrEqualTo(MAX_REQUEST_BYTES);

    // Act
    HttpResponse<String> response =
        Http.send(
            Http.bearer(
                    HttpRequest.newBuilder(
                            URI.create(baseUrl(port, "team-models") + "/chat/completions"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)),
                    eric)
                .build());

    // Assert: the refusal's line alone; no request line, no model
    assertThat(response.statusCode()).isEqualTo(413);
    assertThat(JSON.readTree(response.body()).path("error").path("code").asString())
        .isEqualTo("request_too_large");
    refusalLine("size");
    assertThat(MODEL_CALLS).isEmpty();
  }

  /**
   * A body nested past the gateway's depth: its request line, a level deeper, could not be built at
   * the parser's own limit, so the body is refused as invalid, with its refusal line.
   */
  @Test
  void givenABodyNestedPastTheGatewaysDepth_whenCompleted_then400InvalidAndALineInvalid()
      throws Exception {
    // Arrange: body, tools, the tool, function, parameters, then objects in objects
    String eric = Tokens.forUser("eric", "password");
    int inner = 129 - 5;
    String body =
        "{\"model\":\"qwen\",\"messages\":[{\"role\":\"user\",\"content\":\"Hello\"}],"
            + "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"f\",\"parameters\":"
            + "{\"a\":".repeat(inner)
            + "{}"
            + "}".repeat(inner)
            + "}}]}";

    // Act
    HttpResponse<String> response =
        Http.send(
            Http.bearer(
                    HttpRequest.newBuilder(
                            URI.create(baseUrl(port, "team-models") + "/chat/completions"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)),
                    eric)
                .build());

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("error").path("code").asString())
        .isEqualTo("invalid");
    refusalLine("invalid");
    assertThat(MODEL_CALLS).isEmpty();
  }

  static Stream<Arguments> keyEndpointFailures() {
    return Stream.of(
        arguments(named("refusing, the person's own key", 503), 1, false),
        arguments(named("limiting, the person's own key", 429), 1, false),
        arguments(named("refusing, the key of a person a client names", 503), 2, true),
        arguments(named("limiting, the key of a person a client names", 429), 2, true));
  }

  @ParameterizedTest
  @MethodSource("keyEndpointFailures")
  void givenTheKeyEndpointFailing_whenCompleted_then503AuditUnavailableAndTheModelNeverReached(
      int status, int failingRequest, boolean asserted) {
    // Arrange: a request the gateway would otherwise send on; the asserted person's key is asked
    // once the body passed, after the client's own
    BACKEND.failKeysFrom(failingRequest, status);
    String token = asserted ? reporting() : Tokens.forUser("eric", "password");

    // Act
    OpenAIServiceException refused =
        refused(
            port,
            "team-models",
            token,
            asserted ? ASSERTED : null,
            client -> client.chat().completions().create(completion("qwen", params -> {})));

    // Assert: no line could be sealed, so none is written, and nothing goes on
    assertThat(refused.statusCode()).isEqualTo(503);
    assertThat(refused.type()).hasValue("server_error");
    assertThat(refused.code()).hasValue("audit_unavailable");
    assertThat(refused.getMessage()).contains("audit unavailable");
    assertThat(audit.lines()).isEmpty();
    assertThat(MODEL_CALLS).isEmpty();
    assertThat(keyRequestSubjects())
        .containsExactlyElementsOf(
            asserted ? List.of(subjectOf(token), ASSERTED) : List.of(subjectOf(token)));
  }

  /** report-models: its airlock admits reporting as itself, and its gateway lets no client name. */
  @Nested
  @TestPropertySource(properties = "aisolate.airlock=report-models")
  class AClientTheAirlockAdmits {

    /** This context's own pod, not the enclosing one's. */
    @LocalServerPort int reportModelsPort;

    @Test
    void givenTheClientWithoutTheHeader_whenTheModelListIsAsked_thenAnsweredAsItself() {
      // Arrange
      String reporting = reporting();

      // Act
      List<Model> models = modelsOf(reportModelsPort, "report-models", reporting, null);

      // Assert
      assertThat(models).extracting(Model::id).containsExactly("qwen");
      assertThat(audit.lines()).isEmpty();
    }

    @Test
    void givenTheClientNamingAPerson_whenAsked_then403AndALineOfTheClientAlone() throws Exception {
      // Arrange: the airlock admits the client, but no client may name the person here
      String reporting = reporting();

      // Act
      OpenAIServiceException refused =
          refused(
              reportModelsPort,
              "report-models",
              reporting,
              ASSERTED,
              client -> client.models().list());

      // Assert
      assertThat(refused.statusCode()).isEqualTo(403);
      assertThat(refused.code()).hasValue("forbidden");
      JsonNode line = refusalLine("on_behalf_of_unlisted");
      assertThat(line.path("user").asString()).isEqualTo(subjectOf(reporting));
      assertThat(line.path("client").asString()).isEqualTo("reporting");
      assertThat(line.toString()).doesNotContain(ASSERTED);
      assertThat(keyRequestSubjects()).containsExactly(subjectOf(reporting));
    }
  }

  /**
   * The one line the request left: a refusal of the token's own identity, sealed for the key the
   * backend answered, with no part to open, no question and no {@code asserted_by}.
   */
  private JsonNode refusalLine(String reason) throws Exception {
    assertThat(audit.events()).hasSize(1);
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("event").asString()).isEqualTo("refusal");
    assertThat(line.path("reason").asString()).isEqualTo(reason);
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(line.has("question")).isFalse();
    assertThat(line.has("asserted_by")).isFalse();
    assertThat(line.path("sealed").path("key_id").asString()).isEqualTo(AuditBackendStub.KEY_ID);
    assertThat(SealOpener.open(line, AuditBackendStub.privateKey())).isEmpty();
    return line;
  }

  /** One of team-models' two paths; a completion that the gateway would send on. */
  private OpenAIServiceException ask(String path, String token, String onBehalfOf) {
    return refused(
        port,
        "team-models",
        token,
        onBehalfOf,
        client -> {
          if (path.equals("models")) {
            client.models().list();
          } else {
            client.chat().completions().create(completion("qwen", params -> {}));
          }
        });
  }

  private static List<Model> modelsOf(int port, String airlock, String token, String onBehalfOf) {
    return answered(port, airlock, token, onBehalfOf, client -> client.models().list().data());
  }

  private static <T> T answered(
      int port, String airlock, String token, String onBehalfOf, Function<OpenAIClient, T> call) {
    OpenAIClient client = openAi(port, airlock, token, onBehalfOf);
    try {
      return call.apply(client);
    } finally {
      client.close();
    }
  }

  private static OpenAIServiceException refused(
      int port, String airlock, String token, String onBehalfOf, Consumer<OpenAIClient> call) {
    return answered(
        port,
        airlock,
        token,
        onBehalfOf,
        client -> catchThrowableOfType(OpenAIServiceException.class, () -> call.accept(client)));
  }

  private static ChatCompletionCreateParams completion(
      String model, Consumer<ChatCompletionCreateParams.Builder> more) {
    ChatCompletionCreateParams.Builder params =
        ChatCompletionCreateParams.builder()
            .model(model)
            .addUserMessage("What does the walrus clause say?");
    more.accept(params);
    return params.build();
  }

  /** OpenAI's own client, as a caller sets it up: the gateway's base URL, the token as its key. */
  private static OpenAIClient openAi(int port, String airlock, String token, String onBehalfOf) {
    return OpenAiSetup.setupSyncClient(
        baseUrl(port, airlock),
        token,
        null,
        null,
        null,
        null,
        false,
        false,
        null,
        Duration.ofSeconds(30),
        0,
        null,
        onBehalfOf == null ? Map.of() : Map.of(ON_BEHALF_OF, onBehalfOf),
        ObservationRegistry.NOOP,
        null,
        List.of());
  }

  private static String baseUrl(int port, String airlock) {
    return "http://localhost:"
        + port
        + "/v1/spaces/hr-acme/airlocks/"
        + airlock
        + "/versions/v1/openai/v1";
  }

  private static String reporting() {
    return Tokens.forClient(Keycloak.usersIssuerUri(), "reporting", "reporting-secret");
  }

  private static String subjectOf(String token) {
    return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]))
        .path("sub")
        .asString();
  }

  private static List<String> keyRequestSubjects() {
    return BACKEND.keyRequests().stream()
        .map(request -> request.body().path("subject").asString())
        .toList();
  }

  /** {@code length} visible ASCII characters, from ! to ~ and round again. */
  private static String visible(int length) {
    return IntStream.range(0, length)
        .mapToObj(i -> String.valueOf((char) ('!' + i % ('~' - '!' + 1))))
        .reduce("", String::concat);
  }

  private record RawResponse(int status, String body) {}

  /** A completion's head and {@code sent}, then the connection held open, the body unended. */
  private RawResponse postHeldOpen(String token, String framing, String sent) throws IOException {
    String path = "/v1/spaces/hr-acme/airlocks/team-models/versions/v1/openai/v1/chat/completions";
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(10_000);
      OutputStream out = socket.getOutputStream();
      out.write(
          ("POST "
                  + path
                  + " HTTP/1.1\r\nHost: localhost:"
                  + port
                  + "\r\nAuthorization: Bearer "
                  + token
                  + "\r\nContent-Type: application/json\r\n"
                  + framing
                  + "\r\n\r\n"
                  + sent)
              .getBytes(StandardCharsets.US_ASCII));
      out.flush();
      InputStream in = socket.getInputStream();
      String statusLine = line(in);
      int contentLength = 0;
      for (String header = line(in); !header.isEmpty(); header = line(in)) {
        if (header.toLowerCase().startsWith("content-length:")) {
          contentLength = Integer.parseInt(header.substring("content-length:".length()).strip());
        }
      }
      return new RawResponse(
          Integer.parseInt(statusLine.split(" ")[1]),
          new String(in.readNBytes(contentLength), StandardCharsets.UTF_8));
    }
  }

  private static String line(InputStream in) throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    for (int b = in.read(); b != '\n'; b = in.read()) {
      if (b < 0) throw new IOException("the connection closed mid-line");
      if (b != '\r') line.write(b);
    }
    return line.toString(StandardCharsets.US_ASCII);
  }

  /** Records whatever reaches it and answers 500: a model call is the failure under test. */
  private static int modelServer() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/",
          exchange -> {
            MODEL_CALLS.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
          });
      server.start();
      return server.getAddress().getPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
