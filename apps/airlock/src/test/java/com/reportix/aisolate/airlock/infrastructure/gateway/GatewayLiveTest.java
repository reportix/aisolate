package com.reportix.aisolate.airlock.infrastructure.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.openai.client.OpenAIClient;
import com.openai.core.JsonValue;
import com.openai.core.http.StreamResponse;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.FunctionDefinition;
import com.openai.models.FunctionParameters;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionFunctionTool;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.chat.completions.ChatCompletionMessageFunctionToolCall;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.openai.setup.OpenAiSetup;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Real models rather than stubs, through a gateway: OpenAI's own Java client asks each model the
 * tester names, with a person's real Keycloak token, in a pod as the controller renders a
 * gateway's, its lines sealed for {@link AuditBackendStub} and opened with {@link SealOpener}.
 * Opt-in and never in CI, since it reaches the tester's model servers and may spend their accounts
 * (cents): {@code AISOLATE_GATEWAY_LIVE} holds comma-separated {@code <provider>=<url>|<model>},
 * such as {@code ollama=http://localhost:11434|granite4.1:8b}, the URL as the catalogue holds it (a
 * {@code bedrock} model's runtime endpoint, which names its Region). An {@code openai} model's key
 * is {@code AISOLATE_GATEWAY_LIVE_OPENAI_KEY}, none without it; a {@code bedrock} model signs with
 * the static keys of the profile {@code AWS_PROFILE} names ({@code default} without it), as the
 * catalogue holds no session token.
 *
 * <p>Each model is asked a plain question and a streamed one, each at most {@value #MAX_TOKENS}
 * tokens, and a tool round trip, at most {@value #TOOL_MAX_TOKENS}; each case prints {@code
 * gateway-live <provider> <model> <case> passed}, or {@code failed:} and why: a status and code as
 * the gateway answered, or what the lines did not hold, never the model's text. The line stays on
 * the tester's machine; nothing here retries a case.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = GatewayLiveTest.GatewayPod.class)
@TestPropertySource(properties = {"aisolate.airlock=live-models", "aisolate.version=v1"})
@EnabledIfEnvironmentVariable(named = "AISOLATE_GATEWAY_LIVE", matches = ".+")
class GatewayLiveTest {

  static final String VARIABLE = "AISOLATE_GATEWAY_LIVE";

  /**
   * Room for a reasoning model to answer, and still cents a run: the questions need a few words,
   * but a model such as gpt-oss spends its tokens on reasoning first, which the answer does not
   * carry. Measured on 2026-12-04 with gpt-oss-20b on Bedrock: cut at 64, both cases spent all 64
   * and the plain answer came back empty. Its streamed answer came in a single piece at 64 and
   * again at 512, so not for the limit: Bedrock sends gpt-oss's visible answer as one text delta,
   * which the gateway relays as one chunk.
   */
  static final long MAX_TOKENS = 512;

  /**
   * Room for a call, as for an answer: Amazon Nova writes its reasoning before the call. Measured
   * on 2026-12-04 with Nova Micro, a call took 53 to 74 tokens; cut at 64, two calls in eight were
   * refused, Bedrock's 424 ModelErrorException, and two came without a call.
   */
  static final long TOOL_MAX_TOKENS = 512;

  /** How long OpenAI's client waits: a local model may load first. */
  static final Duration CLIENT_TIMEOUT = Duration.ofMinutes(3);

  static final String PERSON = "eric@example.com";

  static final String PLAIN_QUESTION = "Say hello in one word.";

  /** Several words, so that a stream has several pieces to send. */
  static final String STREAMED_QUESTION = "Count from one to five in words.";

  static final String TOOL = "find_rooms";

  /** As direct as a caller who wants the tool called would ask. */
  static final String TOOL_QUESTION =
      "Which rooms are free in the north wing? Call the find_rooms tool to find out.";

  /** What the caller's tool answers, which the model's last answer must name. */
  static final String TOOL_RESULT = "Kestrel";

  static final AuditBackendStub BACKEND = AuditBackendStub.start();

  /** The pod's emptyDir: the documents, the ingest token and the buffer of lines not delivered. */
  static final Path POD = podDir();

  static final Path BUFFER = POD.resolve("buffer");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * One model the tester named, by its place in the variable.
   *
   * @param url as the catalogue holds it: OpenAI's API base with its version, Ollama's own, or
   *     Bedrock's runtime endpoint
   */
  record Live(int index, String provider, String url, String model) {

    /** The gateway's id of it, which a request names. */
    String id() {
      return provider + "-" + index;
    }

    @Override
    public String toString() {
      return provider + " " + model;
    }
  }

  static List<Live> models() {
    String named = System.getenv(VARIABLE);
    String[] entries = named == null ? new String[0] : named.split(",");
    List<Live> models = new ArrayList<>();
    for (String entry : entries) {
      if (entry.isBlank()) {
        continue;
      }
      String[] provider = entry.strip().split("=", 2);
      String[] model = provider.length == 2 ? provider[1].split("\\|", 2) : new String[0];
      if (model.length != 2
          || provider[0].isBlank()
          || model[0].isBlank()
          || model[1].isBlank()
          || !Set.of("openai", "ollama", "bedrock").contains(provider[0].strip())) {
        throw new IllegalArgumentException(
            VARIABLE + ": " + entry + " is not <openai|ollama|bedrock>=<url>|<model>");
      }
      models.add(new Live(models.size(), provider[0].strip(), model[0].strip(), model[1].strip()));
    }
    return models;
  }

  /**
   * As the controller renders a gateway's pod: its documents, an ingest with its token and a buffer
   * of its own, and the catalogue of its models alone, with no {@code AISOLATE_LLM}. The documents
   * are this test's own: a space whose employees eric is one of, and live-models, whose v1 is a
   * gateway of every model named.
   */
  static final class GatewayPod
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      List<Live> models = models();
      Map<String, String> properties = new LinkedHashMap<>();
      properties.put(
          "spring.security.oauth2.resourceserver.jwt.issuer-uri", Keycloak.usersIssuerUri());
      properties.put("aisolate.config.dir", documents(models).toString());
      properties.put("aisolate.audit.url", BACKEND.ingestUrl().toString());
      properties.put("aisolate.audit.token-file", POD.resolve("token").toString());
      properties.put("aisolate.audit.buffer-dir", BUFFER.toString());
      for (Live live : models) {
        String prefix = "AISOLATE_LLM_" + live.index() + "_";
        properties.put(prefix + "ID", live.id());
        properties.put(prefix + "PROVIDER", live.provider());
        properties.put(prefix + "URL", live.url());
        properties.put(prefix + "MODEL", live.model());
        String key = System.getenv("AISOLATE_GATEWAY_LIVE_OPENAI_KEY");
        if (live.provider().equals("openai") && key != null && !key.isBlank()) {
          properties.put(prefix + "API_KEY", key);
        }
        if (live.provider().equals("bedrock")) {
          AwsCredentials keys = profileKeys();
          properties.put(prefix + "ACCESS_KEY_ID", keys.accessKeyId());
          properties.put(prefix + "SECRET_ACCESS_KEY", keys.secretAccessKey());
        }
      }
      TestPropertyValues.of(properties).applyTo(context);
    }
  }

  @LocalServerPort int port;

  @BeforeEach
  void reset() {
    // Every line of the test before is delivered, so whatever is buffered now is this test's
    waitUntil(Duration.ofSeconds(30), () -> buffered().isEmpty());
    BACKEND.reset();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("models")
  void givenALiveModel_whenAskedAPlainQuestion_thenItAnswersAndItsTwoLinesOpenToTheExchange(
      Live live) {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    AtomicReference<ChatCompletion> answer = new AtomicReference<>();

    // Act
    Throwable thrown =
        catchThrowable(() ->
            answer.set(
                withClient(
                    eric,
                    client -> client.chat().completions().create(question(live, PLAIN_QUESTION)))));

    // Assert
    String problem =
        thrown != null
            ? failure(thrown)
            : problem(() -> {
              ChatCompletionMessage message = answer.get().choices().getFirst().message();
              String content = message.content().orElse("");
              require(!content.isBlank(), "the answer was blank");
              List<JsonNode> lines = gatewayLines(2);
              pair(live, lines.get(0), lines.get(1), false);
              require(
                  opened(lines.get(0), "request").path("messages").equals(user(PLAIN_QUESTION)),
                  "the request line does not open to the question asked");
              JsonNode delivered = opened(lines.get(1), "answer");
              require(
                  content(delivered).equals(content) && calls(delivered).isEmpty(),
                  "the answer line does not open to the answer the client received");
            });
    assertThat(verdict(live, "plain", problem)).isNull();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("models")
  void givenALiveModel_whenAskedAStreamedQuestion_thenItStreamsAndItsTwoLinesOpenToTheExchange(
      Live live) {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    AtomicReference<List<ChatCompletionChunk>> chunks = new AtomicReference<>();

    // Act
    Throwable thrown =
        catchThrowable(() ->
            chunks.set(
                withClient(
                    eric,
                    client -> {
                      try (StreamResponse<ChatCompletionChunk> stream =
                          client
                              .chat()
                              .completions()
                              .createStreaming(question(live, STREAMED_QUESTION))) {
                        return stream.stream().toList();
                      }
                    })));

    // Assert: a stream of several pieces, which the answer line holds joined
    String problem =
        thrown != null
            ? failure(thrown)
            : problem(() -> {
              List<String> pieces =
                  chunks.get().stream()
                      .flatMap(chunk -> chunk.choices().stream())
                      .flatMap(choice -> choice.delta().content().stream())
                      .filter(piece -> !piece.isEmpty())
                      .toList();
              String content = String.join("", pieces);
              require(!content.isBlank(), "the streamed answer was blank");
              require(
                  pieces.size() > 1,
                  "the answer came in " + pieces.size() + " piece, not as a stream of them");
              List<JsonNode> lines = gatewayLines(2);
              pair(live, lines.get(0), lines.get(1), true);
              require(
                  opened(lines.get(0), "request").path("messages").equals(user(STREAMED_QUESTION)),
                  "the request line does not open to the question asked");
              JsonNode delivered = opened(lines.get(1), "answer");
              require(
                  content(delivered).equals(content) && calls(delivered).isEmpty(),
                  "the answer line does not open to the pieces the client received, joined");
            });
    assertThat(verdict(live, "stream", problem)).isNull();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("models")
  void givenALiveModel_whenAskedAToolRoundTrip_thenItCallsTheToolAndAnswersFromItsResult(
      Live live) {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    AtomicReference<ChatCompletion> first = new AtomicReference<>();
    AtomicReference<ChatCompletion> second = new AtomicReference<>();

    // Act: the client writes the first answer's message back beside its tool's result
    Throwable thrown =
        catchThrowable(() -> {
          first.set(
              withClient(eric, client -> client.chat().completions().create(toolAsked(live))));
          ChatCompletionMessage called = first.get().choices().getFirst().message();
          require(
              !calls(called).isEmpty(),
              "the model called no tool: finish_reason "
                  + first.get().choices().getFirst().finishReason().asString()
                  + ", "
                  + called.content().orElse("").length()
                  + " characters of text");
          ChatCompletionCreateParams.Builder roundTrip =
              toolQuestion(live).addMessage(called.toParam());
          for (ChatCompletionMessageFunctionToolCall call : functionCalls(called)) {
            roundTrip.addMessage(
                ChatCompletionToolMessageParam.builder()
                    .toolCallId(call.id())
                    .content(TOOL_RESULT)
                    .build());
          }
          second.set(
              withClient(eric, client -> client.chat().completions().create(roundTrip.build())));
        });

    // Assert: find_rooms called with a JSON object, the result named in words; two pairs of lines
    String problem =
        thrown != null
            ? failure(thrown)
            : problem(() -> {
              ChatCompletionMessage called = first.get().choices().getFirst().message();
              for (ChatCompletionMessageFunctionToolCall call : functionCalls(called)) {
                require(
                    TOOL.equals(call.function().name()),
                    "the model called " + call.function().name() + ", not " + TOOL);
                require(
                    isObject(call.function().arguments()),
                    "the model called " + TOOL + " with arguments that are no JSON object");
              }
              ChatCompletionMessage answered = second.get().choices().getFirst().message();
              String content = answered.content().orElse("");
              require(calls(answered).isEmpty(), "the model called a tool again");
              require(
                  content.toLowerCase(Locale.ROOT).contains(TOOL_RESULT.toLowerCase(Locale.ROOT)),
                  "the last answer does not name the tool's result ("
                      + content.length()
                      + " characters of text)");
              List<JsonNode> lines = gatewayLines(4);
              pair(live, lines.get(0), lines.get(1), false);
              pair(live, lines.get(2), lines.get(3), false);
              require(
                  !lines.get(2).path("trace_id").equals(lines.get(0).path("trace_id")),
                  "the two requests share one trace id");
              JsonNode asked = opened(lines.get(0), "request");
              require(
                  asked.path("messages").equals(user(TOOL_QUESTION))
                      && asked.path("tools").size() == 1
                      && TOOL.equals(
                          asked.path("tools").get(0).path("function").path("name").asString()),
                  "the first request line does not open to the question and its tool");
              JsonNode toolCalled = opened(lines.get(1), "answer");
              require(
                  calls(toolCalled).equals(calls(called))
                      && lines.get(1).path("tool_call_count").asInt() == calls(called).size(),
                  "the first answer line does not open to the tool calls the client received");
              JsonNode roundTrip = opened(lines.get(2), "request").path("messages");
              require(
                  roundTrip.size() == 2 + calls(called).size()
                      && roundTrip.get(0).equals(user(TOOL_QUESTION).get(0))
                      && calls(roundTrip.get(1)).equals(calls(called))
                      && IntStream.range(2, roundTrip.size())
                          .allMatch(i ->
                              "tool".equals(roundTrip.get(i).path("role").asString())
                                  && TOOL_RESULT.equals(
                                      roundTrip.get(i).path("content").asString())),
                  "the second request line does not open to the round trip the client sent");
              JsonNode delivered = opened(lines.get(3), "answer");
              require(
                  content(delivered).equals(content) && calls(delivered).isEmpty(),
                  "the second answer line does not open to the answer the client received");
            });
    assertThat(verdict(live, "tools", problem)).isNull();
  }

  /**
   * What both lines of one request hold readable: one trace, the person, the model by its gateway
   * id, catalogue name and provider, sealed under the person's key; and an answer with its counts.
   */
  private static void pair(Live live, JsonNode request, JsonNode answer, boolean stream) {
    require(
        "gateway_request".equals(request.path("event").asString())
            && "gateway_answer".equals(answer.path("event").asString()),
        "the lines are "
            + request.path("event").asString()
            + " and "
            + answer.path("event").asString());
    require(
        request.path("trace_id").asString().matches("[0-9a-f]{32}")
            && answer.path("trace_id").equals(request.path("trace_id")),
        "the two lines do not share one trace id");
    for (JsonNode line : List.of(request, answer)) {
      require(
          "sealed".equals(line.path("text").asString())
              && AuditBackendStub.KEY_ID.equals(line.path("sealed").path("key_id").asString()),
          "the " + line.path("event").asString() + " line is not sealed under the person's key");
      require(
          PERSON.equals(line.path("user").asString()) && line.path("asserted_by").isNull(),
          "the " + line.path("event").asString() + " line names another person");
      JsonNode model = line.path("model");
      require(
          live.id().equals(model.path("id").asString())
              && live.model().equals(model.path("name").asString())
              && live.provider().equals(model.path("provider").asString()),
          "the " + line.path("event").asString() + " line names the model " + model);
      require(
          line.path("stream").asBoolean() == stream,
          "the " + line.path("event").asString() + " line says stream " + line.path("stream"));
    }
    require(
        "answered".equals(answer.path("outcome").asString())
            && answer.path("status").asInt() == 200,
        "the answer line's outcome is "
            + answer.path("outcome").asString()
            + ", its status "
            + answer.path("status"));
    require(
        answer.path("model").path("input_tokens").asInt(0) > 0
            && answer.path("model").path("output_tokens").asInt(0) > 0,
        "the answer line holds no token counts: " + answer.path("model"));
  }

  /** The sealed part of the line, opened with the person's private key, as JSON. */
  private static JsonNode opened(JsonNode line, String part) {
    String text;
    try {
      text = SealOpener.open(line, AuditBackendStub.privateKey()).get(part);
    } catch (Exception e) {
      throw new Problem(
          "the " + line.path("event").asString() + " line does not open: " + e.getMessage());
    }
    require(text != null, "the " + line.path("event").asString() + " line seals no " + part);
    if (part.equals("answer")) {
      require(
          line.path("answer_bytes").asLong() == text.getBytes(StandardCharsets.UTF_8).length,
          "the answer line's answer_bytes is not the length of what it seals");
    }
    return JSON.readTree(text);
  }

  /** A message's text: a string, or none beside tool calls. */
  private static String content(JsonNode message) {
    JsonNode content = message.path("content");
    return content.isString() ? content.asString() : "";
  }

  /** A message's tool calls as the client writes them back: id, name and arguments. */
  private static List<String> calls(JsonNode message) {
    List<String> calls = new ArrayList<>();
    for (JsonNode call : message.path("tool_calls")) {
      JsonNode function = call.path("function");
      calls.add(
          call.path("id").asString()
              + " "
              + function.path("name").asString()
              + " "
              + function.path("arguments").asString());
    }
    return calls;
  }

  private static List<String> calls(ChatCompletionMessage message) {
    return functionCalls(message).stream()
        .map(call -> call.id() + " " + call.function().name() + " " + call.function().arguments())
        .toList();
  }

  private static List<ChatCompletionMessageFunctionToolCall> functionCalls(
      ChatCompletionMessage message) {
    return message.toolCalls().orElse(List.of()).stream().map(call -> call.asFunction()).toList();
  }

  private static boolean isObject(String arguments) {
    try {
      return JSON.readTree(arguments).isObject();
    } catch (JacksonException notJson) {
      return false;
    }
  }

  /** The messages of a request that asks {@code question} alone, as the client sends them. */
  private static ArrayNode user(String question) {
    ArrayNode messages = JSON.createArrayNode();
    messages.addObject().put("role", "user").put("content", question);
    return messages;
  }

  private static ChatCompletionCreateParams question(Live live, String question) {
    return limited(live, MAX_TOKENS, ChatCompletionCreateParams.builder().model(live.id()))
        .addUserMessage(question)
        .build();
  }

  private static ChatCompletionCreateParams toolAsked(Live live) {
    return toolQuestion(live).build();
  }

  /** The tool question with find_rooms, whose one argument is the wing. */
  private static ChatCompletionCreateParams.Builder toolQuestion(Live live) {
    return limited(live, TOOL_MAX_TOKENS, ChatCompletionCreateParams.builder().model(live.id()))
        .addUserMessage(TOOL_QUESTION)
        .addTool(
            ChatCompletionFunctionTool.builder()
                .function(
                    FunctionDefinition.builder()
                        .name(TOOL)
                        .description("Lists the rooms that are free in one wing of the building.")
                        .parameters(
                            FunctionParameters.builder()
                                .putAdditionalProperty("type", JsonValue.from("object"))
                                .putAdditionalProperty(
                                    "properties",
                                    JsonValue.from(
                                        Map.of(
                                            "wing",
                                            Map.of(
                                                "type",
                                                "string",
                                                "description",
                                                "The wing, such as north"))))
                                .putAdditionalProperty("required", JsonValue.from(List.of("wing")))
                                .build())
                        .build())
                .build());
  }

  /**
   * At most {@code tokens}, in the field the provider takes: OpenAI's newer models refuse {@code
   * max_tokens}, and a gateway refuses {@code max_completion_tokens} for an Ollama model, which
   * ignores it.
   */
  @SuppressWarnings("deprecation")
  private static ChatCompletionCreateParams.Builder limited(
      Live live, long tokens, ChatCompletionCreateParams.Builder params) {
    return live.provider().equals("openai")
        ? params.maxCompletionTokens(tokens)
        : params.maxTokens(tokens);
  }

  /** OpenAI's own client, as a caller sets it up: the gateway's base URL, the token as its key. */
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
            CLIENT_TIMEOUT,
            0,
            null,
            Map.of(),
            ObservationRegistry.NOOP,
            null,
            List.of());
    try {
      return call.apply(client);
    } finally {
      client.close();
    }
  }

  private String baseUrl() {
    return "http://localhost:"
        + port
        + "/v1/spaces/live/airlocks/live-models/versions/v1/openai/v1";
  }

  /** Prints the case's line, and returns its problem: null when it passed. */
  private static String verdict(Live live, String test, String problem) {
    System.out.println(
        "gateway-live "
            + live.provider()
            + " "
            + live.model()
            + " "
            + test
            + (problem == null ? " passed" : " failed: " + problem));
    return problem;
  }

  /**
   * What went wrong, in one line: the gateway's status and code, or what was not as it should be.
   */
  private static String failure(Throwable thrown) {
    if (thrown instanceof Problem problem) {
      return problem.getMessage();
    }
    if (thrown instanceof OpenAIServiceException refused) {
      return "HTTP "
          + refused.statusCode()
          + refused.code().map(code -> " " + code).orElse("")
          + ": "
          + refused.getMessage();
    }
    return thrown.getClass().getSimpleName() + ": " + thrown.getMessage();
  }

  /** The checks' first problem, or null when every one held. */
  private static String problem(Runnable checks) {
    try {
      checks.run();
      return null;
    } catch (RuntimeException | AssertionError e) {
      return failure(e);
    }
  }

  private static void require(boolean holds, String problem) {
    if (!holds) {
      throw new Problem(problem);
    }
  }

  /** A check that did not hold, said in one line. */
  private static final class Problem extends RuntimeException {
    Problem(String message) {
      super(message, null, false, false);
    }
  }

  /** The gateway's lines the backend took, once there are {@code count}, in order. */
  private static List<JsonNode> gatewayLines(int count) {
    waitUntil(Duration.ofSeconds(30), () -> gatewayLinesNow().size() >= count);
    List<JsonNode> lines = gatewayLinesNow();
    require(
        lines.size() == count,
        lines.size() + " gateway lines reached the backend within 30 s, not " + count);
    return lines;
  }

  private static List<JsonNode> gatewayLinesNow() {
    return BACKEND.received().stream()
        .map(JSON::readTree)
        .filter(line -> line.path("event").asString().startsWith("gateway_"))
        .toList();
  }

  private static void waitUntil(Duration bound, BooleanSupplier condition) {
    Instant until = Instant.now().plus(bound);
    while (!condition.getAsBoolean() && Instant.now().isBefore(until)) {
      try {
        Thread.sleep(100);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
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

  /** The profile's keys, which a catalogue's Bedrock model holds as an access key alone. */
  private static AwsCredentials profileKeys() {
    String profile = System.getenv("AWS_PROFILE");
    String named = profile == null || profile.isBlank() ? "default" : profile;
    AwsCredentials keys = ProfileCredentialsProvider.create(named).resolveCredentials();
    if (keys instanceof AwsSessionCredentials) {
      throw new IllegalStateException(
          "the profile "
              + named
              + " holds temporary keys, and a catalogue's Bedrock model takes an access key alone");
    }
    return keys;
  }

  /**
   * The test's documents, JSON being YAML: the space with the catalogue's models, eric's role and a
   * Secret for a Bedrock model's keys, as the loader asks; live-models; and its gateway.
   */
  private static Path documents(List<Live> models) {
    ObjectNode space = document("Space", "live");
    ObjectNode spaceSpec = space.putObject("spec").put("displayName", "Live");
    spaceSpec.putObject("access").putArray("roles").add("employee");
    ArrayNode llms = spaceSpec.putArray("llms");
    for (Live live : models) {
      ObjectNode llm =
          llms.addObject()
              .put("id", live.id())
              .put("provider", live.provider())
              .put("url", live.url())
              .put("model", live.model());
      if (live.provider().equals("bedrock")) {
        llm.put("secretRef", "live-keys");
      }
    }
    ObjectNode airlock = document("Airlock", "live-models");
    ObjectNode access =
        airlock
            .putObject("spec")
            .put("space", "live")
            .put("displayName", "Live models")
            .putObject("access");
    access.putArray("roles");
    access.putArray("callers").add("*");
    ObjectNode version = document("AirlockVersion", "live-models-v1");
    ArrayNode ids =
        version
            .putObject("spec")
            .put("airlock", "live-models")
            .put("version", "v1")
            .putObject("gateway")
            .putArray("models");
    models.forEach(live -> ids.add(live.id()));
    Path directory = POD.resolve("documents");
    try {
      Files.createDirectories(directory);
      Files.writeString(directory.resolve("space.yaml"), JSON.writeValueAsString(space));
      Files.writeString(directory.resolve("airlocks.yaml"), JSON.writeValueAsString(airlock));
      Files.writeString(
          directory.resolve("airlock-versions.yaml"), JSON.writeValueAsString(version));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return directory;
  }

  private static ObjectNode document(String kind, String name) {
    ObjectNode document = JSON.createObjectNode().put("apiVersion", "aisolate.dev/v1");
    document.put("kind", kind).putObject("metadata").put("name", name);
    return document;
  }

  private static Path podDir() {
    try {
      Path pod = Files.createTempDirectory("gateway-live-pod");
      Files.writeString(pod.resolve("token"), "the-ingest-token\n");
      return pod;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
