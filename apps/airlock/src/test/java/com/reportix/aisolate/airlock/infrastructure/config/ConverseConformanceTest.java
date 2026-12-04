package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.support.ConverseStub;
import com.reportix.aisolate.airlock.support.ConverseStub.Answer;
import io.micrometer.observation.ObservationRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code conformance/cases/llm/converse.json}: the Converse request the loop's messages become, and
 * what is read of Converse's answer, against {@link ConverseStub}, shared with the Python airlock.
 * The Java runtime produced the file's expected values, so the other runtime sends and reads
 * exactly what this one does.
 */
class ConverseConformanceTest {

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final JsonNode FILE = read("llm", "converse.json");

  /** The answer format's schema, before Bedrock's adaptation. */
  private static final String ANSWER_FORMAT_SCHEMA =
      read("prompts", "airlock.json").path("ANSWER_FORMAT_SCHEMA").asString();

  private final ConverseStub stub = ConverseStub.start();

  @AfterEach
  void stop() {
    stub.close();
  }

  static Stream<Arguments> requests() {
    return cases("requests");
  }

  static Stream<Arguments> answers() {
    return cases("answers");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requests")
  void givenTheLoopsMessages_whenSentToBedrock_thenThePathAndTheBodyOfTheCase(JsonNode c) {
    // Arrange: the stub's answer only ends the call; the request is what the case pins
    stub.answer(Answer.text("Twelve days."));
    ChatModel model = llm(c.path("model").asString(FILE.path("entry").path("model").asString()));
    ChatClient.ChatClientRequestSpec request = client(model).prompt().messages(messages(c));
    if (c.has("tools")) {
      request = request.toolCallbacks(tools(c.path("tools")));
    }
    if ("answer_format".equals(c.path("schema").asString(null))) {
      // As the loop's format request asks
      request =
          request.options(
              ((StructuredOutputChatOptions) model.getOptions())
                  .mutate()
                  .outputSchema(ANSWER_FORMAT_SCHEMA));
    }

    // Act
    request.call().chatResponse();

    // Assert
    assertThat(stub.requests()).hasSize(1);
    ConverseStub.Request sent = stub.requests().getFirst();
    JsonNode expect = c.path("expect");
    assertThat(expect.isObject())
        .as("no expect; Java sent path %s body %s", sent.rawPath(), sent.body())
        .isTrue();
    assertThat(sent.method()).isEqualTo("POST");
    assertThat(sent.rawPath()).isEqualTo(expect.path("path").asString());
    assertThat(JSON.readTree(sent.body())).isEqualTo(expect.path("body"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answers")
  void givenConversesAnswer_whenRead_thenTheTextToolCallsAndTokensOfTheCase(JsonNode c) {
    // Arrange
    stub.answer(Answer.ok(JSON.writeValueAsString(c.path("body"))));
    ChatModel model = llm(FILE.path("entry").path("model").asString());

    // Act: the model alone, as the advisor reads it; the chat client would run the tool it calls
    ChatResponse reply = model.call(new Prompt("How many holidays has Elena left?"));

    // Assert
    JsonNode read = readOf(reply);
    JsonNode expect = c.path("expect");
    assertThat(expect.isObject()).as("no expect; Java read %s", read).isTrue();
    assertThat(read).isEqualTo(expect);
  }

  @Test
  void givenTheAnswerFormat_whenClosed_thenTheCasesAdaptedSchema() {
    // Arrange: the answer format's schema, ANSWER_FORMAT_SCHEMA, read from the prompts' file

    // Act
    String closed = BedrockClient.closedSchema(ANSWER_FORMAT_SCHEMA);

    // Assert
    assertThat(FILE.has("adapted_schema")).as("no adapted_schema; Java closed %s", closed).isTrue();
    assertThat(closed).isEqualTo(FILE.path("adapted_schema").asString());
  }

  /**
   * The file's entry on the stub, with {@code model}; its keys sign, and the signature is not
   * compared.
   */
  private ChatModel llm(String model) {
    JsonNode entry = FILE.path("entry");
    LlmCatalog.Entry onStub =
        new LlmCatalog.Entry(
            entry.path("id").asString(),
            "bedrock",
            stub.url(),
            model,
            null,
            "AKIDEXAMPLE",
            "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
            entry.path("region").asString());
    AwsCredentialsProvider keys =
        StaticCredentialsProvider.create(
            AwsBasicCredentials.create(onStub.accessKeyId(), onStub.secretAccessKey()));
    return new BedrockLlm(onStub, keys, ObservationRegistry.NOOP, Duration.ofSeconds(10))
        .chatModel();
  }

  /** The chat client the agent loop builds, its tool-calling advisor included. */
  private static ChatClient client(ChatModel model) {
    return ChatClient.builder(
            model,
            ObservationRegistry.NOOP,
            null,
            null,
            ToolCallingAdvisor.builder().toolCallingManager(ToolCallingManager.builder().build()))
        .build();
  }

  /**
   * The case's neutral messages as Spring AI's: a run of tool messages is one {@link
   * ToolResponseMessage}, as the advisor builds it, each answering the previous assistant's calls
   * in order.
   */
  private static List<Message> messages(JsonNode c) {
    List<Message> messages = new ArrayList<>();
    List<AssistantMessage.ToolCall> calls = List.of();
    List<ToolResponseMessage.ToolResponse> results = new ArrayList<>();
    for (JsonNode message : c.path("messages")) {
      String role = message.path("role").asString();
      String content = message.path("content").asString();
      if (!"tool".equals(role) && !results.isEmpty()) {
        messages.add(ToolResponseMessage.builder().responses(List.copyOf(results)).build());
        results.clear();
      }
      switch (role) {
        case "system" -> messages.add(new SystemMessage(content));
        case "user" -> messages.add(new UserMessage(content));
        case "assistant" -> {
          calls =
              message
                  .path("tool_calls")
                  .valueStream()
                  .map(call ->
                      new AssistantMessage.ToolCall(
                          call.path("id").asString(),
                          "function",
                          call.path("name").asString(),
                          JSON.writeValueAsString(call.path("arguments"))))
                  .toList();
          messages.add(AssistantMessage.builder().content(content).toolCalls(calls).build());
        }
        case "tool" -> {
          AssistantMessage.ToolCall answered = calls.get(results.size());
          results.add(
              new ToolResponseMessage.ToolResponse(
                  answered.id(), message.path("name").asString(), content));
        }
        default -> throw new IllegalArgumentException(role);
      }
    }
    if (!results.isEmpty()) {
      messages.add(ToolResponseMessage.builder().responses(List.copyOf(results)).build());
    }
    return messages;
  }

  /** Tool callbacks whose definitions alone are read: the stub's answer calls none. */
  private static List<ToolCallback> tools(JsonNode tools) {
    return tools
        .valueStream()
        .map(tool ->
            (ToolCallback)
                new ToolCallback() {
                  @Override
                  public ToolDefinition getToolDefinition() {
                    return ToolDefinition.builder()
                        .name(tool.path("name").asString())
                        .description(tool.path("description").asString())
                        .inputSchema(tool.path("input_schema").asString())
                        .build();
                  }

                  @Override
                  public String call(String input) {
                    throw new UnsupportedOperationException("the case's tools are never called");
                  }
                })
        .toList();
  }

  /**
   * What the loop reads of a reply: its text, its tool calls and its tokens. No text reads as an
   * empty one, as the exchange reads a missing draft.
   */
  private static JsonNode readOf(ChatResponse reply) {
    AssistantMessage said = reply.getResult().getOutput();
    ObjectNode read = JSON.createObjectNode();
    read.put("text", said.getText() == null ? "" : said.getText());
    ArrayNode calls = read.putArray("tool_calls");
    said.getToolCalls()
        .forEach(call ->
            calls
                .addObject()
                .put("id", call.id())
                .put("name", call.name())
                .set("arguments", JSON.readTree(call.arguments())));
    read.put("input_tokens", reply.getMetadata().getUsage().getPromptTokens());
    read.put("output_tokens", reply.getMetadata().getUsage().getCompletionTokens());
    return read;
  }

  private static Stream<Arguments> cases(String list) {
    return FILE.path(list).valueStream().map(c -> arguments(named(c.path("id").asString(), c)));
  }

  private static JsonNode read(String dir, String file) {
    String root = System.getProperty("aisolate.conformance.dir");
    if (root == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(root, dir, file).toFile());
  }
}
