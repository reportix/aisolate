package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.openai.client.OpenAIClient;
import com.openai.core.http.StreamResponse;
import com.openai.errors.SseException;
import com.openai.helpers.ChatCompletionAccumulator;
import com.openai.models.FunctionDefinition;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionFunctionTool;
import com.openai.models.chat.completions.ChatCompletionMessageToolCall;
import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.OpenAiStub;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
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
 * Streamed answers, through OpenAI's own client and real Keycloak tokens, in a pod as the
 * controller renders a gateway's: forward-models offers an {@code openai} model and an {@code
 * ollama} one, each answered by an {@link OpenAiStub} that streams. The model read timeout and the
 * exchange's maximum duration are short, so that a test outlasts them quickly. Where the bytes the
 * caller receives matter, they are read raw.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = GatewayStreamIntegrationTest.GatewayPod.class)
@TestPropertySource(properties = {"aisolate.airlock=forward-models", "aisolate.version=v1"})
@ExtendWith(OutputCaptureExtension.class)
class GatewayStreamIntegrationTest {

  /** Small, so that a test passes it cheaply and every other answer stays below it. */
  static final int MAX_ANSWER_BYTES = 4096;

  /** How long a model's server may stay silent: short, so that a test outlasts it quickly. */
  static final Duration READ_TIMEOUT = Duration.ofSeconds(1);

  /** The exchange's maximum duration: well past the read timeout and every other stream here. */
  static final Duration MAX_DURATION = Duration.ofSeconds(4);

  static final String CATALOGUE_KEY = "sk-catalogue-5d2c8a91e04f7b36";

  static final String QUESTION = "What does the walrus clause say?";

  /** The answer as the servers stream it, piece by piece. */
  static final List<String> PIECES =
      List.of("The walrus clause ", "ends the lease ", "after one winter.");

  static final String DONE = "[DONE]";

  /** The backend's ingest port and the two model servers: they outlive each test. */
  static final AuditBackendStub BACKEND = AuditBackendStub.start();

  static final OpenAiStub OPENAI = OpenAiStub.start();
  static final OpenAiStub OLLAMA = OpenAiStub.start();

  /** The pod's emptyDir: the ingest token and the buffer of lines not yet delivered. */
  static final Path POD = podDir();

  static final Path BUFFER = POD.resolve("buffer");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * One of the gateway's models with a server that streams its answers.
   *
   * @param path where its route posts, from the catalogue's URL
   * @param roleInEveryChunk whether its server repeats the role in each chunk, as Ollama does,
   *     rather than sending it once in a chunk of its own, as OpenAI does
   */
  record Upstream(
      String model,
      OpenAiStub server,
      String path,
      String catalogueName,
      boolean roleInEveryChunk) {

    @Override
    public String toString() {
      return model;
    }
  }

  static final Upstream GPT =
      new Upstream("gpt", OPENAI, "/compat/v1/chat/completions", "gpt-4.1-mini", false);

