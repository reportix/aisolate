package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.openai.client.OpenAIClient;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.FunctionDefinition;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionFunctionTool;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.OpenAiStub;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.openai.setup.OpenAiSetup;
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
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The call itself, through OpenAI's own client and real Keycloak tokens, in a pod as the controller
 * renders a gateway's: forward-models offers an {@code openai} model and an {@code ollama} one,
 * each answered by an {@link OpenAiStub}, and one whose server is not listening. The person's own
 * token asks, unless a test says otherwise. Each request leaves its request line in the buffer
 * before its model is called, and its answer line once the call ends.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = GatewayForwardIntegrationTest.GatewayPod.class)
@TestPropertySource(properties = {"aisolate.airlock=forward-models", "aisolate.version=v1"})
@Import(GatewayForwardIntegrationTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
class GatewayForwardIntegrationTest {

  /** Small, so that a test passes it cheaply and every other answer stays below it. */
  static final int MAX_ANSWER_BYTES = 4096;

  /** Short, so that a test outlasts it quickly. */
  static final Duration READ_TIMEOUT = Duration.ofSeconds(2);

  /** The catalogue's key of the openai model, which only its server may see. */
  static final String CATALOGUE_KEY = "sk-catalogue-5d2c8a91e04f7b36";

  static final String ON_BEHALF_OF = "AIsolate-On-Behalf-Of";

  /** A subject as the identity provider issues it, of a person no token here has shown. */
  static final String ASSERTED = "f3a9c1d2-5b7e-4c1a-9d3f-2e8b6a4c0d17";

  static final String QUESTION = "What does the walrus clause say?";

  static final String ANSWER = "The walrus clause ends the lease after one winter.";

  /** The backend's ingest port and the two model servers: they outlive each test. */
  static final AuditBackendStub BACKEND = AuditBackendStub.start();

  static final OpenAiStub OPENAI = OpenAiStub.start();
  static final OpenAiStub OLLAMA = OpenAiStub.start();

  /** Where phi's server would listen: no one does. */
  static final int CLOSED_PORT = closedPort();

  /** The pod's emptyDir: the ingest token and the buffer of lines not yet delivered. */
  static final Path POD = podDir();

  static final Path BUFFER = POD.resolve("buffer");

  /** The pod's clock for its key cache, which each test moves past the hour. */
  static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-04T10:00:00Z"));

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Numbers as written, so that 0.70 compares unequal to 0.7. */
  private static final JsonMapper EXACT =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  /**
   * One of the gateway's models with a server that answers it.
   *
   * @param path where its route posts, from the catalogue's URL
   * @param authorization what its server must see as the bearer: the catalogue's key, or nothing
   * @param toolCall an assistant's message calling find_rooms, as the server writes it
   */
  record Upstream(
      String model,
      OpenAiStub server,
      String path,
      String catalogueName,
      String authorization,
      String toolCall) {

    @Override
    public String toString() {
      return model;
    }
  }

  static final Upstream GPT =
      new Upstream(
          "gpt",
          OPENAI,
          "/compat/v1/chat/completions",
          "gpt-4.1-mini",
          "Bearer " + CATALOGUE_KEY,
          """
          {"role":"assistant","content":null,"refusal":null,"annotations":[],
           "tool_calls":[{"id":"call_1","type":"function",
            "function":{"name":"find_rooms","arguments":"{\\"wing\\":\\"north\\"}"}}]}\
          """);

  /** Ollama 0.17.5 writes each tool call's index and an empty content beside it. */
  static final Upstream GRANITE =
      new Upstream(
          "granite",
          OLLAMA,
          "/v1/chat/completions",
          "granite4.1:8b",
          null,
          """
          {"role":"assistant","content":"","tool_calls":[{"id":"call_1","index":0,
           "type":"function","function":{"name":"find_rooms","arguments":"{\\"wing\\":\\"north\\"}"}}]}\
          """);

  static Stream<Upstream> upstreams() {
    return Stream.of(GPT, GRANITE);
  }

  /**
   * As the controller renders a gateway's pod: the documents, an ingest with its token and a buffer
   * of its own, and the catalogue of its models alone, with no {@code AISOLATE_LLM}.
   */
  static final class GatewayPod
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(
              "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + Keycloak.usersIssuerUri(),
              "aisolate.config.dir="
                  + Path.of("src/test/resources/documents-gateway").toAbsolutePath(),
              "aisolate.audit.url=" + BACKEND.ingestUrl(),
              "aisolate.audit.token-file=" + POD.resolve("token"),
              "aisolate.audit.buffer-dir=" + BUFFER,
              "aisolate.gateway.max-answer-bytes=" + MAX_ANSWER_BYTES,
              "spring.http.client.settings.read-timeout=" + READ_TIMEOUT.toSeconds() + "s",
              "AISOLATE_LLM_0_ID=gpt",
              "AISOLATE_LLM_0_PROVIDER=openai",
              "AISOLATE_LLM_0_URL=" + OPENAI.url() + "/compat/v1",
              "AISOLATE_LLM_0_MODEL=gpt-4.1-mini",
              "AISOLATE_LLM_0_API_KEY=" + CATALOGUE_KEY,
              "AISOLATE_LLM_1_ID=granite",
              "AISOLATE_LLM_1_PROVIDER=ollama",
              "AISOLATE_LLM_1_URL=" + OLLAMA.url(),
              "AISOLATE_LLM_1_MODEL=granite4.1:8b",
              "AISOLATE_LLM_2_ID=phi",
              "AISOLATE_LLM_2_PROVIDER=ollama",
              "AISOLATE_LLM_2_URL=http://127.0.0.1:" + CLOSED_PORT,
              "AISOLATE_LLM_2_MODEL=phi4-mini")
          .applyTo(context);
    }
  }

  @TestConfiguration
  static class Stubs {
    @Bean
    InstantSource auditKeysClock() {
      return NOW::get;
    }

    /** The spans the pod would send to the OTLP endpoint. */
    @Bean
    InMemorySpanExporter spans() {
      return InMemorySpanExporter.create();
    }
  }

  @LocalServerPort int port;

  /** The real trail, which one test makes drop a request line. */
  @MockitoSpyBean AuditLog auditLog;

  @Autowired MeterRegistry meters;
  @Autowired InMemorySpanExporter spans;
  @Autowired SdkTracerProvider tracerProvider;

  /** Whether the request line was written at each moment a model server received a request. */
  private final List<Boolean> requestLineAtCall = new CopyOnWriteArrayList<>();

  @BeforeEach
  void reset() {
    // Every line of the test before is delivered, so whatever is buffered now is this test's
    await().atMost(Duration.ofSeconds(30)).until(() -> buffered().isEmpty());
    BACKEND.reset();
    OPENAI.reset();
    OLLAMA.reset();
    spans.reset();
    requestLineAtCall.clear();
    OPENAI.onRequest(() -> requestLineAtCall.add(requestLineWritten()));
    OLLAMA.onRequest(() -> requestLineAtCall.add(requestLineWritten()));
    // Every test asks for its keys afresh: what was cached an hour ago is not kept
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
  }

  @ParameterizedTest
  @MethodSource("upstreams")
  void givenEachProvidersModel_whenCompletedWithOpenAisClient_thenAnsweredBetweenTheTwoLines(
      Upstream upstream) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    upstream.server().answer(OpenAiStub.Answer.completion(assistant(ANSWER), 21, 7));

    // Act
    ChatCompletion completion = completed(eric, null, question(upstream.model()));

    // Assert: the answer, from the model's server at its route's URL, which saw the catalogue's
    // name and credentials and nothing of the caller's
    assertThat(completion.choices().getFirst().message().content()).hasValue(ANSWER);
    assertThat(upstream.server().requests()).hasSize(1);
    OpenAiStub.Request sent = upstream.server().requests().getFirst();
    assertThat(sent.method()).isEqualTo("POST");
    assertThat(sent.path()).isEqualTo(upstream.path());
    assertThat(sent.json().path("model").asString()).isEqualTo(upstream.catalogueName());
    assertThat(sent.header("Authorization")).isEqualTo(upstream.authorization());
    assertThat(sent.header("Content-Type")).isEqualTo("application/json");
    assertThat(sent.header("Accept")).isEqualTo("application/json");
    // Those three, and what HTTP itself needs: no other header, the caller's among them
    List<String> headers =
        new ArrayList<>(List.of("accept", "content-length", "content-type", "host", "user-agent"));
    if (upstream.authorization() != null) headers.add("authorization");
    assertThat(sent.headers().keySet()).containsExactlyInAnyOrderElementsOf(headers);
    assertThat(sent.headers().toString()).doesNotContain(eric);
    // The request line was in the buffer, or already delivered, before the model was called
    assertThat(requestLineAtCall).containsExactly(true);
    List<JsonNode> lines = gatewayLines(2);
    JsonNode request = lines.get(0);
    JsonNode answer = lines.get(1);
    assertThat(request.path("event").asString()).isEqualTo("gateway_request");
    assertThat(answer.path("event").asString()).isEqualTo("gateway_answer");
    assertThat(request.path("trace_id").asString()).matches("[0-9a-f]{32}");
    assertThat(answer.path("trace_id")).isEqualTo(request.path("trace_id"));
    assertThat(request.path("user").asString()).isEqualTo("eric@example.com");
    assertThat(request.path("asserted_by").isNull()).isTrue();
    assertThat(request.path("model"))
        .isEqualTo(
            JSON.readTree(
                "{\"id\":\"%s\",\"name\":\"%s\",\"provider\":\"%s\"}"
                    .formatted(upstream.model(), upstream.catalogueName(), provider(upstream))));
    assertThat(request.path("stream").asBoolean()).isFalse();
    assertThat(request.path("message_count").asInt()).isEqualTo(1);
    assertThat(request.path("tool_count").asInt()).isZero();
    // The request line opens to the request as received: what was sent on, its model the
    // gateway's id rather than the catalogue's name
    JsonNode received = opened(request, "request");
    assertThat(received).isEqualTo(((ObjectNode) sent.json()).put("model", upstream.model()));
    // and the body the line was made of is still that request after the call: what went on was
    // a copy, its model replaced
    ArgumentCaptor<GatewayLine.Request> requestLine =
        ArgumentCaptor.forClass(GatewayLine.Request.class);
    verify(auditLog).record(requestLine.capture(), any());
    assertThat(requestLine.getValue().request()).isEqualTo(received);
    // The answer line opens to the assistant's message, with the server's counts
    assertThat(answer.path("outcome").asString()).isEqualTo("answered");
    assertThat(answer.path("status").asInt()).isEqualTo(200);
    assertThat(answer.path("model").path("input_tokens").asInt()).isEqualTo(21);
    assertThat(answer.path("model").path("output_tokens").asInt()).isEqualTo(7);
    assertThat(answer.path("tool_call_count").asInt()).isZero();
    String delivered = SealOpener.open(answer, AuditBackendStub.privateKey()).get("answer");
    assertThat(JSON.readTree(delivered)).isEqualTo(JSON.readTree(assistant(ANSWER)));
    assertThat(answer.path("answer_bytes").asLong())
        .isEqualTo(delivered.getBytes(StandardCharsets.UTF_8).length);
    // The person's own token: the person's key is the caller's, asked for once
    assertThat(keyRequestSubjects()).containsExactly(subjectOf(eric));
  }

  @Test
  void givenAClientNamingThePerson_whenCompleted_thenItsServerSeesNeitherTheHeaderNorTheToken()
      throws Exception {
    // Arrange: forward-models' gateway lets reporting name the person
    String reporting = reporting();
    OLLAMA.answer(OpenAiStub.Answer.completion(assistant(ANSWER), 21, 7));

    // Act
    completed(reporting, ASSERTED, question("granite"));

    // Assert: nothing of the caller went on; the lines are the named person's
    OpenAiStub.Request sent = OLLAMA.requests().getFirst();
    assertThat(sent.headers())
        .doesNotContainKeys(ON_BEHALF_OF.toLowerCase(Locale.ROOT), "authorization");
    assertThat(sent.headers().toString()).doesNotContain(reporting, ASSERTED);
    assertThat(sent.text()).doesNotContain(ASSERTED);
    List<JsonNode> lines = gatewayLines(2);
    for (JsonNode line : lines) {
      assertThat(line.path("user").asString()).isEqualTo(ASSERTED);
      assertThat(line.path("client").asString()).isEqualTo("reporting");
      assertThat(line.path("asserted_by").asString()).isEqualTo("reporting");
    }
    assertThat(keyRequestSubjects()).containsExactly(subjectOf(reporting), ASSERTED);
  }

  static Stream<Arguments> everyAdmittedField() {
    return Stream.of(
        arguments(
            GPT,
            named(
                "every field an openai model takes",
                """
                {"model":"gpt",
                 "messages":[
                  {"role":"system","content":"You answer about leases.","name":"policy"},
                  {"role":"developer","content":[{"type":"text","text":"Be brief."}]},
                  {"role":"user","content":"Which room is free?","name":"eric"},
                  {"role":"assistant","content":null,"refusal":null,"tool_calls":[{"id":"call_1",
                   "type":"function","function":{"name":"find_rooms","arguments":"{\\"wing\\":\\"north\\"}"}}]},
                  {"role":"tool","tool_call_id":"call_1","content":"Kestrel"}],
                 "tools":[{"type":"function","function":{"name":"find_rooms",
                  "description":"Free rooms in a wing.","strict":true,
                  "parameters":{"type":"object","properties":{"wing":{"type":"string"}}}}}],
                 "tool_choice":{"type":"function","function":{"name":"find_rooms"}},
                 "stream":false,"temperature":0.70,"top_p":0.9,"max_tokens":256,
                 "max_completion_tokens":300,"stop":["\\n\\n","END"],"seed":42,
                 "frequency_penalty":0.5,"presence_penalty":-0.25,
                 "response_format":{"type":"json_schema","json_schema":{"name":"room",
                  "description":"One room.","schema":{"type":"object"},"strict":true}}}
                """)),
        arguments(
            GRANITE,
            named(
                "every field an ollama model takes",
                """
                {"model":"granite",
                 "messages":[
                  {"role":"system","content":"You answer about leases."},
                  {"role":"user","content":[{"type":"text","text":"Which room is free?"}]},
                  {"role":"assistant","content":"","tool_calls":[{"id":"call_1","index":0,
                   "type":"function","function":{"name":"find_rooms","arguments":"{}"}}]},
                  {"role":"tool","tool_call_id":"call_1","content":"Kestrel"}],
                 "tools":[{"type":"function","function":{"name":"find_rooms",
                  "description":"Free rooms.","parameters":{"type":"object"}}}],
                 "tool_choice":"auto","stream":false,"temperature":0.70,"top_p":0.9,
                 "max_tokens":256,"stop":"END","seed":42,"frequency_penalty":0.5,
                 "presence_penalty":-0.25,
                 "response_format":{"type":"json_schema","json_schema":{"name":"room",
                  "schema":{"type":"object"},"strict":true}}}
                """)));
  }

  @ParameterizedTest
  @MethodSource("everyAdmittedField")
  void givenEveryAdmittedField_whenCompleted_thenEachReachesTheServerWithItsValue(
      Upstream upstream, String body) {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    upstream.server().answer(OpenAiStub.Answer.completion(assistant("Kestrel."), 50, 2));

    // Act
    HttpResponse<String> response = post(eric, body.getBytes(StandardCharsets.UTF_8));

    // Assert: the same JSON value, numbers as written, its model the catalogue's name alone
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode sent = EXACT.readTree(upstream.server().requests().getFirst().text());
    assertThat(sent)
        .isEqualTo(((ObjectNode) EXACT.readTree(body)).put("model", upstream.catalogueName()));
  }

  @ParameterizedTest
  @MethodSource("upstreams")
  void givenAToolRoundTripByOpenAisClient_whenCompleted_thenTwoPairsOfLines(Upstream upstream)
      throws Exception {
    // Arrange: the model calls find_rooms, then answers once the client sends its result
    String eric = Tokens.forUser("eric", "password");
    upstream
        .server()
        .answer(
            OpenAiStub.Answer.completion(upstream.toolCall(), 30, 12),
            OpenAiStub.Answer.completion(assistant("Kestrel is free."), 45, 5));
    ChatCompletionFunctionTool findRooms =
        ChatCompletionFunctionTool.builder()
            .function(FunctionDefinition.builder().name("find_rooms").build())
            .build();

    // Act: the client writes the first answer's message back beside the tool's result
    ChatCompletion first =
        completed(eric, null, question(upstream.model(), params -> params.addTool(findRooms)));
    ChatCompletion second =
        completed(
            eric,
            null,
            question(
                upstream.model(),
                params ->
                    params
                        .addTool(findRooms)
                        .addMessage(first.choices().getFirst().message().toParam())
                        .addMessage(
                            ChatCompletionToolMessageParam.builder()
                                .toolCallId("call_1")
                                .content("Kestrel")
                                .build())));

    // Assert: each request its pair of lines, joined by its own trace
    assertThat(second.choices().getFirst().message().content()).hasValue("Kestrel is free.");
    List<JsonNode> lines = gatewayLines(4);
    assertThat(lines)
        .extracting(line -> line.path("event").asString())
        .containsExactly("gateway_request", "gateway_answer", "gateway_request", "gateway_answer");
    assertThat(lines.get(1).path("trace_id")).isEqualTo(lines.get(0).path("trace_id"));
    assertThat(lines.get(3).path("trace_id")).isEqualTo(lines.get(2).path("trace_id"));
    assertThat(lines.get(2).path("trace_id")).isNotEqualTo(lines.get(0).path("trace_id"));
    assertThat(lines.get(1).path("tool_call_count").asInt()).isEqualTo(1);
    assertThat(opened(lines.get(1), "answer")).isEqualTo(JSON.readTree(upstream.toolCall()));
    assertThat(lines.get(2).path("message_count").asInt()).isEqualTo(3);
    assertThat(lines.get(2).path("tool_count").asInt()).isEqualTo(1);
    JsonNode roundTrip = opened(lines.get(2), "request").path("messages");
    assertThat(roundTrip.get(1).path("tool_calls").get(0).path("id").asString())
        .isEqualTo("call_1");
    assertThat(roundTrip.get(2).path("content").asString()).isEqualTo("Kestrel");
    assertThat(lines.get(3).path("tool_call_count").asInt()).isZero();
  }

  @Test
  void givenABodyWithACharacterOutsideTheBasicPlane_whenCompleted_thenItReachesTheServerAsSent()
      throws Exception {
    // Arrange: the seal is four bytes in UTF-8, a surrogate pair in Java's strings
    String eric = Tokens.forUser("eric", "password");
    String question = "Is the 🦭 room free?";
    OLLAMA.answer(OpenAiStub.Answer.completion(assistant("It is."), 9, 2));
    byte[] body =
        ("{\"model\":\"granite\",\"messages\":[{\"role\":\"user\",\"content\":\""
                + question
                + "\"}]}")
            .getBytes(StandardCharsets.UTF_8);

    // Act
    HttpResponse<String> response = post(eric, body);

    // Assert: its four bytes went on as they came, neither escaped nor replaced, and the request
    // line holds the same
    assertThat(response.statusCode()).isEqualTo(200);
    String sent = OLLAMA.requests().getFirst().text();
    assertThat(sent).contains(question).doesNotContain("\\u");
    assertThat(opened(gatewayLines(2).getFirst(), "request").path("messages").get(0))
        .isEqualTo(JSON.readTree("{\"role\":\"user\",\"content\":\"" + question + "\"}"));
  }

  @ParameterizedTest
  @MethodSource("upstreams")
  void givenTheServersRejectionInOpenAisFormat_whenCompleted_thenRelayedAndTheLogHasTheStatusAlone(
      Upstream upstream, CapturedOutput log) throws Exception {
    // Arrange: the server's message quotes what it was sent
    String eric = Tokens.forUser("eric", "password");
    String quoted = "Invalid value for temperature in the walrus clause request";
    upstream
        .server()
        .answer(
            OpenAiStub.Answer.of(
                400,
                """
                {"error":{"message":"%s","type":"invalid_request_error","param":"temperature",
                 "code":"invalid_value"}}\
                """
                    .formatted(quoted)));

    // Act
    OpenAIServiceException rejected = refused(eric, question(upstream.model()));

    // Assert: the caller, who sent the conversation, gets the server's status and message; the
    // log and the line keep the status alone
    assertThat(rejected.statusCode()).isEqualTo(400);
    assertThat(rejected.getMessage()).contains(quoted);
    assertThat(rejected.code()).hasValue("invalid_value");
    JsonNode answer = answerLine();
    assertThat(answer.path("outcome").asString()).isEqualTo("upstream_error");
    assertThat(answer.path("status").asInt()).isEqualTo(400);
    assertThat(answer.path("sealed").path("parts").has("answer")).isFalse();
    assertThat(answer.path("answer_bytes").asLong()).isZero();
    assertThat(log.getAll()).contains("HTTP 400").doesNotContain(quoted);
  }

  static Stream<Arguments> serversThatFail() {
    return Stream.of(
        arguments(
            named("refusing the catalogue's key", "gpt"),
            OpenAiStub.Answer.of(
                401,
                """
                {"error":{"message":"Incorrect API key provided: sk-cata*********7b36.",
                 "type":"invalid_request_error","param":null,"code":"invalid_api_key"}}\
                """),
            "credentials_refused",
            "Incorrect API key"),
        arguments(
            named("denying the catalogue's key the model, naming its project", "gpt"),
            OpenAiStub.Answer.of(
                403,
                """
                {"error":{"message":"Project proj_k3stR3l does not have access to model gpt-4.1-mini",
                 "type":"invalid_request_error","param":null,"code":"model_not_found"}}\
                """),
            "credentials_refused",
            "proj_k3stR3l"),
        arguments(
            named("failing", "granite"),
            OpenAiStub.Answer.of(
                500,
                "{\"error\":{\"message\":\"the walrus runner crashed\",\"type\":\"api_error\"}}"),
            "upstream_error",
            "walrus runner"),
        arguments(named("not listening", "phi"), null, "upstream_error", null));
  }

  @ParameterizedTest
  @MethodSource("serversThatFail")
  void givenTheModelsServerFailing_whenCompleted_then502WithAPlainMessageAndTheLineUpstreamError(
      String model, OpenAiStub.Answer answer, String code, String serversWords, CapturedOutput log)
      throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    if (answer != null) {
      (model.equals("gpt") ? OPENAI : OLLAMA).answer(answer);
    }

    // Act
    OpenAIServiceException failed = refused(eric, question(model));

    // Assert: the gateway's own words, never the server's, which may quote the key masked or name
    // the provider's account
    assertThat(failed.statusCode()).isEqualTo(502);
    assertThat(failed.type()).hasValue("server_error");
    assertThat(failed.code()).hasValue(code);
    assertThat(failed.getMessage()).doesNotContain("sk-cata", CATALOGUE_KEY);
    assertThat(log.getAll()).doesNotContain("sk-cata", CATALOGUE_KEY);
    if (serversWords != null) {
      assertThat(failed.getMessage()).doesNotContain(serversWords);
      assertThat(failed.body().toString()).doesNotContain(serversWords);
      assertThat(log.getAll()).doesNotContain(serversWords);
    }
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("upstream_error");
    assertThat(line.path("status").asInt()).isEqualTo(502);
    assertThat(line.path("model").path("input_tokens").isNull()).isTrue();
  }

  @Test
  void givenNoAnswerWithinTheReadTimeout_whenCompleted_then504AndTheLineTimeout() throws Exception {
    // Arrange: the server answers once the read timeout has passed
    String eric = Tokens.forUser("eric", "password");
    OLLAMA.answer(
        OpenAiStub.Answer.completion(assistant(ANSWER), 21, 7).after(READ_TIMEOUT.plusSeconds(3)));

    // Act
    OpenAIServiceException failed = refused(eric, question("granite"));

    // Assert
    assertThat(failed.statusCode()).isEqualTo(504);
    assertThat(failed.type()).hasValue("server_error");
    assertThat(failed.code()).hasValue("timeout");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("timeout");
    assertThat(line.path("status").asInt()).isEqualTo(504);
    assertThat(line.path("duration_ms").asLong()).isGreaterThanOrEqualTo(READ_TIMEOUT.toMillis());
  }

  static Stream<Arguments> answersPastTheLimit() {
    return Stream.of(
        arguments(
            named(
                "a message past maxAnswerBytes",
                OpenAiStub.Answer.completion(assistant("x".repeat(MAX_ANSWER_BYTES)), 21, 900))),
        arguments(
            named(
                "a body past what a plain answer is read to, its message small",
                OpenAiStub.Answer.of(
                    200,
                    "{\"choices\":[{\"index\":0,\"message\":"
                        + assistant(ANSWER)
                        + "}],\"system_fingerprint\":\""
                        + "x".repeat(MAX_ANSWER_BYTES + 65536)
                        + "\"}"))));
  }

  @ParameterizedTest
  @MethodSource("answersPastTheLimit")
  void givenAPlainAnswerPastTheLimit_whenCompleted_then502AnswerTooLargeAndTheLineCutWithout(
      OpenAiStub.Answer tooLarge) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    OPENAI.answer(tooLarge);

    // Act
    OpenAIServiceException cut = refused(eric, question("gpt"));

    // Assert: nothing of the answer reached the caller, so the line holds none of it
    assertThat(cut.statusCode()).isEqualTo(502);
    assertThat(cut.code()).hasValue("answer_too_large");
    assertThat(cut.getMessage()).doesNotContain("xxxx");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("cut");
    assertThat(line.path("status").asInt()).isEqualTo(502);
    assertThat(line.path("sealed").path("parts").has("answer")).isFalse();
    assertThat(line.path("answer_bytes").asLong()).isZero();
  }

  @Test
  void givenARequestLineTheBufferDidNotKeep_whenFailingClosed_then503AndTheModelNeverReached() {
    // Arrange: the pod fails closed, as it does unless told otherwise
    String eric = Tokens.forUser("eric", "password");
    doReturn(false).when(auditLog).record(any(GatewayLine.Request.class), any());
    OLLAMA.answer(OpenAiStub.Answer.completion(assistant(ANSWER), 21, 7));

    // Act
    OpenAIServiceException refused = refused(eric, question("granite"));

    // Assert: nothing reaches a model before it is recorded
    assertThat(refused.statusCode()).isEqualTo(503);
    assertThat(refused.type()).hasValue("server_error");
    assertThat(refused.code()).hasValue("audit_unavailable");
    assertThat(refused.getMessage()).contains("audit unavailable");
    assertThat(OLLAMA.requests()).isEmpty();
    verify(auditLog, never()).record(any(GatewayLine.Answer.class), any());
  }

  @Test
  void givenAnAnsweredRequest_whenItsTokensAreCounted_thenUnderTheAirlockAndItsVersion()
      throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    OPENAI.answer(OpenAiStub.Answer.completion(assistant(ANSWER), 21, 7));
    double input = tokens("input");
    double output = tokens("output");

    // Act
    completed(eric, null, question("gpt"));

    // Assert: Spring AI's token counter, tagged as an airlock's model calls are
    await().atMost(Duration.ofSeconds(10)).until(() -> tokens("input") - input == 21);
    assertThat(tokens("output") - output).isEqualTo(7);
  }

  @Test
  void givenAnAnsweredRequest_whenTraced_thenTheModelsSpanHoldsCountsAndNoText() throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    OPENAI.answer(OpenAiStub.Answer.completion(assistant(ANSWER), 21, 7));

    // Act
    completed(eric, null, question("gpt"));

    // Assert: the model's span inside the gateway's, with the counts; nothing said, nobody named
    String traceId = gatewayLines(2).getFirst().path("trace_id").asString();
    AtomicReference<List<SpanData>> trace = new AtomicReference<>();
    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> {
          tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
          trace.set(
              spans.getFinishedSpanItems().stream()
                  .filter(span -> span.getTraceId().equals(traceId))
                  .toList());
          return trace.get().stream().anyMatch(span -> span.getName().startsWith("gateway "));
        });
    SpanData root = spanNamed(trace.get(), "gateway hr-acme/forward-models");
    SpanData model = spanNamed(trace.get(), "chat gpt-4.1-mini");
    assertThat(model.getParentSpanId()).isEqualTo(root.getSpanId());
    // Observation key values, text on the span
    assertThat(attribute(model, "gen_ai.usage.input_tokens")).isEqualTo("21");
    assertThat(attribute(model, "gen_ai.usage.output_tokens")).isEqualTo("7");
    assertThat(attribute(model, "aisolate.llm")).isEqualTo("gpt");
    assertThat(trace.get())
        .noneMatch(span -> {
          String exposed = exposed(span);
          return exposed.contains("walrus")
              || exposed.contains("eric")
              || exposed.contains(CATALOGUE_KEY);
        });
  }

  /** What a span carries out of the pod: its attributes, its events with theirs, its status. */
  private static String exposed(SpanData span) {
    String events =
        span.getEvents().stream()
            .map(event -> event.getName() + event.getAttributes())
            .reduce("", String::concat);
    return span.getAttributes() + " " + events + " " + span.getStatus().getDescription();
  }

  private static String attribute(SpanData span, String key) {
    return span.getAttributes().get(AttributeKey.stringKey(key));
  }

  private static SpanData spanNamed(List<SpanData> trace, String name) {
    return trace.stream()
        .filter(span -> name.equals(span.getName()))
        .findFirst()
        .orElseThrow(() ->
            new AssertionError(
                name + " is not among " + trace.stream().map(SpanData::getName).toList()));
  }

  /** Spring AI's token counter of the gpt model under forward-models v1, of one type. */
  private double tokens(String type) {
    return meters
        .find("gen_ai.client.token.usage")
        .tags(
            "airlock",
            "forward-models",
            "version",
            "v1",
            "gen_ai.request.model",
            "gpt-4.1-mini",
            "gen_ai.token.type",
            type)
        .counters()
        .stream()
        .mapToDouble(Counter::count)
        .sum();
  }

  /** The answer line of the one request the test made. */
  private JsonNode answerLine() throws Exception {
    List<JsonNode> lines = gatewayLines(2);
    assertThat(lines.get(1).path("event").asString()).isEqualTo("gateway_answer");
    return lines.get(1);
  }

  /** The gateway's lines the backend took, once there are {@code count}, in order. */
  private static List<JsonNode> gatewayLines(int count) {
    await().atMost(Duration.ofSeconds(30)).until(() -> gatewayLinesNow().size() >= count);
    List<JsonNode> lines = gatewayLinesNow();
    assertThat(lines).hasSize(count);
    for (JsonNode line : lines) {
      assertThat(line.path("text").asString()).isEqualTo("sealed");
      assertThat(line.path("sealed").path("key_id").asString()).isEqualTo(AuditBackendStub.KEY_ID);
    }
    return lines;
  }

  private static List<JsonNode> gatewayLinesNow() {
    return BACKEND.received().stream()
        .map(JSON::readTree)
        .filter(line -> line.path("event").asString().startsWith("gateway_"))
        .toList();
  }

  /** A sealed part of the line, opened with the person's private key, as JSON. */
  private static JsonNode opened(JsonNode line, String part) throws Exception {
    return JSON.readTree(SealOpener.open(line, AuditBackendStub.privateKey()).get(part));
  }

  /**
   * Whether a request line was in the pod's buffer or already at the backend: read at the backend,
   * in the buffer, then at the backend again, since the sender may deliver it in between.
   */
  private static boolean requestLineWritten() {
    return atTheBackend()
        || buffered().stream().anyMatch(GatewayForwardIntegrationTest::isRequestLine)
        || atTheBackend();
  }

  private static boolean atTheBackend() {
    return BACKEND.received().stream().anyMatch(GatewayForwardIntegrationTest::isRequestLine);
  }

  private static boolean isRequestLine(String line) {
    return JSON.readTree(line).path("event").asString().equals("gateway_request");
  }

  /** The lines in the pod's buffer, not yet delivered; one delivered while being read is gone. */
  private static List<String> buffered() {
    try (Stream<Path> files = Files.list(BUFFER)) {
      List<String> lines = new ArrayList<>();
      for (Path file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
        try {
          lines.add(Files.readString(file));
        } catch (NoSuchFileException delivered) {
          // The sender took it between the listing and the read
        }
      }
      return lines;
    } catch (NoSuchFileException notYet) {
      return List.of();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String assistant(String content) {
    return JSON.writeValueAsString(Map.of("role", "assistant", "content", content));
  }

  private static String provider(Upstream upstream) {
    return upstream == GPT ? "openai" : "ollama";
  }

  private static ChatCompletionCreateParams question(String model) {
    return question(model, params -> {});
  }

  private static ChatCompletionCreateParams question(
      String model, Consumer<ChatCompletionCreateParams.Builder> more) {
    ChatCompletionCreateParams.Builder params =
        ChatCompletionCreateParams.builder().model(model).addUserMessage(QUESTION);
    more.accept(params);
    return params.build();
  }

  private ChatCompletion completed(
      String token, String onBehalfOf, ChatCompletionCreateParams params) {
    return withClient(token, onBehalfOf, client -> client.chat().completions().create(params));
  }

  private OpenAIServiceException refused(String token, ChatCompletionCreateParams params) {
    return withClient(
        token,
        null,
        client ->
            catchThrowableOfType(
                OpenAIServiceException.class, () -> client.chat().completions().create(params)));
  }

  /** OpenAI's own client, as a caller sets it up: the gateway's base URL, the token as its key. */
  private <T> T withClient(String token, String onBehalfOf, Function<OpenAIClient, T> call) {
    OpenAIClient client =
        OpenAiSetup.setupSyncClient(
            baseUrl(),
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
    try {
      return call.apply(client);
    } finally {
      client.close();
    }
  }

  /** A completion whose bytes the test chooses, with the person's token. */
  private HttpResponse<String> post(String token, byte[] body) {
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(URI.create(baseUrl() + "/chat/completions")), token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build());
  }

  private String baseUrl() {
    return "http://localhost:"
        + port
        + "/v1/spaces/hr-acme/airlocks/forward-models/versions/v1/openai/v1";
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

  private static int closedPort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path podDir() {
    try {
      Path pod = Files.createTempDirectory("gateway-pod");
      Files.writeString(pod.resolve("token"), "the-ingest-token\n");
      return pod;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
