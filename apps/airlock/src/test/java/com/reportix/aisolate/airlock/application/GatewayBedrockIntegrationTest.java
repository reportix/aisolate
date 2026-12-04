package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.openai.client.OpenAIClient;
import com.openai.core.http.StreamResponse;
import com.openai.errors.SseException;
import com.openai.models.FunctionDefinition;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionFunctionTool;
import com.openai.models.chat.completions.ChatCompletionMessageToolCall;
import com.openai.models.chat.completions.ChatCompletionStreamOptions;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.ConverseStub;
import com.reportix.aisolate.airlock.support.ConverseStub.Answer;
import com.reportix.aisolate.airlock.support.ConverseStub.Frame;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import io.micrometer.observation.ObservationRegistry;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.openai.setup.OpenAiSetup;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A Bedrock model through a gateway, with OpenAI's own client and real Keycloak tokens, in a pod as
 * the controller renders a gateway's: bedrock-models offers {@code nova}, whose catalogue URL names
 * its Region as Bedrock's does and reaches a {@link ConverseStub} (the test JVM resolves {@code
 * .test} hosts to the loopback address), and {@code nova-down}, whose endpoint is not listening.
 * The model read timeout and the exchange's maximum duration are short, so that a test outlasts
 * them quickly.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = GatewayBedrockIntegrationTest.GatewayPod.class)
@TestPropertySource(properties = {"aisolate.airlock=bedrock-models", "aisolate.version=v1"})
@ExtendWith(OutputCaptureExtension.class)
class GatewayBedrockIntegrationTest {

  /** Small, so that a test passes it cheaply and every other answer stays below it. */
  static final int MAX_ANSWER_BYTES = 4096;

  /** How long the model's endpoint may stay silent: short, so that a test outlasts it quickly. */
  static final Duration READ_TIMEOUT = Duration.ofSeconds(1);

  /** The exchange's maximum duration: well past the read timeout and every other stream here. */
  static final Duration MAX_DURATION = Duration.ofSeconds(4);

  /** The catalogue's keys of the Bedrock models, which only AWS may see, the secret not even so. */
  static final String ACCESS_KEY_ID = "AKIAGATEWAYEXAMPLE07";

  static final String SECRET_ACCESS_KEY = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYGATEWAYKEY";

  /** The catalogue's model id, which only Bedrock knows the model by. */
  static final String BEDROCK_MODEL = "amazon.nova-lite-v1:0";

  static final String QUESTION = "What does the walrus clause say?";

  static final String ANSWER = "The walrus clause ends the lease after one winter.";

  /** The answer as ConverseStream streams it, piece by piece. */
  static final List<String> PIECES =
      List.of("The walrus clause ", "ends the lease ", "after one winter.");

  /** A header of the caller's own, which nothing sends on. */
  static final String CALLERS_HEADER = "X-Walrus-Note";

  static final AuditBackendStub BACKEND = AuditBackendStub.start();

  static final ConverseStub BEDROCK = ConverseStub.start();

  /** Where nova-down's endpoint would listen: no one does. */
  static final int CLOSED_PORT = closedPort();

  static final Path POD = podDir();

  static final Path BUFFER = POD.resolve("buffer");

