package com.reportix.aisolate.airlock.infrastructure.gateway;

import com.reportix.aisolate.airlock.domain.gateway.GatewayRequest;
import com.reportix.aisolate.airlock.infrastructure.config.BedrockClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.services.bedrockruntime.model.AnyToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.AutoToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlockDelta;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlockDeltaEvent;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlockStartEvent;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamMetadataEvent;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamRequest;
import software.amazon.awssdk.services.bedrockruntime.model.InferenceConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.JsonSchemaDefinition;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.MessageStartEvent;
import software.amazon.awssdk.services.bedrockruntime.model.MessageStopEvent;
import software.amazon.awssdk.services.bedrockruntime.model.OutputConfig;
import software.amazon.awssdk.services.bedrockruntime.model.OutputFormat;
import software.amazon.awssdk.services.bedrockruntime.model.OutputFormatStructure;
import software.amazon.awssdk.services.bedrockruntime.model.OutputFormatType;
import software.amazon.awssdk.services.bedrockruntime.model.SpecificToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.TokenUsage;
import software.amazon.awssdk.services.bedrockruntime.model.Tool;
import software.amazon.awssdk.services.bedrockruntime.model.ToolChoice;
import software.amazon.awssdk.services.bedrockruntime.model.ToolConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.ToolInputSchema;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlockStart;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A request the gateway admitted for a Bedrock model as Converse's or ConverseStream's, and their
 * answers back as OpenAI's chat completion and its chunks (Decision 14). What Converse cannot take
 * was refused before ({@link GatewayRequest}); what OpenAI's format holds and Converse has no place
 * for is left out: a tool call's {@code index}, an assistant's null {@code refusal}, {@code audio}
 * and {@code function_call}, {@code stream} and {@code stream_options}, which the operation says.
 *
 * <p>The request: the system and developer messages are the system blocks; a message's text is one
 * text block, its parts joined, and none when blank, which Converse refuses; an assistant's tool
 * calls are its {@code toolUse} blocks in their order, each call's arguments its input; a run of
 * tool messages is one user message of their {@code toolResult} blocks; the token limit, the
 * temperature, {@code top_p} and the stop sequences are the inference configuration; the tools are
 * tool specifications, one without parameters taking an object of none, beside the tool choice:
 * {@code auto}, {@code any} for {@code required}, or the tool named; no tool, no tool
 * configuration, which Converse refuses empty; a {@code json_schema} is the output configuration,
 * its schema as {@link BedrockClient#closedSchema} adapts it for the airlock's own Bedrock models.
 *
 * <p>The answer: the text blocks joined as the content, null without one; each {@code toolUse} a
 * tool call, its input's compact JSON the arguments; reasoning dropped, as the Bedrock provider
 * drops it. The stop reason is the finish reason: {@code end_turn} and {@code stop_sequence} {@code
 * stop}, {@code max_tokens} and the context window exceeded {@code length}, {@code tool_use} {@code
 * tool_calls}, filtered content and a guardrail {@code content_filter}, anything else {@code stop}.
 * The input tokens count the cache's read and written, as the Bedrock provider counts them. The
 * answer names the gateway's model, never the catalogue's.
 */
final class ConverseTranslation {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  /** A call's arguments as the request was read: each key once, numbers as written. */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  /** OpenAI's function without parameters takes none: Converse needs the schema said. */
  private static final ObjectNode NO_PARAMETERS =
      NODES.objectNode().put("type", "object").set("properties", NODES.objectNode());

  private ConverseTranslation() {}

  /** Converse's request for {@code modelId}, the catalogue's Bedrock model id. */
  static ConverseRequest request(GatewayRequest request, String modelId) {
    Parts parts = Parts.of(request.body());
    return ConverseRequest.builder()
        .modelId(modelId)
        .system(parts.system())
        .messages(parts.messages())
        .inferenceConfig(parts.inference())
        .toolConfig(parts.tools())
        .outputConfig(parts.output())
        .build();
  }

  /** ConverseStream's request for {@code modelId}: the same body. */
  static ConverseStreamRequest streamRequest(GatewayRequest request, String modelId) {
    Parts parts = Parts.of(request.body());
    return ConverseStreamRequest.builder()
        .modelId(modelId)
        .system(parts.system())
        .messages(parts.messages())
        .inferenceConfig(parts.inference())
        .toolConfig(parts.tools())
        .outputConfig(parts.output())
        .build();
  }

  /**
   * Converse's answer as OpenAI's {@code chat.completion}.
   *
   * @param gatewayModelId the gateway's id of the model, which the answer names
   * @param id the answer's id, {@code chatcmpl-} and the trace id
   */
  static ObjectNode completion(ConverseResponse response, String gatewayModelId, String id) {
    ObjectNode completion =
        head(id, "chat.completion", Instant.now().getEpochSecond(), gatewayModelId);
    ObjectNode choice = completion.putArray("choices").addObject();
    choice.put("index", 0);
    Message message = response.output() == null ? null : response.output().message();
    choice.set("message", message(message == null ? List.of() : message.content()));
    choice.put("finish_reason", finishReason(response.stopReason()));
    if (response.usage() != null) {
      completion.set("usage", usage(response.usage()));
    }
    return completion;
  }

  /**
   * One stream's events as {@code chat.completion.chunk}s, in order: the role at the message's
   * start; each text delta its content; each tool use's start its tool call, numbered among the
   * calls, with its id, name and no arguments yet, and each delta of its input those arguments'
   * next piece; the message's stop the finish reason; the metadata the chunk of the token counts,
   * no choice. Reasoning and the rest are no chunk.
   */
  static final class Chunks {

    private final String model;
    private final String id;
    private final long created = Instant.now().getEpochSecond();

    /** Each tool use's content block, and its place among the calls. */
    private final Map<Integer, Integer> calls = new HashMap<>();

    /**
     * @param gatewayModelId the gateway's id of the model, which each chunk names
     * @param id the answer's id, {@code chatcmpl-} and the trace id
     */
    Chunks(String gatewayModelId, String id) {
      this.model = gatewayModelId;
      this.id = id;
    }

    /** The chunks of one event: none or one. */
    List<ObjectNode> of(ConverseStreamOutput event) {
      return switch (event) {
        case MessageStartEvent start ->
            List.of(chunk(NODES.objectNode().put("role", "assistant"), null));
        case ContentBlockStartEvent start when toolUse(start) != null -> {
          ToolUseBlockStart tool = toolUse(start);
          ObjectNode call = callAt(start.contentBlockIndex());
          call.put("id", tool.toolUseId()).put("type", "function");
          call.putObject("function").put("name", tool.name()).put("arguments", "");
          yield List.of(chunk(calls(call), null));
        }
        case ContentBlockDeltaEvent delta when delta.delta() != null -> delta(delta);
        case MessageStopEvent stop ->
            List.of(chunk(NODES.objectNode(), finishReason(stop.stopReason())));
        case ConverseStreamMetadataEvent metadata when metadata.usage() != null -> {
          ObjectNode chunk = head(id, "chat.completion.chunk", created, model);
          chunk.putArray("choices");
          chunk.set("usage", usage(metadata.usage()));
          yield List.of(chunk);
        }
        default -> List.of();
      };
    }

    private List<ObjectNode> delta(ContentBlockDeltaEvent event) {
      ContentBlockDelta delta = event.delta();
      if (delta.text() != null) {
        return List.of(chunk(NODES.objectNode().put("content", delta.text()), null));
      }
      if (delta.toolUse() != null) {
        ObjectNode call = callAt(event.contentBlockIndex());
        call.putObject("function").put("arguments", delta.toolUse().input());
        return List.of(chunk(calls(call), null));
      }
      // Reasoning, and what a text model does not write
      return List.of();
    }

    /** A tool call's piece, numbered by its content block's place among the tool uses. */
    private ObjectNode callAt(Integer contentBlock) {
      int index = calls.computeIfAbsent(contentBlock, block -> calls.size());
      return NODES.objectNode().put("index", index);
    }

    private static ObjectNode calls(ObjectNode call) {
      ObjectNode delta = NODES.objectNode();
      delta.putArray("tool_calls").add(call);
      return delta;
    }

    private ObjectNode chunk(ObjectNode delta, String finishReason) {
      ObjectNode chunk = head(id, "chat.completion.chunk", created, model);
      ObjectNode choice = chunk.putArray("choices").addObject();
      choice.put("index", 0);
      choice.set("delta", delta);
      choice.put("finish_reason", finishReason);
      return chunk;
    }

    private static ToolUseBlockStart toolUse(ContentBlockStartEvent start) {
      return start.start() == null ? null : start.start().toolUse();
    }
  }

  /** What both operations' requests hold. */
  private record Parts(
      List<SystemContentBlock> system,
      List<Message> messages,
      InferenceConfiguration inference,
      ToolConfiguration tools,
      OutputConfig output) {

    static Parts of(ObjectNode body) {
      List<SystemContentBlock> system = new ArrayList<>();
      List<Message> messages = new ArrayList<>();
      // The results of a run of tool messages, one user message once the run ends
      List<ContentBlock> results = new ArrayList<>();
      for (JsonNode message : body.get("messages")) {
        String role = message.get("role").stringValue();
        if ("tool".equals(role)) {
          results.add(
              ContentBlock.fromToolResult(
                  ToolResultBlock.builder()
                      .toolUseId(message.get("tool_call_id").stringValue())
                      .content(toolResult(message.get("content")))
                      .build()));
          continue;
        }
        if (!results.isEmpty()) {
          messages.add(message(ConversationRole.USER, results));
          results = new ArrayList<>();
        }
        switch (role) {
          case "system", "developer" ->
              texts(message.get("content"))
                  .forEach(text -> system.add(SystemContentBlock.fromText(text)));
          case "assistant" -> {
            List<ContentBlock> blocks = textBlocks(message.get("content"));
            JsonNode calls = message.get("tool_calls");
            if (calls != null && calls.isArray()) {
              calls.forEach(call -> blocks.add(toolUse(call)));
            }
            messages.add(message(ConversationRole.ASSISTANT, blocks));
          }
          default ->
              messages.add(message(ConversationRole.USER, textBlocks(message.get("content"))));
        }
      }
      if (!results.isEmpty()) {
        messages.add(message(ConversationRole.USER, results));
      }
      return new Parts(
          system.isEmpty() ? null : system, messages, inference(body), tools(body), output(body));
    }

    private static Message message(ConversationRole role, List<ContentBlock> content) {
      return Message.builder().role(role).content(content).build();
    }

    /** A text block for each of the content's texts. */
    private static List<ContentBlock> textBlocks(JsonNode content) {
      List<ContentBlock> blocks = new ArrayList<>();
      texts(content).forEach(text -> blocks.add(ContentBlock.fromText(text)));
      return blocks;
    }

    /**
     * A content's texts as the caller split them: the string, or each text part on its own, since
     * joined they would run together ({@code Hello} and {@code world} read {@code Helloworld}) and
     * Converse takes several text blocks in one message. A blank one is left out, which Converse
     * refuses; none when null.
     */
    private static List<String> texts(JsonNode content) {
      List<String> texts = new ArrayList<>();
      if (content == null || content.isNull()) {
        return texts;
      }
      if (content.isString()) {
        texts.add(content.stringValue());
      } else {
        content.forEach(part -> texts.add(part.get("text").stringValue()));
      }
      texts.removeIf(String::isBlank);
      return texts;
    }

    /**
     * A tool result's texts, each a block of its own; a result with no text but blank is sent as it
     * came, one block, since a tool result holds at least one.
     */
    private static List<ToolResultContentBlock> toolResult(JsonNode content) {
      List<String> texts = texts(content);
      if (texts.isEmpty()) {
        StringBuilder blank = new StringBuilder();
        if (content.isString()) {
          blank.append(content.stringValue());
        } else {
          content.forEach(part -> blank.append(part.get("text").stringValue()));
        }
        texts.add(blank.toString());
      }
      return texts.stream().map(ToolResultContentBlock::fromText).toList();
    }

    private static ContentBlock toolUse(JsonNode call) {
      JsonNode function = call.get("function");
      JsonNode arguments = JSON.readTree(function.get("arguments").stringValue());
      if (!arguments.isObject()) {
        throw new IllegalArgumentException("a tool call's arguments are no JSON object");
      }
      return ContentBlock.fromToolUse(
          ToolUseBlock.builder()
              .toolUseId(call.get("id").stringValue())
              .name(function.get("name").stringValue())
              .input(JsonDocuments.toDocument(arguments))
              .build());
    }

    private static InferenceConfiguration inference(ObjectNode body) {
      JsonNode limit =
          given(body, "max_completion_tokens") != null
              ? given(body, "max_completion_tokens")
              : given(body, "max_tokens");
      JsonNode temperature = given(body, "temperature");
      JsonNode topP = given(body, "top_p");
      JsonNode stop = given(body, "stop");
      if (limit == null && temperature == null && topP == null && stop == null) {
        return null;
      }
      InferenceConfiguration.Builder inference = InferenceConfiguration.builder();
      if (limit != null) inference.maxTokens(limit.intValue());
      if (temperature != null) inference.temperature(temperature.floatValue());
      if (topP != null) inference.topP(topP.floatValue());
      if (stop != null) {
        List<String> sequences = new ArrayList<>();
        if (stop.isString()) {
          sequences.add(stop.stringValue());
        } else {
          stop.forEach(sequence -> sequences.add(sequence.stringValue()));
        }
        inference.stopSequences(sequences);
      }
      return inference.build();
    }

    private static ToolConfiguration tools(ObjectNode body) {
      JsonNode tools = given(body, "tools");
      if (tools == null || tools.isEmpty()) {
        return null;
      }
      List<Tool> specifications = new ArrayList<>();
      for (JsonNode tool : tools) {
        JsonNode function = tool.get("function");
        JsonNode description = given(function, "description");
        JsonNode parameters = given(function, "parameters");
        specifications.add(
            Tool.fromToolSpec(
                ToolSpecification.builder()
                    .name(function.get("name").stringValue())
                    .description(description == null ? null : description.stringValue())
                    .inputSchema(
                        ToolInputSchema.fromJson(
                            JsonDocuments.toDocument(
                                parameters == null ? NO_PARAMETERS : parameters)))
                    .build()));
      }
      JsonNode choice = given(body, "tool_choice");
      return ToolConfiguration.builder()
          .tools(specifications)
          .toolChoice(choice == null ? null : toolChoice(choice))
          .build();
    }

    private static ToolChoice toolChoice(JsonNode choice) {
      if (choice.isObject()) {
        return ToolChoice.fromTool(
            SpecificToolChoice.builder()
                .name(choice.get("function").get("name").stringValue())
                .build());
      }
      return switch (choice.stringValue()) {
        case "auto" -> ToolChoice.fromAuto(AutoToolChoice.builder().build());
        case "required" -> ToolChoice.fromAny(AnyToolChoice.builder().build());
        default -> throw new IllegalArgumentException("a tool choice Converse cannot take");
      };
    }

    private static OutputConfig output(ObjectNode body) {
      JsonNode format = given(body, "response_format");
      if (format == null || !"json_schema".equals(format.get("type").stringValue())) {
        return null;
      }
      JsonNode schema = format.get("json_schema");
      JsonNode description = given(schema, "description");
      return OutputConfig.builder()
          .textFormat(
              OutputFormat.builder()
                  .type(OutputFormatType.JSON_SCHEMA)
                  .structure(
                      OutputFormatStructure.builder()
                          .jsonSchema(
                              JsonSchemaDefinition.builder()
                                  .schema(
                                      BedrockClient.closedSchema(
                                          JSON.writeValueAsString(schema.get("schema"))))
                                  .name(schema.get("name").stringValue())
                                  .description(
                                      description == null ? null : description.stringValue())
                                  .build())
                          .build())
                  .build())
          .build();
    }

    /** The field when present and not null: a field set to null counts as absent. */
    private static JsonNode given(JsonNode object, String key) {
      JsonNode value = object.get(key);
      return value == null || value.isNull() ? null : value;
    }
  }

  /** The fields a completion and its chunks begin with. */
  private static ObjectNode head(String id, String object, long created, String model) {
    return NODES
        .objectNode()
        .put("id", id)
        .put("object", object)
        .put("created", created)
        .put("model", model);
  }

  private static ObjectNode message(List<ContentBlock> content) {
    StringBuilder text = null;
    ArrayNode calls = NODES.arrayNode();
    for (ContentBlock block : content) {
      if (block.text() != null) {
        text = (text == null ? new StringBuilder() : text).append(block.text());
      } else if (block.toolUse() != null) {
        calls.add(toolCall(block.toolUse()));
      }
      // Reasoning, and what a text model does not write, is no part of the answer
    }
    ObjectNode message = NODES.objectNode().put("role", "assistant");
    message.put("content", text == null ? null : text.toString());
    if (!calls.isEmpty()) {
      message.set("tool_calls", calls);
    }
    return message;
  }

  private static ObjectNode toolCall(ToolUseBlock toolUse) {
    ObjectNode call = NODES.objectNode().put("id", toolUse.toolUseId()).put("type", "function");
    call.putObject("function")
        .put("name", toolUse.name())
        .put(
            "arguments",
            toolUse.input() == null
                ? "{}"
                : JSON.writeValueAsString(JsonDocuments.toJson(toolUse.input())));
    return call;
  }

  private static String finishReason(StopReason reason) {
    if (reason == null) {
      return "stop";
    }
    return switch (reason) {
      case MAX_TOKENS, MODEL_CONTEXT_WINDOW_EXCEEDED -> "length";
      case TOOL_USE -> "tool_calls";
      case CONTENT_FILTERED, GUARDRAIL_INTERVENED -> "content_filter";
      default -> "stop";
    };
  }

  /** OpenAI's counts: the input with the cache's read and written, the output, their sum. */
  private static ObjectNode usage(TokenUsage usage) {
    int prompt =
        count(usage.inputTokens())
            + count(usage.cacheReadInputTokens())
            + count(usage.cacheWriteInputTokens());
    int completion = count(usage.outputTokens());
    return NODES
        .objectNode()
        .put("prompt_tokens", prompt)
        .put("completion_tokens", completion)
        .put("total_tokens", prompt + completion);
  }

  private static int count(Integer tokens) {
    return tokens == null ? 0 : tokens;
  }
}
