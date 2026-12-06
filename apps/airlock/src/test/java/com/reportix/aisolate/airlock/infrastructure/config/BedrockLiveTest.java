package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.AgentLoopService;
import com.reportix.aisolate.airlock.domain.chat.ChatEvent;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeAIsolateManager;
import com.reportix.aisolate.airlock.support.FakeHandlerCatalog;
import com.reportix.aisolate.airlock.support.FakeLenders;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.Observations;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.model.tool.ToolCallLimitBehavior;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Amazon Bedrock itself rather than a stub: what an airlock asks of its model, for each Region and
 * model the tester names. Opt-in and never in CI, since it spends the tester's AWS account (cents):
 * {@code AISOLATE_BEDROCK_LIVE} holds comma-separated {@code <region>=<model id>} pairs, such as
 * {@code eu-central-1=eu.amazon.nova-micro-v1:0}, and {@code AWS_PROFILE} names the profile whose
 * keys sign the requests ({@code default} without it).
 *
 * <p>Each case prints {@code bedrock-live java <region> <model> <case> passed}, or {@code failed:}
 * and why: a refusal as Bedrock answered it, its code and its message, which the client itself
 * never keeps. The conversation is this test's own, and the line stays on the tester's machine. The
 * documentation records these lines; nothing here retries a case.
 */