  static final Upstream GRANITE =
      new Upstream("granite", OLLAMA, "/v1/chat/completions", "granite4.1:8b", true);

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
              "aisolate.exchange.max-duration=" + MAX_DURATION.toSeconds() + "s",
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
              // forward-models offers phi too, which a gateway's pod cannot start without; no
              // test here asks it
              "AISOLATE_LLM_2_ID=phi",
              "AISOLATE_LLM_2_PROVIDER=ollama",
              "AISOLATE_LLM_2_URL=" + OLLAMA.url(),
              "AISOLATE_LLM_2_MODEL=phi4-mini")
          .applyTo(context);
    }
  }

  @LocalServerPort int port;

  @BeforeEach
  void reset() {
    // Every line of the test before is delivered, so whatever is buffered now is this test's
    await().atMost(Duration.ofSeconds(30)).until(() -> buffered().isEmpty());
    BACKEND.reset();
    OPENAI.reset();
    OLLAMA.reset();
  }

  @ParameterizedTest
  @MethodSource("upstreams")
  void givenEachProvidersStream_whenStreamedWithOpenAisClient_thenInOrderAndTheLineHoldsTheMessage(
      Upstream upstream, CapturedOutput log) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    upstream.server().answer(OpenAiStub.Answer.stream(answered(upstream).toArray(String[]::new)));

    // Act
    List<ChatCompletionChunk> chunks = streamed(eric, question(upstream.model()));

    // Assert: the pieces in the order the server sent them, and no counts, which were not asked
    assertThat(contents(chunks)).containsExactlyElementsOf(PIECES);
    assertThat(chunks).allMatch(chunk -> chunk.usage().isEmpty());
    OpenAiStub.Request sent = upstream.server().requests().getFirst();
    assertThat(sent.path()).isEqualTo(upstream.path());
    assertThat(sent.header("Accept")).isEqualTo("text/event-stream");
    assertThat(sent.json().path("model").asString()).isEqualTo(upstream.catalogueName());
    assertThat(sent.json().path("stream").asBoolean()).isTrue();
    List<JsonNode> lines = gatewayLines(2);
    assertThat(lines.get(0).path("stream").asBoolean()).isTrue();
    JsonNode answer = lines.get(1);
    assertThat(answer.path("stream").asBoolean()).isTrue();
    assertThat(answer.path("outcome").asString()).isEqualTo("answered");
    assertThat(answer.path("status").asInt()).isEqualTo(200);
    assertThat(answer.path("model").path("input_tokens").asInt()).isEqualTo(21);
    assertThat(answer.path("model").path("output_tokens").asInt()).isEqualTo(7);
    assertThat(answer.path("tool_call_count").asInt()).isZero();
    // The line holds the message the chunks assemble to
    String delivered = SealOpener.open(answer, AuditBackendStub.privateKey()).get("answer");
    assertThat(JSON.readTree(delivered)).isEqualTo(message(String.join("", PIECES)));
    assertThat(answer.path("answer_bytes").asLong())
        .isEqualTo(delivered.getBytes(StandardCharsets.UTF_8).length);
    assertThat(log.getAll()).doesNotContain(QUESTION, PIECES.get(1));
  }

  @ParameterizedTest(name = "the caller asked for the usage: {0}")
  @ValueSource(booleans = {false, true})
  void givenTheUsageAskedOrNot_whenStreamed_thenTheServerAlwaysAskedAndTheCallerGotItOnlyIfAsked(
      boolean asked) throws Exception {
    // Arrange: the server's own spacing and escapes, which a chunk written again would lose
    String eric = Tokens.forUser("eric", "password");
    String first =
        "{\"id\":\"chatcmpl-7f3a\", \"object\":\"chat.completion.chunk\",\"created\":1764840000,"
            + "\"model\":\"served-model\",\"choices\":[{\"index\":0,\"delta\":{\"role\":"
            + "\"assistant\",\"content\":\"Kestrel is fr\\u00e9e\"},\"finish_reason\":null}],"
            + "\"usage\":null}";
    String last =
        "{\"id\":\"chatcmpl-7f3a\",\"object\":\"chat.completion.chunk\",\"created\":1764840000,"
            + "\"model\":\"served-model\",\"choices\":[{\"index\":0,\"delta\":{},"
            + "\"finish_reason\":\"stop\"}],\"usage\":null}";
    String usage = usage(21, 7);
    OPENAI.answer(OpenAiStub.Answer.stream(first, last, usage, DONE));
    String body =
        "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":\"%s\"}],\"stream\":true%s}"
            .formatted(QUESTION, asked ? ",\"stream_options\":{\"include_usage\":true}" : "");

    // Act
    HttpResponse<String> response = post(eric, body);

    // Assert: each chunk as its server wrote it, one event each, flushed, then [DONE]; the usage
    // chunk only when the caller asked for it
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValue("text/event-stream;charset=UTF-8");
    assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-cache");
    assertThat(response.headers().firstValue("X-Accel-Buffering")).hasValue("no");
    assertThat(response.body())
        .isEqualTo(wire(asked ? List.of(first, last, usage, DONE) : List.of(first, last, DONE)));
    // The server was asked for the counts either way, on its copy: the line holds the request as
    // the caller sent it, and the counts
    JsonNode upstream = OPENAI.requests().getFirst().json();
    assertThat(upstream.path("stream_options").path("include_usage").asBoolean()).isTrue();
    List<JsonNode> lines = gatewayLines(2);
    assertThat(opened(lines.get(0), "request")).isEqualTo(JSON.readTree(body));
    assertThat(lines.get(1).path("model").path("input_tokens").asInt()).isEqualTo(21);
    assertThat(lines.get(1).path("model").path("output_tokens").asInt()).isEqualTo(7);
    assertThat(opened(lines.get(1), "answer")).isEqualTo(message("Kestrel is frée"));
  }

  @Test
  void givenTwoToolCallsInterleavedByIndex_whenStreamed_thenTheLineHoldsBothWholeAndCountsTwo()
      throws Exception {
    // Arrange: find_rooms and book, their arguments in pieces, as OpenAI streams them
    String eric = Tokens.forUser("eric", "password");
    OPENAI.answer(
        OpenAiStub.Answer.stream(
            chunk("{\"role\":\"assistant\",\"content\":null,\"refusal\":null}"),
            chunk(toolCall(0, "call_1", "find_rooms", "{\"wi")),
            chunk(toolCall(1, "call_2", "book", "")),
            chunk(toolCall(0, null, null, "ng\":\"north\"}")),
            chunk(toolCall(1, null, null, "{\"room\":\"Kestrel\"}")),
            chunk("{}", "\"tool_calls\""),
            usage(40, 18),
            DONE));
    ChatCompletionAccumulator accumulator = ChatCompletionAccumulator.create();

    // Act
    streamed(
            eric,
            question("gpt", params -> params.addTool(tool("find_rooms")).addTool(tool("book"))))
        .forEach(accumulator::accumulate);

    // Assert: the client assembles both whole, and so does the line
    List<ChatCompletionMessageToolCall> calls =
        accumulator.chatCompletion().choices().getFirst().message().toolCalls().orElseThrow();
    assertThat(calls)
        .extracting(call -> call.asFunction().function().arguments())
        .containsExactly("{\"wing\":\"north\"}", "{\"room\":\"Kestrel\"}");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("answered");
    assertThat(line.path("tool_call_count").asInt()).isEqualTo(2);
    assertThat(opened(line, "answer"))
        .isEqualTo(
            JSON.readTree(
                """
                {"role":"assistant","tool_calls":[
                  {"id":"call_1","type":"function",
                   "function":{"name":"find_rooms","arguments":"{\\"wing\\":\\"north\\"}"}},
                  {"id":"call_2","type":"function",
                   "function":{"name":"book","arguments":"{\\"room\\":\\"Kestrel\\"}"}}]}
                """));
  }

  @Test
  void givenTheCallerClosingAfterTheFirstChunk_whenStreamed_thenTheServersConnectionClosedAborted()
      throws Exception {
    // Arrange: the first piece at once, then one every 300 ms, far more than the caller waits for
    String eric = Tokens.forUser("eric", "password");
    List<OpenAiStub.Event> events = new ArrayList<>();
    events.add(OpenAiStub.Event.of(chunk(roleAnd(PIECES.getFirst()))));
    for (int i = 0; i < 20; i++) {
      events.add(OpenAiStub.Event.of(chunk(content("and more "))).after(Duration.ofMillis(300)));
    }
    events.add(OpenAiStub.Event.of(DONE));
    OPENAI.answer(OpenAiStub.Answer.stream(events));

    // Act: the caller reads the first chunk and closes the stream
    String first =
        withClient(
            eric,
            client -> {
              try (StreamResponse<ChatCompletionChunk> stream =
                  client.chat().completions().createStreaming(question("gpt"))) {
                return stream.stream()
                    .findFirst()
                    .orElseThrow()
                    .choices()
                    .getFirst()
                    .delta()
                    .content()
                    .orElseThrow();
              }
            });

    // Assert: the model's server saw its connection closed long before its stream's end
    assertThat(first).isEqualTo(PIECES.getFirst());
    OpenAiStub.Request request = OPENAI.requests().getFirst();
    await().atMost(Duration.ofSeconds(10)).until(() -> OPENAI.abandoned().contains(request));
    // The line: aborted, with the status the caller got and what was written to it before its
    // connection was found gone, the first chunk's text and at most a piece or two after it
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("aborted");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    String delivered = opened(line, "answer").path("content").asString();
    assertThat(delivered).startsWith(PIECES.getFirst());
    assertThat(delivered.length())
        .isLessThan(PIECES.getFirst().length() + 5 * "and more ".length());
  }

  static Stream<Arguments> serversTooSlow() {
    List<OpenAiStub.Event> silent =
        List.of(
            OpenAiStub.Event.of(chunk(roleAnd(PIECES.getFirst()))),
            OpenAiStub.Event.of(chunk(content(PIECES.get(1)))).after(READ_TIMEOUT.plusSeconds(2)),
            OpenAiStub.Event.of(DONE));
    List<OpenAiStub.Event> slow = new ArrayList<>();
    slow.add(OpenAiStub.Event.of(chunk(roleAnd(PIECES.getFirst()))));
    // Never silent for the read timeout, and on for twice the exchange's maximum duration
    for (int i = 0; i < MAX_DURATION.multipliedBy(2).toMillis() / 250; i++) {
      slow.add(OpenAiStub.Event.of(chunk(content("and more "))).after(Duration.ofMillis(250)));
    }
    slow.add(OpenAiStub.Event.of(DONE));
    return Stream.of(
        arguments(
            named("silent past the read timeout", OpenAiStub.Answer.stream(silent)),
            READ_TIMEOUT,
            MAX_DURATION),
        arguments(
            named("slower than the exchange's maximum duration", OpenAiStub.Answer.stream(slow)),
            MAX_DURATION,
            MAX_DURATION.multipliedBy(2)));
  }

  @ParameterizedTest
  @MethodSource("serversTooSlow")
  void givenAServerTooSlow_whenStreamed_thenAnErrorChunkTimeoutAndTheLineTimeout(
      OpenAiStub.Answer tooSlow, Duration atLeast, Duration below) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    OPENAI.answer(tooSlow);
    List<String> received = new ArrayList<>();

    // Act
    SseException failed = streamedUntilItFails(eric, question("gpt"), received);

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
  }

  @Test
  void givenAChunkThatWouldPassMaxAnswerBytes_whenStreamed_thenNotSentAnErrorChunkAndTheLineCut()
      throws Exception {
    // Arrange: four pieces of 1000 bytes fit the 4096 an answer may hold, the fifth does not; the
    // server would go on
    String eric = Tokens.forUser("eric", "password");
    String piece = "w".repeat(1000);
    List<String> fitting = new ArrayList<>();
    fitting.add(chunk("{\"role\":\"assistant\",\"content\":\"\"}"));
    for (int i = 0; i < 4; i++) fitting.add(chunk(content(piece)));
    List<OpenAiStub.Event> events =
        new ArrayList<>(fitting.stream().map(OpenAiStub.Event::of).toList());
    events.add(OpenAiStub.Event.of(chunk(content(piece))));
    for (int i = 0; i < 10; i++) {
      events.add(OpenAiStub.Event.of(chunk(content(piece))).after(Duration.ofMillis(300)));
    }
    events.add(OpenAiStub.Event.of(DONE));
    OPENAI.answer(OpenAiStub.Answer.stream(events));

    // Act
    HttpResponse<String> response = post(eric, streamBody("gpt"));

    // Assert: the pieces that fit, each as written, then the error, and no [DONE]
    assertThat(response.statusCode()).isEqualTo(200);
    List<String> received = events(response.body());
    assertThat(received).hasSize(fitting.size() + 1);
    assertThat(received.subList(0, fitting.size())).containsExactlyElementsOf(fitting);
    JsonNode error = JSON.readTree(received.getLast()).path("error");
    assertThat(error.path("type").asString()).isEqualTo("server_error");
    assertThat(error.path("code").asString()).isEqualTo("answer_too_large");
    assertThat(response.body()).doesNotContain(DONE);
    // The line: cut, with what was sent, within the limit
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("cut");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    String delivered = SealOpener.open(line, AuditBackendStub.privateKey()).get("answer");
    assertThat(JSON.readTree(delivered)).isEqualTo(message(piece.repeat(4)));
    assertThat(line.path("answer_bytes").asLong())
        .isEqualTo(delivered.getBytes(StandardCharsets.UTF_8).length)
        .isLessThanOrEqualTo(MAX_ANSWER_BYTES);
    // and the model's server was not read further
    OpenAiStub.Request request = OPENAI.requests().getFirst();
    await().atMost(Duration.ofSeconds(10)).until(() -> OPENAI.abandoned().contains(request));
  }

  @Test
  void givenAnEventPastWhatIsReadOfOne_whenStreamed_thenNotSentAnErrorChunkAndTheLineCut()
      throws Exception {
    // Arrange: a small piece of text in a chunk far larger than the answer may be, which the pod
    // does not read whole
    String eric = Tokens.forUser("eric", "password");
    String first = chunk(roleAnd(PIECES.getFirst()));
    String huge =
        "{\"system_fingerprint\":\"%s\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"x\"}}]}"
            .formatted("f".repeat(MAX_ANSWER_BYTES + 65536));
    OPENAI.answer(OpenAiStub.Answer.stream(first, huge, DONE));

    // Act
    HttpResponse<String> response = post(eric, streamBody("gpt"));

    // Assert
    List<String> received = events(response.body());
    assertThat(received).hasSize(2);
    assertThat(received.getFirst()).isEqualTo(first);
    assertThat(JSON.readTree(received.getLast()).path("error").path("code").asString())
        .isEqualTo("answer_too_large");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("cut");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    assertThat(opened(line, "answer")).isEqualTo(message(PIECES.getFirst()));
  }

  @Test
  void givenTheServersOwnFraming_whenStreamed_thenEachEventsDataRelayedAsOneEvent()
      throws Exception {
    // Arrange: CRLF line ends, comments that keep the connection alive, more of them than one
    // event may be read to, and a chunk sent as two data lines
    String eric = Tokens.forUser("eric", "password");
    String first = chunk(roleAnd(PIECES.getFirst()));
    String second = chunk(content(PIECES.get(1)));
    int split = second.indexOf("\"choices\"");
    List<OpenAiStub.Event> events = new ArrayList<>();
    events.add(OpenAiStub.Event.raw("data: " + first + "\r\n\r\n"));
    String keepAlive = ": keep-alive " + "k".repeat(100) + "\r\n\r\n";
    events.add(OpenAiStub.Event.raw(keepAlive.repeat((MAX_ANSWER_BYTES + 65536) / 100)));
    events.add(
        OpenAiStub.Event.raw(
            "data:" + second.substring(0, split) + "\ndata:" + second.substring(split) + "\n\n"));
    events.add(OpenAiStub.Event.raw("data: " + DONE + "\r\n\r\n"));
    OPENAI.answer(OpenAiStub.Answer.stream(events));

    // Act
    HttpResponse<String> response = post(eric, streamBody("gpt"));

    // Assert: each event's data, its two lines kept as two, which the caller joins back
    assertThat(response.body())
        .isEqualTo(
            wire(
                List.of(
                    first,
                    second.substring(0, split) + "\ndata: " + second.substring(split),
                    DONE)));
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("answered");
    assertThat(opened(line, "answer")).isEqualTo(message(PIECES.get(0) + PIECES.get(1)));
  }

  static Stream<Arguments> failuresBeforeTheStream() {
    return Stream.of(
        arguments(
            named(
                "rejecting the request in OpenAI's format",
                OpenAiStub.Answer.of(
                    400,
                    """
                    {"error":{"message":"Invalid value for temperature","type":
                     "invalid_request_error","param":"temperature","code":"invalid_value"}}\
                    """)),
            400,
            "invalid_value",
            "upstream_error"),
        arguments(
            named(
                "refusing the catalogue's key",
                OpenAiStub.Answer.of(
                    401,
                    """
                    {"error":{"message":"Incorrect API key provided: sk-cata*********7b36.",
                     "type":"invalid_request_error","param":null,"code":"invalid_api_key"}}\
                    """)),
            502,
            "credentials_refused",
            "upstream_error"),
        arguments(
            named("failing", OpenAiStub.Answer.of(500, "{\"error\":{\"message\":\"crashed\"}}")),
            502,
            "upstream_error",
            "upstream_error"),
        arguments(
            named(
                "silent past the read timeout before its headers",
                OpenAiStub.Answer.stream(chunk(roleAnd(PIECES.getFirst())), DONE)
                    .after(READ_TIMEOUT.plusSeconds(2))),
            504,
            "timeout",
            "timeout"));
  }

  @ParameterizedTest
  @MethodSource("failuresBeforeTheStream")
  void givenAFailureBeforeTheStream_whenStreamed_thenAJsonErrorAndNoStream(
      OpenAiStub.Answer failure, int status, String code, String outcome) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    OPENAI.answer(failure);

    // Act
    HttpResponse<String> response = post(eric, streamBody("gpt"));

    // Assert: no stream was opened, so the caller gets the status and OpenAI's error object
    assertThat(response.statusCode()).isEqualTo(status);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/json");
    assertThat(JSON.readTree(response.body()).path("error").path("code").asString())
        .isEqualTo(code);
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo(outcome);
    assertThat(line.path("status").asInt()).isEqualTo(status);
    assertThat(line.path("sealed").path("parts").has("answer")).isFalse();
  }

  static Stream<Arguments> streamsUnfinished() {
    String first = chunk(content(GRANITE, PIECES.get(0)));
    String second = chunk(content(GRANITE, PIECES.get(1)));
    return Stream.of(
        arguments(
            named(
                "its connection broken off mid-stream",
                OpenAiStub.Answer.stream(first, second).brokenOff())),
        arguments(named("ended without [DONE]", OpenAiStub.Answer.stream(first, second))));
  }

  @ParameterizedTest
  @MethodSource("streamsUnfinished")
  void givenAStreamUnfinished_whenStreamed_thenAnErrorChunkAndTheLineUpstreamError(
      OpenAiStub.Answer unfinished, CapturedOutput log) throws Exception {
    // Arrange
    String eric = Tokens.forUser("eric", "password");
    OLLAMA.answer(unfinished);
    List<String> received = new ArrayList<>();

    // Act
    SseException failed = streamedUntilItFails(eric, question("granite"), received);

    // Assert
    assertThat(received).containsExactly(PIECES.get(0), PIECES.get(1));
    assertThat(failed.type()).hasValue("server_error");
    assertThat(failed.code()).hasValue("upstream_error");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("upstream_error");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    assertThat(opened(line, "answer")).isEqualTo(message(PIECES.get(0) + PIECES.get(1)));
    assertThat(log.getAll()).contains("gateway model granite").doesNotContain(PIECES.get(1));
  }

  @Test
  void givenAnErrorChunkFromTheServer_whenStreamed_thenRelayedAsWrittenAndTheLineUpstreamError(
      CapturedOutput log) throws Exception {
    // Arrange: the server's error mid-stream, in its own words, then what it would send after
    String eric = Tokens.forUser("eric", "password");
    String said = "The walrus runner is overloaded";
    String first = chunk(roleAnd(PIECES.getFirst()));
    String error =
        "{\"error\": {\"message\":\"%s\",\"type\":\"server_error\",\"param\":null,\"code\":null}}"
            .formatted(said);
    OPENAI.answer(OpenAiStub.Answer.stream(first, error, chunk(content(PIECES.get(1))), DONE));

    // Act
    HttpResponse<String> response = post(eric, streamBody("gpt"));

    // Assert: the caller, whose question the error answers, gets it as written; the stream ends
    // with it; the log and the line keep none of its words
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).isEqualTo(wire(List.of(first, error)));
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("upstream_error");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    assertThat(opened(line, "answer")).isEqualTo(message(PIECES.getFirst()));
    assertThat(log.getAll()).contains("gateway model gpt").doesNotContain(said);
  }

  static Stream<Arguments> chunksUnreadable() {
    return Stream.of(
        arguments(named("no JSON", "{\"choices\":[{\"index\":0,\"delta\":")),
        arguments(
            named(
                "tool calls that are no list",
                chunk("{\"tool_calls\":{\"index\":0,\"id\":\"call_1\",\"type\":\"function\"}}"))),
        arguments(named("content that is no text", chunk("{\"content\":42}"))));
  }

  @ParameterizedTest
  @MethodSource("chunksUnreadable")
  void givenAChunkTheGatewayCannotRead_whenStreamed_thenNotRelayedAnErrorChunkAndUpstreamError(
      String unreadable) throws Exception {
    // Arrange: a chunk the caller's client could not read either, and the line could not record
    String eric = Tokens.forUser("eric", "password");
    String first = chunk(roleAnd(PIECES.getFirst()));
    OPENAI.answer(OpenAiStub.Answer.stream(first, unreadable, chunk(content(PIECES.get(1))), DONE));

    // Act
    HttpResponse<String> response = post(eric, streamBody("gpt"));

    // Assert: what came before it, then the gateway's error, and nothing after
    List<String> received = events(response.body());
    assertThat(received).hasSize(2);
    assertThat(received.getFirst()).isEqualTo(first);
    assertThat(JSON.readTree(received.getLast()).path("error").path("code").asString())
        .isEqualTo("upstream_error");
    JsonNode line = answerLine();
    assertThat(line.path("outcome").asString()).isEqualTo("upstream_error");
    assertThat(line.path("status").asInt()).isEqualTo(200);
    assertThat(opened(line, "answer")).isEqualTo(message(PIECES.getFirst()));
  }

  /** A whole stream of {@link #PIECES}, as the upstream's server writes one, counts 21 and 7. */
  private static List<String> answered(Upstream upstream) {
    List<String> events = new ArrayList<>();
    if (!upstream.roleInEveryChunk()) {
      events.add(chunk("{\"role\":\"assistant\",\"content\":\"\",\"refusal\":null}"));
    }
    PIECES.forEach(piece -> events.add(chunk(content(upstream, piece))));
    events.add(chunk(upstream.roleInEveryChunk() ? roleAnd("") : "{}", "\"stop\""));
    events.add(usage(21, 7));
    events.add(DONE);
    return events;
  }

  /** A {@code chat.completion.chunk} of one choice with this delta, still going. */
  private static String chunk(String delta) {
    return chunk(delta, "null");
  }

  private static String chunk(String delta, String finishReason) {
    return "{\"id\":\"chatcmpl-7f3a\",\"object\":\"chat.completion.chunk\",\"created\":1764840000,"
        + "\"model\":\"served-model\",\"choices\":[{\"index\":0,\"delta\":"
        + delta
        + ",\"finish_reason\":"
        + finishReason
        + "}]}";
  }

  /** The usage chunk the servers send last when asked for the counts: no choice. */
  private static String usage(int prompt, int completion) {
    return ("{\"id\":\"chatcmpl-7f3a\",\"object\":\"chat.completion.chunk\",\"created\":1764840000,"
            + "\"model\":\"served-model\",\"choices\":[],\"usage\":{\"prompt_tokens\":%d,"
            + "\"completion_tokens\":%d,\"total_tokens\":%d}}")
        .formatted(prompt, completion, prompt + completion);
  }

  private static String content(String text) {
    return JSON.writeValueAsString(Map.of("content", text));
  }

  private static String content(Upstream upstream, String text) {
    return upstream.roleInEveryChunk() ? roleAnd(text) : content(text);
  }

  private static String roleAnd(String text) {
    ObjectNode delta = JSON.createObjectNode().put("role", "assistant").put("content", text);
    return JSON.writeValueAsString(delta);
  }

  /** A delta of one tool call's piece, as OpenAI streams it: id, type and name in its first. */
  private static String toolCall(int index, String id, String name, String arguments) {
    ObjectNode delta = JSON.createObjectNode();
    ObjectNode call = delta.putArray("tool_calls").addObject().put("index", index);
    if (id != null) call.put("id", id).put("type", "function");
    ObjectNode function = call.putObject("function");
    if (name != null) function.put("name", name);
    function.put("arguments", arguments);
    return JSON.writeValueAsString(delta);
  }

  private static JsonNode message(String content) {
    return JSON.createObjectNode().put("role", "assistant").put("content", content);
  }

  /** The events as the caller's connection carries them: {@code data: <payload>} each. */
  private static String wire(List<String> payloads) {
    return payloads.stream()
        .map(payload -> "data: " + payload + "\n\n")
        .collect(Collectors.joining());
  }

  /** The payloads of the events of a body read raw, in order. */
  private static List<String> events(String body) {
    assertThat(body).startsWith("data: ").endsWith("\n\n");
    return Arrays.stream(body.split("\n\n"))
        .map(event -> {
          assertThat(event).startsWith("data: ");
          return event.substring("data: ".length());
        })
        .toList();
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

  private static ChatCompletionFunctionTool tool(String name) {
    return ChatCompletionFunctionTool.builder()
        .function(FunctionDefinition.builder().name(name).build())
        .build();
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

  /** A streamed request's body, its bytes the test's own. */
  private static String streamBody(String model) {
    return "{\"model\":\"%s\",\"messages\":[{\"role\":\"user\",\"content\":\"%s\"}],\"stream\":true}"
        .formatted(model, QUESTION);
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
            Duration.ofSeconds(30),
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

  /** A completion whose bytes the test chooses, read raw, with the person's token. */
  private HttpResponse<String> post(String token, String body) {
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(URI.create(baseUrl() + "/chat/completions")), token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build());
  }

  private String baseUrl() {
    return "http://localhost:"
        + port
        + "/v1/spaces/hr-acme/airlocks/forward-models/versions/v1/openai/v1";
  }

  private static Path podDir() {
    try {
      Path pod = Files.createTempDirectory("gateway-stream-pod");
      Files.writeString(pod.resolve("token"), "the-ingest-token\n");
      return pod;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
