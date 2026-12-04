package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.support.ConverseStub;
import com.reportix.aisolate.airlock.support.ConverseStub.Answer;
import com.reportix.aisolate.airlock.support.Observations;
import com.reportix.aisolate.sdk.Llm;
import com.reportix.aisolate.sdk.LlmException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.observation.ChatModelMeterObservationHandler;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class BedrockLlmTest {

  static final String MODEL = "eu.anthropic.claude-haiku-5-5";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** What a refusal's body holds in every error test: it can quote the conversation. */
  private static final String SENTINEL = "ROW-SECRET-7731";

  private static final String BODY = "{\"message\":\"" + SENTINEL + "\"}";

  private static final String CREDENTIALS =
      MODEL
          + " (model claude): the credentials were refused; set them again on the model in"
          + " AIsolate";

  private static final String ACCESS =
      MODEL
          + " (model claude): access was denied; the credentials may not invoke it, or the account"
          + " lacks the model";

  /** Objects inside objects and arrays, spaced; one already allows more properties. */
  private static final String SCHEMA =
      """
      {"type": "object",
       "properties": {"text": {"type": "string"},
                      "cell": {"type": "object", "properties": {"row": {"type": "string"}}},
                      "figures": {"type": "array",
                                  "items": {"type": "object", "additionalProperties": true,
                                            "properties": {"id": {"type": "string"}}}}},
       "required": ["text"]}\
      """;

  private static final String TOOL_USE =
      """
      {"output":{"message":{"role":"assistant","content":[{"toolUse":{"toolUseId":"tooluse_kXt2",
        "name":"read_records","input":{"who":"elena"}}}]}},
       "stopReason":"tool_use","usage":{"inputTokens":20,"outputTokens":5,"totalTokens":25}}\
      """;

  private final ConverseStub stub = ConverseStub.start();

  @AfterEach
  void stop() {
    stub.close();
  }

  /** The LLM claude on {@code url}, as the pod's catalogue gives it. */
  static LlmCatalog.Entry entry(String url) {
    return new LlmCatalog.Entry(
        "claude",
        "bedrock",
        url,
        MODEL,
        null,
        "AKIDEXAMPLE",
        "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
        "eu-central-1");
  }

  static AwsCredentialsProvider credentials(LlmCatalog.Entry entry) {
    return StaticCredentialsProvider.create(
        AwsBasicCredentials.create(entry.accessKeyId(), entry.secretAccessKey()));
  }

  @Test
  void givenAQuestion_whenAsked_thenOneConverseRequestSignedForTheUrlsRegion() {
    // Arrange
    stub.answer(Answer.text("Hello."));

    // Act
    String answer = llm(ObservationRegistry.NOOP).chat("Say hello.");

    // Assert: no temperature, as for openai: the grounding checks make answers reliable
    assertThat(stub.requests())
        .singleElement()
        .satisfies(request -> {
          assertThat(request.method()).isEqualTo("POST");
          assertThat(request.rawPath()).isEqualTo("/model/" + MODEL + "/converse");
          assertThat(request.headers().get("authorization"))
              .matches(
                  "AWS4-HMAC-SHA256"
                      + " Credential=AKIDEXAMPLE/\\d{8}/eu-central-1/bedrock/aws4_request, .*");
          assertThat(JSON.readTree(request.body()).path("inferenceConfig").has("temperature"))
              .isFalse();
        });
    assertThat(answer).isEqualTo("Hello.");
  }

  @Test
  void givenATool_whenTheModelCallsIt_thenTheResultGoesBackAsAToolResultBlock() {
    // Arrange: as the agent loop asks, the model asking for read_records once, then answering
    stub.answer(Answer.ok(TOOL_USE), Answer.text("Twelve days."));
    ChatClient client =
        ChatClient.builder(
                llm(ObservationRegistry.NOOP).chatModel(),
                ObservationRegistry.NOOP,
                null,
                null,
                ToolCallingAdvisor.builder()
                    .toolCallingManager(ToolCallingManager.builder().build()))
            .build();

    // Act
    ChatResponse reply =
        client
            .prompt()
            .messages(new UserMessage("How many holidays has Elena left?"))
            .tools(readRecords())
            .call()
            .chatResponse();

    // Assert: the tool offered, then the call and its result tied by the answer's id
    assertThat(stub.requests()).hasSize(2);
    JsonNode tool = sent(0).path("toolConfig").path("tools").get(0).path("toolSpec");
    assertThat(tool.path("name").asString()).isEqualTo("read_records");
    JsonNode messages = sent(1).path("messages");
    JsonNode call = messages.get(1).path("content").get(0).path("toolUse");
    assertThat(call.path("toolUseId").asString()).isEqualTo("tooluse_kXt2");
    JsonNode result = messages.get(2).path("content").get(0).path("toolResult");
    assertThat(messages.get(2).path("role").asString()).isEqualTo("user");
    assertThat(result.path("toolUseId").asString()).isEqualTo("tooluse_kXt2");
    assertThat(result.path("content").get(0).path("text").asString()).contains("12 days");
    assertThat(reply.getResult().getOutput().getText()).isEqualTo("Twelve days.");
  }

  @Test
  void givenTheAnswerFormat_whenAskedInFormat_thenTheSchemaClosedOnEveryObject() {
    // Arrange: what the agent loop's askInFormat asks
    stub.answer(Answer.text("{}"));
    ChatModel model = llm(ObservationRegistry.NOOP).chatModel();

    // Act
    model.call(inFormat(model));

    // Assert: Claude accepts a schema only when no object of it admits other properties
    String schema =
        sent(0)
            .path("outputConfig")
            .path("textFormat")
            .path("structure")
            .path("jsonSchema")
            .path("schema")
            .asString();
    assertThat(schema)
        .isEqualTo(BedrockClient.closedSchema(SCHEMA))
        .isEqualTo(
            "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"},"
                + "\"cell\":{\"type\":\"object\",\"properties\":{\"row\":{\"type\":\"string\"}},"
                + "\"additionalProperties\":false},"
                + "\"figures\":{\"type\":\"array\",\"items\":{\"type\":\"object\","
                + "\"properties\":{\"id\":{\"type\":\"string\"}},\"additionalProperties\":false}}},"
                + "\"required\":[\"text\"],\"additionalProperties\":false}");
  }

  @Test
  void givenAModelRefusingOutputConfig_whenAskedInFormat_thenAskedAgainWithoutAndNeverAgain() {
    // Arrange: Amazon Nova's refusal, then two answers in words
    stub.answer(
        Answer.refusal(
            400,
            "ValidationException",
            "{\"message\":\"This model doesn't support the outputConfig field\"}"),
        Answer.text("Twelve days, in words."),
        Answer.text("Three months, in words."));
    ChatModel model = llm(ObservationRegistry.NOOP).chatModel();

    // Act
    String reply = model.call(inFormat(model)).getResult().getOutput().getText();
    model.call(inFormat(model));

    // Assert: the loop then asks for the format in words alone
    assertThat(stub.requests()).hasSize(3);
    assertThat(sent(0).has("outputConfig")).isTrue();
    assertThat(sent(1).has("outputConfig")).isFalse();
    assertThat(sent(2).has("outputConfig")).isFalse();
    assertThat(reply).isEqualTo("Twelve days, in words.");
  }

  static Stream<Arguments> givenBedrocksRefusal_whenAsked_thenItsSentenceOrItsKind() {
    return Stream.of(
        // A Region the account has not enabled answers as a wrong key does
        refusal(403, "UnrecognizedClientException", LlmException.class, CREDENTIALS),
        refusal(403, "InvalidSignatureException", LlmException.class, CREDENTIALS),
        refusal(403, "SignatureDoesNotMatch", LlmException.class, CREDENTIALS),
        refusal(400, "IncompleteSignatureException", LlmException.class, CREDENTIALS),
        refusal(403, "MissingAuthenticationTokenException", LlmException.class, CREDENTIALS),
        // The code in the body's __type, where no x-amzn-ErrorType header names it
        inBody(403, "InvalidClientTokenId", LlmException.class, CREDENTIALS),
        inBody(403, "ExpiredTokenException", LlmException.class, CREDENTIALS),
        // Valid credentials, a model the account lacks
        refusal(403, "AccessDeniedException", LlmException.class, ACCESS),
        refusal(
            429, "ThrottlingException", TransientAiException.class, "HTTP 429 ThrottlingException"),
        refusal(
            400,
            "ServiceQuotaExceededException",
            TransientAiException.class,
            "HTTP 400 ServiceQuotaExceededException"),
        refusal(
            429,
            "ModelNotReadyException",
            TransientAiException.class,
            "HTTP 429 ModelNotReadyException"),
        inBody(
            408,
            "ModelTimeoutException",
            TransientAiException.class,
            "HTTP 408 ModelTimeoutException"),
        refusal(
            424, "ModelErrorException", TransientAiException.class, "HTTP 424 ModelErrorException"),
        refusal(
            503,
            "ServiceUnavailableException",
            TransientAiException.class,
            "HTTP 503 ServiceUnavailableException"),
        refusal(
            500,
            "InternalServerException",
            TransientAiException.class,
            "HTTP 500 InternalServerException"),
        // A gateway's answer, with no AWS code at all
        arguments(
            named("502 without a code", new Answer(502, Map.of(), BODY, Duration.ZERO)),
            TransientAiException.class,
            "HTTP 502"),
        refusal(
            400,
            "ValidationException",
            NonTransientAiException.class,
            "HTTP 400 ValidationException"),
        // Names outputConfig, on a request that carried none: not the format's fallback
        arguments(
            named(
                "400 ValidationException naming outputConfig, none sent",
                Answer.refusal(
                    400, "ValidationException", "{\"message\":\"outputConfig " + SENTINEL + "\"}")),
            NonTransientAiException.class,
            "HTTP 400 ValidationException"),
        refusal(
            404,
            "ResourceNotFoundException",
            NonTransientAiException.class,
            "HTTP 404 ResourceNotFoundException"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  @ExtendWith(OutputCaptureExtension.class)
  void givenBedrocksRefusal_whenAsked_thenItsSentenceOrItsKind(
      Answer refusal,
      Class<? extends RuntimeException> kind,
      String message,
      CapturedOutput output) {
    // Arrange
    stub.answer(refusal);
    List<Observation.Context> spans = new CopyOnWriteArrayList<>();
    Llm llm = llm(Observations.recording(spans));

    // Act
    Throwable thrown = catchThrowable(() -> llm.chat("How many holidays has Elena left?"));

    // Assert: one request, no retry; the exception, the model's span and the log never quote the
    // body
    assertThat(thrown).isExactlyInstanceOf(kind).hasMessage(message);
    assertThat(printed(thrown)).doesNotContain(SENTINEL);
    assertThat(output).doesNotContain(SENTINEL);
    assertThat(spans)
        .map(Observation.Context::getError)
        .filteredOn(Objects::nonNull)
        .isNotEmpty()
        .allSatisfy(error -> assertThat(printed(error)).doesNotContain(SENTINEL));
    assertThat(stub.requests()).hasSize(1);
  }

  @Test
  void givenAModelSlowerThanTheReadTimeout_whenAsked_thenTransientWithinTheTimeout() {
    // Arrange
    stub.answer(new Answer(200, Map.of(), "{}", Duration.ofSeconds(2)));
    Llm llm = llm(ObservationRegistry.NOOP, Duration.ofMillis(300));
    long started = System.nanoTime();

    // Act
    Throwable thrown = catchThrowable(() -> llm.chat("How many holidays has Elena left?"));

    // Assert: the exchange's budget, not the client, decides how long a model may take
    Duration took = Duration.ofNanos(System.nanoTime() - started);
    assertThat(thrown).isExactlyInstanceOf(TransientAiException.class);
    assertThat(took).isLessThan(Duration.ofMillis(1500));
    assertThat(stub.requests()).hasSize(1);
  }

  @Test
  void givenReasoningBesideTheText_whenAnswered_thenOnlyTheTextRemains() {
    // Arrange
    stub.answer(
        Answer.ok(
            """
            {"output":{"message":{"role":"assistant","content":[
              {"reasoningContent":{"reasoningText":{"text":"thinking"}}},{"text":"Hello."}]}},
             "stopReason":"end_turn","usage":{"inputTokens":12,"outputTokens":30,"totalTokens":42}}\
            """));

    // Act
    ChatResponse reply = llm(ObservationRegistry.NOOP).chatModel().call(new Prompt("Say hello."));

    // Assert: the text, the stop reason and the tokens stay
    AssistantMessage said = reply.getResult().getOutput();
    assertThat(said.getParts()).noneMatch(ReasoningPart.class::isInstance).hasSize(1);
    assertThat(said.getText()).isEqualTo("Hello.");
    assertThat(reply.getResult().getMetadata().getFinishReason()).isEqualTo("end_turn");
    assertThat(reply.getMetadata().getUsage().getTotalTokens()).isEqualTo(42);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " \n")
  void givenAnEmptyAssistantMessage_whenSent_thenItIsLeftOut(String said) {
    // Arrange: an empty model reply, then the nudge towards the tools; Converse refuses the empty
    stub.answer(Answer.text("Let me look that up."));
    Prompt conversation =
        new Prompt(
            List.of(
                new SystemMessage("You answer from the tools."),
                new UserMessage("How many holidays has Elena left?"),
                new AssistantMessage(said),
                new UserMessage("Use the tools to answer.")));

    // Act
    llm(ObservationRegistry.NOOP).chatModel().call(conversation);

    // Assert: two user messages in a row, which Converse accepts
    JsonNode messages = sent(0).path("messages");
    assertThat(messages.valueStream().map(message -> message.path("role").asString()))
        .containsExactly("user", "user");
    assertThat(messages.get(1).path("content").get(0).path("text").asString())
        .isEqualTo("Use the tools to answer.");
  }

  static Stream<Arguments> givenAnyModel_whenAskedToEmbed_thenCannotEmbedAndNothingSent() {
    return Stream.of(
        arguments(named("one text", (Consumer<Llm>) llm -> llm.embed("salary"))),
        arguments(named("a list", (Consumer<Llm>) llm -> llm.embed(List.of("salary", "bonus")))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenAnyModel_whenAskedToEmbed_thenCannotEmbedAndNothingSent(Consumer<Llm> embed) {
    // Arrange
    Llm llm = llm(ObservationRegistry.NOOP);

    // Act
    Throwable thrown = catchThrowable(() -> embed.accept(llm));

    // Assert
    assertThat(thrown)
        .isExactlyInstanceOf(LlmException.class)
        .hasMessage(
            MODEL
                + " (model claude) cannot embed: name an embedding model such as nomic in"
                + " aisolate.llm(...)");
    assertThat(stub.requests()).isEmpty();
  }

  @Test
  void givenAChat_whenObserved_thenTheSpanNamesTheLlmAndTheMeterCountsTheTokens() {
    // Arrange: the pod's registry carries Spring AI's token meter
    stub.answer(Answer.text("Hello."));
    List<Observation.Context> spans = new CopyOnWriteArrayList<>();
    ObservationRegistry observations = Observations.recording(spans);
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    observations
        .observationConfig()
        .observationHandler(new ChatModelMeterObservationHandler(meters));

    // Act
    llm(observations).chat("Say hello.");

    // Assert: the system is Spring AI's name for Bedrock, which the Python runtime uses too
    assertThat(spans)
        .filteredOn(context -> ("chat " + MODEL).equals(context.getContextualName()))
        .singleElement()
        .satisfies(context -> {
          assertThat(context.getHighCardinalityKeyValue("aisolate.llm").getValue())
              .isEqualTo("claude");
          assertThat(context.getLowCardinalityKeyValue("gen_ai.request.model").getValue())
              .isEqualTo(MODEL);
        });
    assertThat(
            meters
                .get("gen_ai.client.token.usage")
                .tag("gen_ai.system", "bedrock_converse")
                .tag("gen_ai.token.type", "total")
                .counter()
                .count())
        .isEqualTo(15);
  }

  private BedrockLlm llm(ObservationRegistry observations) {
    return llm(observations, Duration.ofSeconds(10));
  }

  private BedrockLlm llm(ObservationRegistry observations, Duration readTimeout) {
    LlmCatalog.Entry entry = entry(stub.url());
    return new BedrockLlm(entry, credentials(entry), observations, readTimeout);
  }

  /** The body of the stub's {@code i}th request. */
  private JsonNode sent(int i) {
    return JSON.readTree(stub.requests().get(i).body());
  }

  /** The format request, as the agent loop's askInFormat makes it. */
  private static Prompt inFormat(ChatModel model) {
    return new Prompt(
        List.of(new UserMessage("Answer in the format.")),
        ((StructuredOutputChatOptions) model.getOptions()).mutate().outputSchema(SCHEMA).build());
  }

  /** A refusal named by its status and code, the code in the x-amzn-ErrorType header. */
  private static Arguments refusal(
      int status, String code, Class<? extends RuntimeException> kind, String message) {
    return arguments(named(status + " " + code, Answer.refusal(status, code, BODY)), kind, message);
  }

  private static Arguments inBody(
      int status, String code, Class<? extends RuntimeException> kind, String message) {
    String body =
        "{\"__type\":\"com.amazon.coral.service#" + code + "\",\"message\":\"" + SENTINEL + "\"}";
    return arguments(
        named(
            status + " " + code + " in __type", new Answer(status, Map.of(), body, Duration.ZERO)),
        kind,
        message);
  }

  /**
   * Everything a log or a span's exception event would print of {@code thrown}, causes included.
   */
  private static String printed(Throwable thrown) {
    StringWriter out = new StringWriter();
    thrown.printStackTrace(new PrintWriter(out));
    return out.toString();
  }

  private static ToolCallback readRecords() {
    return new ToolCallback() {
      @Override
      public ToolDefinition getToolDefinition() {
        return ToolDefinition.builder()
            .name("read_records")
            .description("Reads an employee's HR records")
            .inputSchema(
                "{\"type\":\"object\",\"properties\":{\"who\":{\"type\":\"string\"}},"
                    + "\"required\":[\"who\"]}")
            .build();
      }

      @Override
      public String call(String input) {
        return "12 days";
      }
    };
  }
}