@EnabledIfEnvironmentVariable(named = "AISOLATE_BEDROCK_LIVE", matches = ".+")
class BedrockLiveTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The pod's model read timeout, by default. */
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(90);

  private static final String TOOL = "read_my_records";

  /** The arguments the tool server declares for it: the entity whose records to read. */
  private static final String TOOL_SCHEMA =
      "{\"type\":\"object\",\"properties\":{\"entity\":{\"type\":\"string\"}},"
          + "\"required\":[\"entity\"]}";

  private static final String SALARY_QUESTION =
      "What is my gross salary? Read my records with the read_my_records tool.";

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  /** The model's spans: a refusal's exception keeps Bedrock's code and message. */
  private final List<Observation.Context> spans = new CopyOnWriteArrayList<>();

  static Stream<Arguments> pairs() {
    return Arrays.stream(System.getenv("AISOLATE_BEDROCK_LIVE").split(","))
        .map(String::strip)
        .filter(pair -> !pair.isEmpty())
        .map(pair -> {
          String[] named = pair.split("=", 2);
          if (named.length != 2 || named[0].isBlank() || named[1].isBlank()) {
            throw new IllegalArgumentException(
                "AISOLATE_BEDROCK_LIVE: " + pair + " is not <region>=<model id>");
          }
          return arguments(named[0].strip(), named[1].strip());
        });
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("pairs")
  void givenABedrockModel_whenAHandlerChats_thenTheAnswerIsNotBlank(String region, String model) {
    // Arrange
    BedrockLlm llm = llm(region, model);
    AtomicReference<String> said = new AtomicReference<>();

    // Act
    Throwable thrown = catchThrowable(() -> said.set(llm.chat("Say hello in one word.")));

    // Assert
    String problem =
        thrown != null
            ? refused(thrown)
            : StringUtils.hasText(said.get()) ? null : "the answer was blank";
    assertThat(verdict(region, model, "plain", null, problem)).isNull();
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("pairs")
  void givenTheToolReadMyRecords_whenTheLoopsModelIsAsked_thenItCallsItOnceAndAnswersInText(
      String region, String model) {
    // Arrange: as the agent loop's client asks, three tool calls at most
    AtomicInteger calls = new AtomicInteger();
    ChatClient client =
        ChatClient.builder(
                llm(region, model).chatModel(),
                ObservationRegistry.NOOP,
                null,
                null,
                ToolCallingAdvisor.builder()
                    .toolCallingManager(
                        ToolCallingManager.builder()
                            .maxTotalToolCalls(3)
                            .onLimitExceeded(ToolCallLimitBehavior.THROW)
                            .build()))
            .build();
    AtomicReference<ChatResponse> reply = new AtomicReference<>();

    // Act
    Throwable thrown =
        catchThrowable(() ->
            reply.set(
                client
                    .prompt()
                    .messages(new UserMessage(SALARY_QUESTION))
                    .tools(readMyRecords(calls))
                    .call()
                    .chatResponse()));

    // Assert
    String problem;
    if (thrown != null) {
      problem = refused(thrown);
    } else if (calls.get() != 1) {
      problem = TOOL + " was called " + calls.get() + " times";
    } else {
      problem = StringUtils.hasText(text(reply.get())) ? null : "no text after the tool's result";
    }
    assertThat(verdict(region, model, "tools", null, problem)).isNull();
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("pairs")
  void givenTheAnswerFormat_whenTheFormatRequestIsSent_thenJsonWithTextOrAskedAgainInWords(
      String region, String model) {
    // Arrange: the platform's sentences, a question and its draft, as the loop asks for the format
    Map<String, String> prompts = prompts();
    ChatModel chat = llm(region, model).chatModel();
    Prompt request =
        new Prompt(
            List.of(
                new SystemMessage(
                    prompts.get("PLATFORM_PREAMBLE")
                        + "\n\nYou answer HR questions.\n\n"
                        + prompts.get("ANSWER_FORMAT_INSTRUCTION")),
                new UserMessage("How many days of paid leave does a new employee get?"),
                new AssistantMessage("Twenty-five days a year."),
                new UserMessage(prompts.get("ANSWER_IN_FORMAT"))),
            ((StructuredOutputChatOptions) chat.getOptions())
                .mutate()
                .outputSchema(prompts.get("ANSWER_FORMAT_SCHEMA"))
                .build());
    AtomicReference<ChatResponse> reply = new AtomicReference<>();

    // Act
    Throwable thrown = catchThrowable(() -> reply.set(chat.call(request)));

    // Assert: the schema, or its refusal and the same request in words
    String path = schemaRefused() ? "words" : "schema";
    String problem;
    if (thrown != null) {
      problem = refused(thrown);
    } else if ("schema".equals(path)) {
      problem = notJsonWithText(text(reply.get()));
    } else {
      problem = StringUtils.hasText(text(reply.get())) ? null : "the answer in words was blank";
    }
    assertThat(verdict(region, model, "format", path, problem)).isNull();
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("pairs")
  void givenTheHrAirlockOnBedrock_whenAnExchangeRuns_thenItEndsInDoneAndItsAuditNamesBedrock(
      String region, String model) {
    // Arrange: hr-acme/acme-hr, its one tool on a fake tool server, no handlers
    FakeToolClient tools =
        new FakeToolClient().tool(TOOL, TOOL_SCHEMA, args -> FakeToolClient.evidence(1));
    AgentLoopService service =
        new AgentLoopService(
            llm(region, model).chatModel(),
            "bedrock",
            tools,
            new FakeLenders(),
            new FakeHandlerCatalog(),
            JsonMapper.builder().build(),
            Duration.ofMinutes(8),
            new ExchangeTracing(ObservationRegistry.NOOP),
            new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()));
    List<ChatEvent> events = new CopyOnWriteArrayList<>();

    // Act
    service.answerUserMessage(
        TestAirlocks.acmeHr("1", "bedrock", List.of(TOOL), TestAirlocks.NO_HANDLERS),
        "What is my gross salary?",
        FakeAIsolateManager.forEric(),
        "acme-chat",
        null,
        OpenConversation.none(null),
        events::add);

    // Assert
    Optional<ChatEvent.Error> error =
        events.stream()
            .filter(ChatEvent.Error.class::isInstance)
            .map(ChatEvent.Error.class::cast)
            .findFirst();
    List<JsonNode> lines = audit.events();
    String provider =
        lines.size() == 1 ? lines.getFirst().path("model").path("provider").asString() : null;
    String problem;
    if (error.isPresent()) {
      problem =
          "error event: "
              + error.get().message()
              + (error.get().equals(ChatEvent.Error.MODEL_UNAVAILABLE)
                  ? lastRefusal().map(said -> " (" + said + ")").orElse("")
                  : "");
    } else if (events.isEmpty() || !(events.getLast() instanceof ChatEvent.Done)) {
      problem = "it did not end in done";
    } else if (!"bedrock".equals(provider)) {
      problem = lines.size() + " audit lines, the provider " + provider;
    } else {
      problem = null;
    }
    assertThat(verdict(region, model, "exchange", null, problem)).isNull();
  }

  /** The model on Bedrock's endpoint in {@code region}, signed with the profile's keys. */
  private BedrockLlm llm(String region, String model) {
    LlmCatalog.Entry entry =
        new LlmCatalog.Entry(
            "live",
            "bedrock",
            "https://bedrock-runtime." + region + ".amazonaws.com",
            model,
            null,
            null,
            null,
            region);
    String profile = System.getenv("AWS_PROFILE");
    return new BedrockLlm(
        entry,
        ProfileCredentialsProvider.create(
            profile == null || profile.isBlank() ? "default" : profile),
        Observations.recording(spans),
        READ_TIMEOUT);
  }

  /** Prints the case's line, and returns its problem: null when it passed. */
  private static String verdict(
      String region, String model, String test, String path, String problem) {
    System.out.println(
        "bedrock-live java "
            + region
            + " "
            + model
            + " "
            + test
            + (problem == null ? " passed" : " failed")
            + (path == null ? "" : " " + path)
            + (problem == null ? "" : ": " + problem));
    return problem;
  }

  /** Why a call failed: Bedrock's last refusal as it answered it, otherwise what was thrown. */
  private String refused(Throwable thrown) {
    return lastRefusal()
        .orElseGet(() -> thrown.getClass().getSimpleName() + ": " + thrown.getMessage());
  }

  /** Bedrock's last refusal: its status, its code and its message. */
  private Optional<String> lastRefusal() {
    return refusals()
        .reduce((first, second) -> second)
        .map(refused ->
            refused.statusCode()
                + " "
                + refused.awsErrorDetails().errorCode()
                + ": "
                + refused.awsErrorDetails().errorMessage());
  }

  /** Whether the model refused the output schema, as {@link BedrockChat} recognises it. */
  private boolean schemaRefused() {
    return refusals()
        .anyMatch(refused ->
            "ValidationException".equals(refused.awsErrorDetails().errorCode())
                && refused.awsErrorDetails().errorMessage() != null
                && refused.awsErrorDetails().errorMessage().contains("outputConfig"));
  }

  private Stream<AwsServiceException> refusals() {
    return spans.stream()
        .map(Observation.Context::getError)
        .filter(Objects::nonNull)
        .flatMap(error -> Stream.iterate(error, Objects::nonNull, Throwable::getCause))
        .filter(AwsServiceException.class::isInstance)
        .map(AwsServiceException.class::cast)
        .filter(refused -> refused.awsErrorDetails() != null)
        .distinct();
  }

  /**
   * What keeps the answer from being a JSON object whose text is a string, without quoting it; null
   * when nothing does. A fenced block's content counts.
   */
  private static String notJsonWithText(String said) {
    String body = said == null ? "" : said.strip();
    if (body.startsWith("```") && body.endsWith("```") && body.length() >= 6) {
      body = body.substring(3, body.length() - 3).strip();
      body = body.startsWith("json") ? body.substring(4).strip() : body;
    }
    if (body.isEmpty()) {
      return "the answer was blank";
    }
    try {
      return JSON.readTree(body).path("text").isString()
          ? null
          : "the answer was JSON without text";
    } catch (JacksonException notJson) {
      return "the answer was not JSON";
    }
  }

  private static String text(ChatResponse reply) {
    return reply == null || reply.getResult() == null
        ? null
        : reply.getResult().getOutput().getText();
  }

  /** The sentences the model reads, which the Python runtime shares. */
  private static Map<String, String> prompts() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readValue(
        Path.of(cases, "prompts", "airlock.json").toFile(), new TypeReference<>() {});
  }

  private static ToolCallback readMyRecords(AtomicInteger calls) {
    return new ToolCallback() {
      @Override
      public ToolDefinition getToolDefinition() {
        return ToolDefinition.builder()
            .name(TOOL)
            .description("Read my records")
            .inputSchema(TOOL_SCHEMA)
            .build();
      }

      @Override
      public String call(String input) {
        calls.incrementAndGet();
        return FakeToolClient.evidence(1);
      }
    };
  }
}