  private static final JsonMapper JSON = JsonMapper.builder().build();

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
              "aisolate.exchange.max-duration=" + MAX_DURATION.toSeconds() + "s",
              "spring.http.client.settings.read-timeout=" + READ_TIMEOUT.toSeconds() + "s",
              "AISOLATE_LLM_0_ID=nova",
              "AISOLATE_LLM_0_PROVIDER=bedrock",
              "AISOLATE_LLM_0_URL=" + endpoint(BEDROCK.port()),
              "AISOLATE_LLM_0_MODEL=" + BEDROCK_MODEL,
              "AISOLATE_LLM_0_ACCESS_KEY_ID=" + ACCESS_KEY_ID,
              "AISOLATE_LLM_0_SECRET_ACCESS_KEY=" + SECRET_ACCESS_KEY,
              "AISOLATE_LLM_1_ID=nova-down",
              "AISOLATE_LLM_1_PROVIDER=bedrock",
              "AISOLATE_LLM_1_URL=" + endpoint(CLOSED_PORT),
              "AISOLATE_LLM_1_MODEL=amazon.nova-micro-v1:0",
              "AISOLATE_LLM_1_ACCESS_KEY_ID=" + ACCESS_KEY_ID,
              "AISOLATE_LLM_1_SECRET_ACCESS_KEY=" + SECRET_ACCESS_KEY)
          .applyTo(context);
    }
  }

  @LocalServerPort int port;

  @BeforeEach
  void reset() {
    // Every line of the test before is delivered, so whatever is buffered now is this test's
    await().atMost(Duration.ofSeconds(30)).until(() -> buffered().isEmpty());
    BACKEND.reset();
    BEDROCK.reset();
  }

  @Test
  void givenAQuestion_whenCompletedWithOpenAisClient_thenTranslatedSignedAndAnsweredBetweenLines(
      CapturedOutput log) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    BEDROCK.answer(Answer.text(ANSWER));

    // Act
    ChatCompletion completion = completed(eric, question("nova"));

    // Assert: OpenAI's completion, its id the trace's and its model the gateway's id
    List<JsonNode> lines = gatewayLines(2);
    String traceId = lines.get(0).path("trace_id").asString();
    assertThat(completion.id()).isEqualTo("chatcmpl-" + traceId);
    assertThat(completion.model()).isEqualTo("nova");
    assertThat(completion.choices().getFirst().message().content()).hasValue(ANSWER);
    assertThat(completion.choices().getFirst().finishReason().asString()).isEqualTo("stop");
    assertThat(completion.usage().orElseThrow().promptTokens()).isEqualTo(12);
    assertThat(completion.usage().orElseThrow().completionTokens()).isEqualTo(3);
    // Converse at the catalogue's model, the question translated, signed with the catalogue's
    // key for its Region, and nothing of the caller's
    assertThat(BEDROCK.requests()).hasSize(1);
    ConverseStub.Request sent = BEDROCK.requests().getFirst();
    assertThat(sent.method()).isEqualTo("POST");
    assertThat(sent.rawPath()).isEqualTo("/model/amazon.nova-lite-v1%3A0/converse");
    assertThat(JSON.readTree(sent.body()))
        .isEqualTo(
            JSON.readTree(
                "{\"messages\":[{\"role\":\"user\",\"content\":[{\"text\":\"%s\"}]}]}"
                    .formatted(QUESTION)));
    assertSignedByTheCatalogueAlone(sent, eric);
    // The two lines, the model by its gateway id, catalogue name and provider
    assertThat(lines.get(0).path("model"))
        .isEqualTo(
            JSON.readTree(
                "{\"id\":\"nova\",\"name\":\"%s\",\"provider\":\"bedrock\"}"
                    .formatted(BEDROCK_MODEL)));
    JsonNode answer = lines.get(1);
    assertThat(answer.path("trace_id").asString()).isEqualTo(traceId);
    assertThat(answer.path("outcome").asString()).isEqualTo("answered");
    assertThat(answer.path("status").asInt()).isEqualTo(200);
    assertThat(answer.path("model").path("input_tokens").asInt()).isEqualTo(12);
    assertThat(answer.path("model").path("output_tokens").asInt()).isEqualTo(3);
    assertThat(answer.path("tool_call_count").asInt()).isZero();
    String delivered = SealOpener.open(answer, AuditBackendStub.privateKey()).get("answer");
    assertThat(JSON.readTree(delivered))
        .isEqualTo(JSON.readTree("{\"role\":\"assistant\",\"content\":\"%s\"}".formatted(ANSWER)));
    assertThat(answer.path("answer_bytes").asLong())
        .isEqualTo(delivered.getBytes(StandardCharsets.UTF_8).length);
    assertThat(log.getAll()).doesNotContain(QUESTION, ANSWER, SECRET_ACCESS_KEY);
  }

  @ParameterizedTest(name = "the caller asked for the usage: {0}")
  @ValueSource(booleans = {false, true})
  void givenAStreamedQuestion_whenStreamedWithOpenAisClient_thenInOrderAndTheLineHoldsTheMessage(
      boolean usageAsked, CapturedOutput log) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    BEDROCK.answer(Answer.stream(answered()));

    // Act
    List<ChatCompletionChunk> chunks =
        streamed(
            eric,
            question(
                "nova",
                params -> {
                  if (usageAsked) {
                    params.streamOptions(
                        ChatCompletionStreamOptions.builder().includeUsage(true).build());
                  }
                }));

    // Assert: the pieces in order, each chunk the trace's id and the gateway's model, the counts
    // only when asked
    List<JsonNode> lines = gatewayLines(2);
    String traceId = lines.get(0).path("trace_id").asString();
    assertThat(contents(chunks)).containsExactlyElementsOf(PIECES);
    assertThat(chunks).allMatch(chunk -> chunk.id().equals("chatcmpl-" + traceId));
    assertThat(chunks).allMatch(chunk -> chunk.model().equals("nova"));
    assertThat(chunks.stream().filter(chunk -> chunk.usage().isPresent()).count())
        .isEqualTo(usageAsked ? 1 : 0);
    ConverseStub.Request sent = BEDROCK.requests().getFirst();
    assertThat(sent.rawPath()).isEqualTo("/model/amazon.nova-lite-v1%3A0/converse-stream");
    assertSignedByTheCatalogueAlone(sent, eric);
    JsonNode answer = lines.get(1);
    assertThat(answer.path("stream").asBoolean()).isTrue();
    assertThat(answer.path("outcome").asString()).isEqualTo("answered");
    assertThat(answer.path("status").asInt()).isEqualTo(200);
    assertThat(answer.path("model").path("input_tokens").asInt()).isEqualTo(21);
    assertThat(answer.path("model").path("output_tokens").asInt()).isEqualTo(7);
    String delivered = SealOpener.open(answer, AuditBackendStub.privateKey()).get("answer");
    assertThat(JSON.readTree(delivered)).isEqualTo(message(String.join("", PIECES)));
    assertThat(answer.path("answer_bytes").asLong())
        .isEqualTo(delivered.getBytes(StandardCharsets.UTF_8).length);
    assertThat(log.getAll()).doesNotContain(QUESTION, PIECES.get(1));
  }

  @Test
  void givenAToolRoundTripByOpenAisClient_whenCompleted_thenToolUseAndToolResultAndTwoPairsOfLines()
      throws Exception {
    // Arrange: the model calls find_rooms, then answers once the client sends its result
    String eric = Tokens.forUser("eric", "password");
    BEDROCK.answer(
        Answer.ok(
            """
            {"output":{"message":{"role":"assistant","content":[
              {"toolUse":{"toolUseId":"tooluse_1","name":"find_rooms","input":{"wing":"north"}}}]}},
             "stopReason":"tool_use","usage":{"inputTokens":30,"outputTokens":12,"totalTokens":42},
             "metrics":{"latencyMs":120}}\
            """),
        Answer.text("Kestrel is free."));
    ChatCompletionFunctionTool findRooms =
        ChatCompletionFunctionTool.builder()
            .function(FunctionDefinition.builder().name("find_rooms").build())
            .build();

    // Act: the client writes the first answer's message back beside the tool's result
    ChatCompletion first = completed(eric, question("nova", params -> params.addTool(findRooms)));
    ChatCompletion second =
        completed(
            eric,
            question(
                "nova",
                params ->
                    params
                        .addTool(findRooms)
                        .addMessage(first.choices().getFirst().message().toParam())
                        .addMessage(
                            ChatCompletionToolMessageParam.builder()
                                .toolCallId("tooluse_1")
                                .content("Kestrel")
                                .build())));

    // Assert: the call as OpenAI's, then the round trip as Converse's
    ChatCompletionMessageToolCall call =
        first.choices().getFirst().message().toolCalls().orElseThrow().getFirst();
    assertThat(call.asFunction().id()).isEqualTo("tooluse_1");
    assertThat(call.asFunction().function().name()).isEqualTo("find_rooms");
    assertThat(call.asFunction().function().arguments()).isEqualTo("{\"wing\":\"north\"}");
    assertThat(first.choices().getFirst().finishReason().asString()).isEqualTo("tool_calls");
    assertThat(second.choices().getFirst().message().content()).hasValue("Kestrel is free.");
    assertThat(JSON.readTree(BEDROCK.requests().get(1).body()))
        .isEqualTo(
            JSON.readTree(
                """
                {"messages":[
                  {"role":"user","content":[{"text":"%s"}]},
                  {"role":"assistant","content":[{"toolUse":{"toolUseId":"tooluse_1",
                    "name":"find_rooms","input":{"wing":"north"}}}]},
                  {"role":"user","content":[{"toolResult":{"toolUseId":"tooluse_1",
                    "content":[{"text":"Kestrel"}]}}]}],
                 "toolConfig":{"tools":[{"toolSpec":{"name":"find_rooms",
                   "inputSchema":{"json":{"type":"object","properties":{}}}}}]}}
                """
                    .formatted(QUESTION)));
    List<JsonNode> lines = gatewayLines(4);
    assertThat(lines)
        .extracting(line -> line.path("event").asString())
        .containsExactly("gateway_request", "gateway_answer", "gateway_request", "gateway_answer");
    assertThat(lines.get(1).path("tool_call_count").asInt()).isEqualTo(1);
    assertThat(lines.get(1).path("model").path("input_tokens").asInt()).isEqualTo(30);
    assertThat(opened(lines.get(1), "answer"))
        .isEqualTo(
            JSON.readTree(
                """
                {"role":"assistant","content":null,"tool_calls":[{"id":"tooluse_1",
                 "type":"function","function":{"name":"find_rooms",
                 "arguments":"{\\"wing\\":\\"north\\"}"}}]}\
                """));
    assertThat(lines.get(3).path("tool_call_count").asInt()).isZero();
  }

  static Stream<Arguments> refusedBeforeAnAnswer() {
    Answer unrecognized =
        Answer.refusal(
            403,
            "UnrecognizedClientException",
            "{\"message\":\"The security token included in the request is invalid.\"}");
    Answer denied =
        Answer.refusal(
            403,
            "AccessDeniedException",
            "{\"message\":\"User: arn:aws:iam::123456789012:user/gateway is not authorized to"
                + " perform: bedrock:InvokeModel\"}");
    Answer failing =
        Answer.refusal(
            500, "InternalServerException", "{\"message\":\"The walrus runner crashed\"}");
    Answer modelFailing =
        Answer.refusal(
            424, "ModelErrorException", "{\"message\":\"The walrus model failed to answer\"}");
    return Stream.of(false, true)
        .flatMap(stream ->
            Stream.of(
                arguments(
                    named(mode("refusing the catalogue's key", stream), stream),
                    "nova",
                    unrecognized,
                    "credentials_refused",
                    "security token"),
                arguments(
                    named(
                        mode("denying the catalogue's key the model, naming its account", stream),
                        stream),
                    "nova",
                    denied,
                    "credentials_refused",
                    "123456789012"),
                arguments(
                    named(mode("failing", stream), stream),
                    "nova",
                    failing,
                    "upstream_error",
                    "walrus"),
                arguments(
                    named(mode("its model failing", stream), stream),
                    "nova",
                    modelFailing,
                    "upstream_error",
                    "walrus"),
                arguments(
                    named(mode("not listening", stream), stream),
                    "nova-down",
                    null,
                    "upstream_error",
                    "")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusedBeforeAnAnswer")
  void givenBedrockFailingBeforeAnAnswer_whenAsked_then502InTheGatewaysWordsAndNoStream(
      boolean stream,
      String model,
      Answer failure,
      String code,
      String servicesWords,
      CapturedOutput log)
      throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    if (failure != null) {
      BEDROCK.answer(failure);
    }

    // Act
    HttpResponse<String> response = post(eric, body(model, stream, ""));

    // Assert: OpenAI's error object in the gateway's words, which name no account and no key
    assertThat(response.statusCode()).isEqualTo(502);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/json");
    JsonNode error = JSON.readTree(response.body()).path("error");
    assertThat(error.path("type").asString()).isEqualTo("server_error");
    assertThat(error.path("code").asString()).isEqualTo(code);
    if (!servicesWords.isEmpty()) {
      assertThat(response.body()).doesNotContain(servicesWords);
      assertThat(log.getAll()).doesNotContain(servicesWords);
    }
    assertThat(response.body()).doesNotContain(ACCESS_KEY_ID);
    assertThat(log.getAll()).doesNotContain(SECRET_ACCESS_KEY);
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("upstream_error");
    assertThat(line.path("status").asInt()).isEqualTo(502);
    assertThat(line.path("sealed").path("parts").has("answer")).isFalse();
  }

  static Stream<Arguments> rejectedWithTheServicesMessage() {
    String validation =
        "The model returned the following errors: temperature for the walrus clause is out of"
            + " range";
    String throttled = "Too many requests to the walrus model, please wait before trying again.";
    return Stream.of(false, true)
        .flatMap(stream ->
            Stream.of(
                arguments(
                    named(mode("refusing the request as invalid", stream), stream),
                    Answer.refusal(
                        400, "ValidationException", "{\"message\":\"" + validation + "\"}"),
                    400,
                    validation,
                    "HTTP 400 ValidationException"),
                arguments(
                    named(mode("throttling the account", stream), stream),
                    Answer.refusal(
                        429, "ThrottlingException", "{\"message\":\"" + throttled + "\"}"),
                    429,
                    throttled,
                    "HTTP 429 ThrottlingException")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rejectedWithTheServicesMessage")
  void givenBedrockRejectingTheRequest_whenAsked_thenItsStatusAndMessageAndTheLogHasTheStatusAlone(
      boolean stream,
      Answer rejection,
      int status,
      String servicesMessage,
      String logged,
      CapturedOutput log)
      throws Exception {
    // Arrange: the service's message can quote what was asked
    String eric = Tokens.forUser("eric", "password");
    BEDROCK.answer(rejection);

    // Act
    HttpResponse<String> response = post(eric, body("nova", stream, ""));

    // Assert: the caller, who sent the conversation, gets the message; the log keeps the status
    // and the error code alone
    assertThat(response.statusCode()).isEqualTo(status);
    JsonNode error = JSON.readTree(response.body()).path("error");
    assertThat(error.path("message").asString()).isEqualTo(servicesMessage);
    assertThat(log.getAll()).contains(logged).doesNotContain(servicesMessage);
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("upstream_error");
    assertThat(line.path("status").asInt()).isEqualTo(status);
    assertThat(line.path("sealed").path("parts").has("answer")).isFalse();
  }

  @ParameterizedTest(name = "streamed: {0}")
  @ValueSource(booleans = {false, true})
  void givenAModelThatRefusesTheSchema_whenAskedForIt_thenThatRefusalAndNoSecondRequest(
      boolean stream) throws Exception {
    // Arrange: Amazon Nova's refusal of structured output
    String eric = Tokens.forUser("eric", "password");
    String refused =
        "This model doesn't support the outputConfig.textFormat field. Remove"
            + " outputConfig.textFormat and try again.";
    BEDROCK.answer(
        Answer.refusal(400, "ValidationException", "{\"message\":\"" + refused + "\"}"),
        Answer.text("Kestrel is free."));
    String format =
        ",\"response_format\":{\"type\":\"json_schema\",\"json_schema\":{\"name\":\"room\","
            + "\"schema\":{\"type\":\"object\",\"properties\":{\"room\":{\"type\":\"string\"}}}}}";

    // Act
    HttpResponse<String> response = post(eric, body("nova", stream, format));

    // Assert: the caller asked for a schema, so the refusal is the answer: no words in its place
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("error").path("message").asString())
        .isEqualTo(refused);
    JsonNode line = answerLine();
    assertThat(line.path("status").asInt()).isEqualTo(400);
    assertThat(BEDROCK.requests()).hasSize(1);
    assertThat(
            JSON.readTree(BEDROCK.requests().getFirst().body())
                .at("/outputConfig/textFormat/type")
                .asString())
        .isEqualTo("json_schema");
  }

  @Test
  void givenTheCallerClosingAfterTheFirstChunk_whenStreamed_thenTheCallCancelledAndTheLineAborted()
      throws Exception {
    // Arrange: the first piece at once, then one every 300 ms, far more than the caller waits for
    String eric = Tokens.forUser("eric", "password");
    List<Frame> frames = new ArrayList<>(List.of(start(), delta(0, PIECES.getFirst())));
    for (int i = 0; i < 20; i++) {
      frames.add(delta(0, "and more ").after(Duration.ofMillis(300)));
    }
    frames.addAll(List.of(blockStop(0), messageStop("end_turn"), metadata(21, 7)));
    BEDROCK.answer(Answer.stream(frames));

    // Act: the caller reads the first piece and closes the stream
    String first =
        withClient(
            eric,
            client -> {
              try (StreamResponse<ChatCompletionChunk> stream =
                  client.chat().completions().createStreaming(question("nova"))) {
                return stream.stream()
                    .flatMap(chunk -> contents(List.of(chunk)).stream())
                    .findFirst()
                    .orElseThrow();
              }
            });

    // Assert: the call to Bedrock was given up, its connection closed long before its end
    assertThat(first).isEqualTo(PIECES.getFirst());
    ConverseStub.Request request = BEDROCK.requests().getFirst();
    await().atMost(Duration.ofSeconds(10)).until(() -> BEDROCK.abandoned().contains(request));
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("aborted");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    String delivered = opened(line, "answer").path("content").asString();
    assertThat(delivered).startsWith(PIECES.getFirst());
    assertThat(delivered.length())
        .isLessThan(PIECES.getFirst().length() + 5 * "and more ".length());
  }

  @Test
  void givenAPlainAnswerPastMaxAnswerBytes_whenCompleted_then502AnswerTooLargeAndTheLineCut()
      throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    BEDROCK.answer(Answer.text("w".repeat(MAX_ANSWER_BYTES)));

    // Act
    HttpResponse<String> response = post(eric, body("nova", false, ""));

    // Assert: none of it, and a line that holds no answer
    assertThat(response.statusCode()).isEqualTo(502);
    assertThat(JSON.readTree(response.body()).path("error").path("code").asString())
        .isEqualTo("answer_too_large");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("cut");
    assertThat(line.path("status").asInt()).isEqualTo(502);
    assertThat(line.path("sealed").path("parts").has("answer")).isFalse();
    assertThat(line.path("model").path("output_tokens").asInt()).isEqualTo(3);
  }

  @Test
  void givenAStreamPastMaxAnswerBytes_whenStreamed_thenCutTheCallGivenUpAndTheLineCut()
      throws Exception {
    // Arrange: four pieces of 1000 bytes fit the 4096 an answer may hold, the fifth does not;
    // Bedrock would go on
    String eric = Tokens.forUser("eric", "password");
    String piece = "w".repeat(1000);
    List<Frame> frames = new ArrayList<>(List.of(start()));
    for (int i = 0; i < 5; i++) frames.add(delta(0, piece));
    for (int i = 0; i < 10; i++) frames.add(delta(0, piece).after(Duration.ofMillis(300)));
    frames.addAll(List.of(blockStop(0), messageStop("end_turn"), metadata(21, 7)));
    BEDROCK.answer(Answer.stream(frames));
    List<String> received = new ArrayList<>();

    // Act
    SseException failed = streamedUntilItFails(eric, question("nova"), received);

    // Assert: the pieces that fit, then the error; the line holds them; Bedrock was not read
    // further
    assertThat(received).containsExactly(piece, piece, piece, piece);
    assertThat(failed.code()).hasValue("answer_too_large");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("cut");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    assertThat(opened(line, "answer")).isEqualTo(message(piece.repeat(4)));
    ConverseStub.Request request = BEDROCK.requests().getFirst();
    await().atMost(Duration.ofSeconds(10)).until(() -> BEDROCK.abandoned().contains(request));
  }

  @Test
  void givenNoAnswerWithinTheReadTimeout_whenCompleted_then504AndTheLineTimeout() throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    BEDROCK.answer(Answer.text(ANSWER).after(READ_TIMEOUT.plusSeconds(2)));

    // Act
    HttpResponse<String> response = post(eric, body("nova", false, ""));

    // Assert
    assertThat(response.statusCode()).isEqualTo(504);
    assertThat(JSON.readTree(response.body()).path("error").path("code").asString())
        .isEqualTo("timeout");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("timeout");
    assertThat(line.path("status").asInt()).isEqualTo(504);
    assertThat(line.path("duration_ms").asLong())
        .isGreaterThanOrEqualTo(READ_TIMEOUT.toMillis())
        .isLessThan(MAX_DURATION.toMillis());
  }

  @Test
  void givenAStreamSilentBeforeItsHeaders_whenStreamed_then504AndNoStream() throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    BEDROCK.answer(Answer.stream(answered()).after(READ_TIMEOUT.plusSeconds(2)));

    // Act
    HttpResponse<String> response = post(eric, body("nova", true, ""));

    // Assert: no stream was opened, and the call was given up, its connection closed
    assertThat(response.statusCode()).isEqualTo(504);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/json");
    assertThat(JSON.readTree(response.body()).path("error").path("code").asString())
        .isEqualTo("timeout");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("timeout");
    assertThat(line.path("status").asInt()).isEqualTo(504);
    ConverseStub.Request request = BEDROCK.requests().getFirst();
    await().atMost(Duration.ofSeconds(10)).until(() -> BEDROCK.abandoned().contains(request));
  }

  static Stream<Arguments> streamsTooSlow() {
    List<Frame> silent =
        List.of(
            start(),
            delta(0, PIECES.getFirst()),
            delta(0, PIECES.get(1)).after(READ_TIMEOUT.plusSeconds(2)),
            blockStop(0),
            messageStop("end_turn"),
            metadata(21, 7));
    List<Frame> slow = new ArrayList<>(List.of(start(), delta(0, PIECES.getFirst())));
    // Never silent for the read timeout, and on for twice the exchange's maximum duration
    for (int i = 0; i < MAX_DURATION.multipliedBy(2).toMillis() / 400; i++) {
      slow.add(delta(0, "and more ").after(Duration.ofMillis(400)));
    }
    slow.addAll(List.of(blockStop(0), messageStop("end_turn"), metadata(21, 7)));
    return Stream.of(
        arguments(
            named("silent past the read timeout", Answer.stream(silent)),
            READ_TIMEOUT,
            MAX_DURATION),
        arguments(
            named("slower than the exchange's maximum duration", Answer.stream(slow)),
            MAX_DURATION,
            MAX_DURATION.multipliedBy(2)));
  }

  @ParameterizedTest
  @MethodSource("streamsTooSlow")
  void givenAStreamTooSlow_whenStreamed_thenAnErrorChunkTimeoutTheCallGivenUpAndTheLineTimeout(
      Answer tooSlow, Duration atLeast, Duration below) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    BEDROCK.answer(tooSlow);
    List<String> received = new ArrayList<>();

    // Act
    SseException failed = streamedUntilItFails(eric, question("nova"), received);

    // Assert: what came, then the gateway's error as the stream's last chunk
    assertThat(received.getFirst()).isEqualTo(PIECES.getFirst());
    assertThat(failed.type()).hasValue("server_error");
    assertThat(failed.code()).hasValue("timeout");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("timeout");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    assertThat(line.path("duration_ms").asLong())
        .isGreaterThanOrEqualTo(atLeast.toMillis())
        .isLessThan(below.toMillis());
    assertThat(opened(line, "answer").path("content").asString())
        .isEqualTo(String.join("", received));
    ConverseStub.Request request = BEDROCK.requests().getFirst();
    await().atMost(Duration.ofSeconds(10)).until(() -> BEDROCK.abandoned().contains(request));
  }

  /**
   * The SDK's client reads a connection dropped mid-stream as the stream's end, as it reads a
   * stream ended early: neither had its message stop, which the route alone tells apart from a
   * whole answer.
   */
  static Stream<Arguments> streamsUnfinished() {
    List<Frame> pieces = List.of(start(), delta(0, PIECES.get(0)), delta(0, PIECES.get(1)));
    return Stream.of(
        arguments(named("its connection broken off mid-stream", Answer.stream(pieces).brokenOff())),
        arguments(named("ended before its message stopped", Answer.stream(pieces))));
  }

  @ParameterizedTest
  @MethodSource("streamsUnfinished")
  void givenAStreamUnfinished_whenStreamed_thenAnErrorChunkAndTheLineUpstreamError(
      Answer unfinished, CapturedOutput log) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    BEDROCK.answer(unfinished);
    List<String> received = new ArrayList<>();

    // Act
    SseException failed = streamedUntilItFails(eric, question("nova"), received);

    // Assert: what came, then the gateway's error, and the line holds what came
    assertThat(received).containsExactly(PIECES.get(0), PIECES.get(1));
    assertThat(failed.type()).hasValue("server_error");
    assertThat(failed.code()).hasValue("upstream_error");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("upstream_error");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    assertThat(opened(line, "answer")).isEqualTo(message(PIECES.get(0) + PIECES.get(1)));
    assertThat(log.getAll())
        .contains("gateway model nova: its stream ended before its message stopped");
  }

  @Test
  void givenAnExceptionInTheStream_whenStreamed_thenAnErrorChunkAndTheLineUpstreamError(
      CapturedOutput log) throws Exception {
    // Arrange: the service ends the stream with its exception, in its own words
    String eric = Tokens.forUser("eric", "password");
    String said = "The walrus model failed in the middle of its answer";
    BEDROCK.answer(
        Answer.stream(
            start(),
            delta(0, PIECES.getFirst()),
            Frame.exception("modelStreamErrorException", "{\"message\":\"" + said + "\"}")));
    List<String> received = new ArrayList<>();

    // Act
    SseException failed = streamedUntilItFails(eric, question("nova"), received);

    // Assert
    assertThat(received).containsExactly(PIECES.getFirst());
    assertThat(failed.type()).hasValue("server_error");
    assertThat(failed.code()).hasValue("upstream_error");
    assertThat(failed.getMessage()).doesNotContain(said);
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("upstream_error");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    assertThat(opened(line, "answer")).isEqualTo(message(PIECES.getFirst()));
    assertThat(log.getAll()).contains("gateway model nova").doesNotContain(said);
  }

  /**
   * SigV4 with the catalogue's access key for the model's Region, which no caller holds; neither
   * the caller's token nor any header of the caller's.
   */
  private static void assertSignedByTheCatalogueAlone(ConverseStub.Request sent, String token) {
    assertThat(sent.headers().get("authorization"))
        .startsWith("AWS4-HMAC-SHA256 Credential=" + ACCESS_KEY_ID + "/")
        .contains("/us-east-1/bedrock/aws4_request");
    assertThat(sent.headers().keySet())
        .doesNotContain(CALLERS_HEADER.toLowerCase(), "aisolate-on-behalf-of");
    assertThat(sent.headers().toString()).doesNotContain(token, SECRET_ACCESS_KEY, "Bearer");
    assertThat(sent.body()).doesNotContain(token);
  }

  /** A whole stream of {@link #PIECES}, as ConverseStream writes one, counts 21 and 7. */
  private static List<Frame> answered() {
    List<Frame> frames = new ArrayList<>();
    frames.add(start());
    PIECES.forEach(piece -> frames.add(delta(0, piece)));
    frames.addAll(List.of(blockStop(0), messageStop("end_turn"), metadata(21, 7)));
    return frames;
  }

  private static Frame start() {
    return Frame.event("messageStart", "{\"p\":\"abcdefghijkl\",\"role\":\"assistant\"}");
  }

  /** A text delta, with the padding the service puts in its events. */
  private static Frame delta(int block, String text) {
    ObjectNode payload = JSON.createObjectNode().put("contentBlockIndex", block);
    payload.putObject("delta").put("text", text);
    payload.put("p", "abcdefghijklmnopqrstu");
    return Frame.event("contentBlockDelta", JSON.writeValueAsString(payload));
  }

  private static Frame blockStop(int block) {
    return Frame.event("contentBlockStop", "{\"contentBlockIndex\":" + block + "}");
  }

  private static Frame messageStop(String reason) {
    return Frame.event("messageStop", "{\"stopReason\":\"" + reason + "\"}");
  }

  private static Frame metadata(int input, int output) {
    return Frame.event(
        "metadata",
        "{\"usage\":{\"inputTokens\":%d,\"outputTokens\":%d,\"totalTokens\":%d},\"metrics\":{\"latencyMs\":120}}"
            .formatted(input, output, input + output));
  }

  private static String mode(String row, boolean stream) {
    return row + (stream ? ", streamed" : ", plain");
  }

  private static JsonNode message(String content) {
    return JSON.createObjectNode().put("role", "assistant").put("content", content);
  }

  private static List<String> contents(List<ChatCompletionChunk> chunks) {
    return chunks.stream()
        .flatMap(chunk -> chunk.choices().stream())
        .flatMap(choice -> choice.delta().content().stream())
        .filter(text -> !text.isEmpty())
        .toList();
  }

  /** The answer line of the one request the test made. */
  private static JsonNode answerLine() {
    List<JsonNode> lines = gatewayLines(2);
    assertThat(lines.get(1).path("event").asString()).isEqualTo("gateway_answer");
    return lines.get(1);
  }

  /** The gateway's lines the backend took, once there are {@code count}, in order. */
  private static List<JsonNode> gatewayLines(int count) {
    await().atMost(Duration.ofSeconds(30)).until(() -> gatewayLinesNow().size() >= count);
    List<JsonNode> lines = gatewayLinesNow();
    assertThat(lines).hasSize(count);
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

  /** A request's body, its bytes the test's own, with {@code more} fields after the stream. */
  private static String body(String model, boolean stream, String more) {
    return "{\"model\":\"%s\",\"messages\":[{\"role\":\"user\",\"content\":\"%s\"}],\"stream\":%s%s}"
        .formatted(model, QUESTION, stream, more);
  }

  private ChatCompletion completed(String token, ChatCompletionCreateParams params) {
    return withClient(token, client -> client.chat().completions().create(params));
  }

  /** Every chunk of the stream, read to its end by OpenAI's client. */
  private List<ChatCompletionChunk> streamed(String token, ChatCompletionCreateParams params) {
    return withClient(
        token,
        client -> {
          try (StreamResponse<ChatCompletionChunk> stream =
              client.chat().completions().createStreaming(params)) {
            return stream.stream().toList();
          }
        });
  }

  /**
   * Reads the stream with OpenAI's client until the error chunk it ends with, which the client
   * throws; each piece of text received before it goes into {@code received}.
   */
  private SseException streamedUntilItFails(
      String token, ChatCompletionCreateParams params, List<String> received) {
    return withClient(
        token,
        client ->
            catchThrowableOfType(
                SseException.class,
                () -> {
                  try (StreamResponse<ChatCompletionChunk> stream =
                      client.chat().completions().createStreaming(params)) {
                    stream.stream().forEach(chunk -> received.addAll(contents(List.of(chunk))));
                  }
                }));
  }

  /**
   * OpenAI's own client, as a caller sets it up: the gateway's base URL, the token as its key, and
   * a header of the caller's own.
   */
  private <T> T withClient(String token, Function<OpenAIClient, T> call) {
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
            Map.of(CALLERS_HEADER, "the walrus clause"),
            ObservationRegistry.NOOP,
            null,
            List.of());
    try {
      return call.apply(client);
    } finally {
      client.close();
    }
  }

  /** A completion whose bytes the test chooses, read raw, with the person's token. */
  private HttpResponse<String> post(String token, String body) {
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(URI.create(baseUrl() + "/chat/completions")), token)
            .header("Content-Type", "application/json")
            .header(CALLERS_HEADER, "the walrus clause")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build());
  }

  private String baseUrl() {
    return "http://localhost:"
        + port
        + "/v1/spaces/hr-acme/airlocks/bedrock-models/versions/v1/openai/v1";
  }

  /** A Bedrock runtime URL as the catalogue holds one, its host naming its Region. */
  private static String endpoint(int port) {
    return "http://bedrock-runtime.us-east-1.amazonaws.test:" + port;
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
      Path pod = Files.createTempDirectory("gateway-bedrock-pod");
      Files.writeString(pod.resolve("token"), "the-ingest-token\n");
      return pod;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
