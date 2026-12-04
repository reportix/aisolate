package com.reportix.aisolate.airlock.infrastructure.gateway;

import static com.reportix.aisolate.config.AirlockVersionDocument.BEDROCK;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.gateway.GatewayRequest;
import com.reportix.aisolate.airlock.infrastructure.config.BedrockClient;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.core.SdkField;
import software.amazon.awssdk.core.SdkNumber;
import software.amazon.awssdk.core.SdkPojo;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.protocol.MarshallLocation;
import software.amazon.awssdk.core.util.SdkAutoConstructList;
import software.amazon.awssdk.core.util.SdkAutoConstructMap;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlockDelta;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlockStart;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseOutput;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseStreamOutput;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.ReasoningContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ReasoningContentBlockDelta;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.TokenUsage;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlockDelta;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlockStart;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Decision 14: a checked request as Converse's and ConverseStream's, and their answers back as
 * OpenAI's. A request is compared as the SDK would write it on the wire, its fields by their JSON
 * names; what Decision 13 refuses for Bedrock never reaches the translation (GatewayRequestTest).
 */
class ConverseTranslationTest {

  /** The catalogue's Bedrock model id, which the request is sent to. */
  static final String MODEL = "eu.amazon.nova-pro-v1:0";

  /** The gateway's id of the model, which its answers name. */
  static final String GATEWAY_MODEL = "nova";

  static final String ID = "chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736";

  /** Numbers as written, so that {@code 0.70} compares as {@code 0.70}. */
  static final JsonMapper EXACT =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  static final String HELLO = "'messages':[{'role':'user','content':'Hello'}]";

  static final String FIND_ROOMS =
      "{'type':'function','function':{'name':'find_rooms','description':'Free rooms in a wing',"
          + "'parameters':{'type':'object','properties':{'wing':{'type':'string'}},"
          + "'required':['wing']}}}";

  static final String BOOK = "{'type':'function','function':{'name':'book'}}";

  static final String TOOLS = "'tools':[" + FIND_ROOMS + "," + BOOK + "]";

  /** {@link #TOOLS} as Converse's: a tool without parameters takes an object of none. */
  static final String TOOL_SPECS =
      "'tools':[{'toolSpec':{'name':'find_rooms','description':'Free rooms in a wing',"
          + "'inputSchema':{'json':{'type':'object','properties':{'wing':{'type':'string'}},"
          + "'required':['wing']}}}},{'toolSpec':{'name':'book','inputSchema':{'json':"
          + "{'type':'object','properties':{}}}}}]";

  static final String HELLO_SENT = "'messages':[{'role':'user','content':[{'text':'Hello'}]}]";

  /** An assistant's call of find_rooms, its arguments a JSON object written in a JSON string. */
  static final String CALL_FIND_ROOMS =
      "{'id':'call_b','type':'function','function':{'name':'find_rooms',"
          + "'arguments':'{\\'wing\\':\\'north\\'}'}}";

  static final String TOOL_USE_FIND_ROOMS =
      "{'toolUse':{'toolUseId':'call_b','name':'find_rooms','input':{'wing':'north'}}}";

  static final String QUESTION = "{'role':'user','content':'Which room is free?'}";

  static final String QUESTION_SENT = "{'role':'user','content':[{'text':'Which room is free?'}]}";

  static Stream<Arguments> requests() {
    return Stream.of(
        arguments(named("a user message", HELLO), HELLO_SENT),
        arguments(
            named(
                "system and developer messages as the system blocks",
                "'messages':[{'role':'system','content':'Be brief.'},"
                    + "{'role':'developer','content':[{'type':'text','text':'In '},"
                    + "{'type':'text','text':'English.'}]},{'role':'user','content':'Hello'}]"),
            "'system':[{'text':'Be brief.'},{'text':'In '},{'text':'English.'}]," + HELLO_SENT),
        arguments(
            named(
                "a user message's text parts, each a text block of its own",
                "'messages':[{'role':'user','content':[{'type':'text','text':'Hello'},"
                    + "{'type':'text','text':'world'}]}]"),
            "'messages':[{'role':'user','content':[{'text':'Hello'},{'text':'world'}]}]"),
        arguments(
            named(
                "a blank text part among others: no block of its own",
                "'messages':[{'role':'user','content':[{'type':'text','text':'Which room '},"
                    + "{'type':'text','text':' '},{'type':'text','text':'is free?'}]},"
                    + "{'role':'assistant','content':[{'type':'text','text':''},"
                    + "{'type':'text','text':'Kestrel.'}]}]"),
            "'messages':[{'role':'user','content':[{'text':'Which room '},{'text':'is free?'}]},"
                + "{'role':'assistant','content':[{'text':'Kestrel.'}]}]"),
        arguments(
            named(
                "a conversation, two user messages in a row kept two",
                "'messages':[{'role':'user','content':'Hello'},"
                    + "{'role':'assistant','content':'Hi.'},{'role':'user','content':'Hm.'},"
                    + QUESTION
                    + "]"),
            "'messages':[{'role':'user','content':[{'text':'Hello'}]},"
                + "{'role':'assistant','content':[{'text':'Hi.'}]},"
                + "{'role':'user','content':[{'text':'Hm.'}]},"
                + QUESTION_SENT
                + "]"),
        arguments(
            named(
                "a tool round trip: the tool uses in the order of the calls, and both results of"
                    + " two tool messages in one user message",
                "'messages':["
                    + QUESTION
                    + ",{'role':'assistant','content':'Let me look.','tool_calls':["
                    + CALL_FIND_ROOMS
                    + ",{'id':'call_a','type':'function','function':{'name':'book',"
                    + "'arguments':'{\\'room\\':\\'Kestrel\\',\\'floor\\':2,\\'ratio\\':0.70}'}}]},"
                    + "{'role':'tool','tool_call_id':'call_b','content':'Kestrel'},"
                    + "{'role':'tool','tool_call_id':'call_a','content':[{'type':'text',"
                    + "'text':'Booked'},{'type':'text','text':' for you'}]},"
                    + "{'role':'user','content':'Thanks.'}],"
                    + TOOLS),
            "'messages':["
                + QUESTION_SENT
                + ",{'role':'assistant','content':[{'text':'Let me look.'},"
                + TOOL_USE_FIND_ROOMS
                + ",{'toolUse':{'toolUseId':'call_a','name':'book','input':{'room':'Kestrel',"
                + "'floor':2,'ratio':0.70}}}]},"
                + "{'role':'user','content':[{'toolResult':{'toolUseId':'call_b','content':"
                + "[{'text':'Kestrel'}]}},{'toolResult':{'toolUseId':'call_a','content':"
                + "[{'text':'Booked'},{'text':' for you'}]}}]},"
                + "{'role':'user','content':[{'text':'Thanks.'}]}],"
                + "'toolConfig':{"
                + TOOL_SPECS
                + "}"),
        arguments(
            named("content null beside tool calls: no text block", roundTrip("null")),
            roundTripSent()),
        arguments(
            named("content empty beside tool calls: no text block", roundTrip("''")),
            roundTripSent()),
        arguments(
            named(
                "content of a blank text part beside tool calls: no text block",
                roundTrip("[{'type':'text','text':' '}]")),
            roundTripSent()),
        arguments(
            named(
                "what OpenAI's clients write back: the call's index, refusal, audio and"
                    + " function_call null, and annotations empty, have no place",
                "'messages':["
                    + QUESTION
                    + ",{'role':'assistant','content':null,'refusal':null,'audio':null,"
                    + "'annotations':[],"
                    + "'function_call':null,'tool_calls':[{'id':'call_b','index':0,"
                    + "'type':'function','function':{'name':'find_rooms',"
                    + "'arguments':'{\\'wing\\':\\'north\\'}'}}]},"
                    + "{'role':'tool','tool_call_id':'call_b','content':'Kestrel'}],"
                    + TOOLS),
            roundTripSent()),
        arguments(named("an empty tool list: no toolConfig", HELLO + ",'tools':[]"), HELLO_SENT),
        arguments(
            named("tool_choice auto with no tools: no toolConfig", HELLO + ",'tool_choice':'auto'"),
            HELLO_SENT),
        arguments(
            named(
                "tool_choice auto beside an empty tool list: no toolConfig",
                HELLO + ",'tools':[],'tool_choice':'auto'"),
            HELLO_SENT),
        arguments(
            named("tools with no tool_choice", HELLO + "," + TOOLS),
            HELLO_SENT + ",'toolConfig':{" + TOOL_SPECS + "}"),
        arguments(
            named("tool_choice auto as auto", HELLO + "," + TOOLS + ",'tool_choice':'auto'"),
            HELLO_SENT + ",'toolConfig':{" + TOOL_SPECS + ",'toolChoice':{'auto':{}}}"),
        arguments(
            named("tool_choice required as any", HELLO + "," + TOOLS + ",'tool_choice':'required'"),
            HELLO_SENT + ",'toolConfig':{" + TOOL_SPECS + ",'toolChoice':{'any':{}}}"),
        arguments(
            named(
                "tool_choice a named function as that tool",
                HELLO
                    + ","
                    + TOOLS
                    + ",'tool_choice':{'type':'function','function':{'name':'book'}}"),
            HELLO_SENT
                + ",'toolConfig':{"
                + TOOL_SPECS
                + ",'toolChoice':{'tool':{'name':'book'}}}"),
        arguments(
            named("stop as a string, one stop sequence", HELLO + ",'stop':'x'"),
            HELLO_SENT + ",'inferenceConfig':{'stopSequences':['x']}"),
        arguments(
            named("stop as strings", HELLO + ",'stop':['END','STOP']"),
            HELLO_SENT + ",'inferenceConfig':{'stopSequences':['END','STOP']}"),
        arguments(
            named("max_completion_tokens as maxTokens", HELLO + ",'max_completion_tokens':64"),
            HELLO_SENT + ",'inferenceConfig':{'maxTokens':64}"),
        arguments(
            named("max_tokens as maxTokens", HELLO + ",'max_tokens':32"),
            HELLO_SENT + ",'inferenceConfig':{'maxTokens':32}"),
        arguments(
            named("temperature and top_p", HELLO + ",'temperature':0.7,'top_p':0.9"),
            HELLO_SENT + ",'inferenceConfig':{'temperature':0.7,'topP':0.9}"),
        arguments(
            named(
                "response_format text: no outputConfig",
                HELLO + ",'response_format':{'type':'text'}"),
            HELLO_SENT),
        arguments(
            named(
                "stream and stream_options: no place, the operation says it",
                HELLO + ",'stream':true,'stream_options':{'include_usage':true}"),
            HELLO_SENT),
        arguments(
            named(
                "fields set to null: absent",
                HELLO
                    + ",'tools':null,'tool_choice':null,'temperature':null,'top_p':null,"
                    + "'max_tokens':null,'stop':null,'response_format':null"),
            HELLO_SENT));
  }

  /** Each row, through Converse's request and ConverseStream's, which hold the same body. */
  static Stream<Arguments> requestsByTranslator() {
    Map<String, BiFunction<GatewayRequest, String, SdkPojo>> translators =
        Map.of(
            "Converse", ConverseTranslation::request,
            "ConverseStream", ConverseTranslation::streamRequest);
    return translators.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .flatMap(translator ->
            requests()
                .map(row -> {
                  Named<?> rest = (Named<?>) row.get()[0];
                  return arguments(
                      named(translator.getKey() + ": " + rest.getName(), translator.getValue()),
                      rest.getPayload(),
                      row.get()[1]);
                }));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsByTranslator")
  void givenACheckedRequest_whenTranslated_thenConversesBodyAsTheSdkWritesIt(
      BiFunction<GatewayRequest, String, SdkPojo> translator, String rest, String expected) {
    // Act
    SdkPojo sent = translator.apply(parse(rest), MODEL);

    // Assert: the model in the path, the rest in the body
    assertThat(
            sent.sdkFields().stream()
                .filter(field -> field.location() == MarshallLocation.PATH)
                .map(field -> (Object) field.getValueOrDefault(sent))
                .toList())
        .containsExactly(MODEL);
    assertThat(wire(sent)).isEqualTo(EXACT.readTree(json("{" + expected + "}")));
  }

  @Test
  void givenAJsonSchema_whenTranslated_thenOutputConfigHoldsClosedSchemasBytes() {
    // Arrange: objects inside objects and an array, one already open to more properties
    String schema =
        "{\"type\":\"object\",\"properties\":{\"room\":{\"type\":\"object\",\"properties\":"
            + "{\"name\":{\"type\":\"string\"}},\"additionalProperties\":true},\"floors\":"
            + "{\"type\":\"array\",\"items\":{\"type\":\"object\"}}},\"required\":[\"room\"]}";
    String rest =
        HELLO
            + ",'response_format':{'type':'json_schema','json_schema':{'name':'room',"
            + "'description':'A free room','schema':"
            + schema.replace('"', '\'')
            + ",'strict':true}}";

    // Act
    SdkPojo plain = ConverseTranslation.request(parse(rest), MODEL);
    SdkPojo streamed = ConverseTranslation.streamRequest(parse(rest), MODEL);

    // Assert: the schema the chat path sends, byte for byte, under the caller's name
    String closed = BedrockClient.closedSchema(schema);
    ObjectNode expected =
        (ObjectNode)
            EXACT.readTree(
                json(
                    "{"
                        + HELLO_SENT
                        + ",'outputConfig':{'textFormat':{'type':'json_schema','structure':"
                        + "{'jsonSchema':{'name':'room','description':'A free room'}}}}}"));
    ((ObjectNode) expected.at("/outputConfig/textFormat/structure/jsonSchema"))
        .put("schema", closed);
    assertThat(wire(plain)).isEqualTo(expected);
    assertThat(wire(streamed)).isEqualTo(expected);
  }

  static Stream<Arguments> answers() {
    return Stream.of(
        arguments(
            named("text", answer(StopReason.END_TURN, ContentBlock.fromText("Kestrel is free."))),
            "{'role':'assistant','content':'Kestrel is free.'}",
            "stop"),
        arguments(
            named(
                "text blocks joined",
                answer(
                    StopReason.END_TURN,
                    ContentBlock.fromText("Kestrel "),
                    ContentBlock.fromText("is free."))),
            "{'role':'assistant','content':'Kestrel is free.'}",
            "stop"),
        arguments(
            named(
                "a tool use beside a reasoning block, the reasoning dropped",
                answer(
                    StopReason.TOOL_USE,
                    ContentBlock.fromReasoningContent(
                        ReasoningContentBlock.fromReasoningText(
                            reasoning -> reasoning.text("The person wants a free room."))),
                    toolUse("tooluse_1", "find_rooms", "{\"wing\":\"north\"}"))),
            "{'role':'assistant','content':null,'tool_calls':[{'id':'tooluse_1',"
                + "'type':'function','function':{'name':'find_rooms',"
                + "'arguments':'{\\'wing\\':\\'north\\'}'}}]}",
            "tool_calls"),
        arguments(
            named(
                "a tool use beside Nova's text, the text kept as the Bedrock provider keeps it",
                answer(
                    StopReason.TOOL_USE,
                    ContentBlock.fromText("<thinking>Find a room.</thinking>"),
                    toolUse("tooluse_1", "find_rooms", "{\"wing\":\"north\"}"))),
            "{'role':'assistant','content':'<thinking>Find a room.</thinking>','tool_calls':"
                + "[{'id':'tooluse_1','type':'function','function':{'name':'find_rooms',"
                + "'arguments':'{\\'wing\\':\\'north\\'}'}}]}",
            "tool_calls"),
        arguments(
            named(
                "two tool uses in their order, the input's compact JSON, numbers as written",
                answer(
                    StopReason.TOOL_USE,
                    toolUse("tooluse_2", "find_rooms", "{ \"wing\" : \"north\" }"),
                    toolUse("tooluse_1", "book", "{\"room\":\"Kestrel\",\"ratio\":0.70}"))),
            "{'role':'assistant','content':null,'tool_calls':[{'id':'tooluse_2',"
                + "'type':'function','function':{'name':'find_rooms',"
                + "'arguments':'{\\'wing\\':\\'north\\'}'}},{'id':'tooluse_1','type':'function',"
                + "'function':{'name':'book','arguments':'{\\'room\\':\\'Kestrel\\',"
                + "\\'ratio\\':0.70}'}}]}",
            "tool_calls"),
        arguments(
            named("no content", answer(StopReason.END_TURN)),
            "{'role':'assistant','content':null}",
            "stop"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answers")
  void givenConversesAnswer_whenTranslated_thenAChatCompletionNamingTheGatewaysModel(
      ConverseResponse answer, String message, String finishReason) {
    // Arrange
    long before = Instant.now().getEpochSecond();

    // Act
    ObjectNode completion = ConverseTranslation.completion(answer, GATEWAY_MODEL, ID);

    // Assert: created now; the rest as OpenAI writes a completion, with the counts
    assertThat(completion.path("created").asLong())
        .isBetween(before, Instant.now().getEpochSecond());
    completion.remove("created");
    assertThat(completion)
        .isEqualTo(
            EXACT.readTree(
                json(
                    "{'id':'"
                        + ID
                        + "','object':'chat.completion','model':'nova','choices':[{'index':0,"
                        + "'message':"
                        + message
                        + ",'finish_reason':'"
                        + finishReason
                        + "'}],'usage':{'prompt_tokens':12,'completion_tokens':3,"
                        + "'total_tokens':15}}")));
  }

  static Stream<Arguments> stopReasons() {
    return Stream.of(
        arguments(StopReason.END_TURN, "stop"),
        arguments(StopReason.STOP_SEQUENCE, "stop"),
        arguments(StopReason.MAX_TOKENS, "length"),
        arguments(StopReason.MODEL_CONTEXT_WINDOW_EXCEEDED, "length"),
        arguments(StopReason.TOOL_USE, "tool_calls"),
        arguments(StopReason.CONTENT_FILTERED, "content_filter"),
        arguments(StopReason.GUARDRAIL_INTERVENED, "content_filter"),
        arguments(StopReason.MALFORMED_MODEL_OUTPUT, "stop"),
        arguments(StopReason.MALFORMED_TOOL_USE, "stop"));
  }

  @ParameterizedTest(name = "{0} as {1}")
  @MethodSource("stopReasons")
  void givenAStopReason_whenTranslated_thenItsFinishReason(StopReason reason, String finish) {
    // Act
    ObjectNode completion =
        ConverseTranslation.completion(
            answer(reason, ContentBlock.fromText("Kestrel.")), GATEWAY_MODEL, ID);
    List<ObjectNode> chunks =
        streamed(
            ConverseStreamOutput.messageStartBuilder().role(ConversationRole.ASSISTANT).build(),
            ConverseStreamOutput.messageStopBuilder().stopReason(reason).build());

    // Assert: the same, plain or streamed
    assertThat(completion.at("/choices/0/finish_reason").asString()).isEqualTo(finish);
    assertThat(chunks.getLast().at("/choices/0/finish_reason").asString()).isEqualTo(finish);
  }

  @Test
  void givenCacheTokens_whenTranslated_thenCountedAsInputAsTheBedrockProviderCountsThem() {
    // Arrange
    ConverseResponse answer =
        answer(StopReason.END_TURN, ContentBlock.fromText("Kestrel.")).toBuilder()
            .usage(
                TokenUsage.builder()
                    .inputTokens(12)
                    .outputTokens(3)
                    .totalTokens(21)
                    .cacheReadInputTokens(4)
                    .cacheWriteInputTokens(2)
                    .build())
            .build();

    // Act
    ObjectNode completion = ConverseTranslation.completion(answer, GATEWAY_MODEL, ID);
    List<ObjectNode> chunks =
        streamed(
            ConverseStreamOutput.metadataBuilder()
                .usage(answer.usage())
                .metrics(metrics -> metrics.latencyMs(120L))
                .build());

    // Assert
    JsonNode usage =
        EXACT.readTree(json("{'prompt_tokens':18,'completion_tokens':3,'total_tokens':21}"));
    assertThat(completion.get("usage")).isEqualTo(usage);
    assertThat(chunks.getLast().get("usage")).isEqualTo(usage);
  }

  static Stream<Arguments> streams() {
    ConverseStreamOutput start =
        ConverseStreamOutput.messageStartBuilder().role(ConversationRole.ASSISTANT).build();
    ConverseStreamOutput usage =
        ConverseStreamOutput.metadataBuilder()
            .usage(counts -> counts.inputTokens(12).outputTokens(3).totalTokens(15))
            .metrics(metrics -> metrics.latencyMs(120L))
            .build();
    String role = chunk("{'role':'assistant'}", null);
    String usageChunk =
        "{'id':'"
            + ID
            + "','object':'chat.completion.chunk','model':'nova','choices':[],"
            + "'usage':{'prompt_tokens':12,'completion_tokens':3,'total_tokens':15}}";
    return Stream.of(
        arguments(
            named(
                "text deltas",
                List.of(
                    start,
                    textDelta(0, "Kestrel "),
                    textDelta(0, "is free."),
                    stop(0),
                    ConverseStreamOutput.messageStopBuilder()
                        .stopReason(StopReason.END_TURN)
                        .build(),
                    usage)),
            List.of(
                role,
                chunk("{'content':'Kestrel '}", null),
                chunk("{'content':'is free.'}", null),
                chunk("{}", "stop"),
                usageChunk)),
        arguments(
            named(
                "two tool uses with partial input deltas, after text: indexes of the calls",
                List.of(
                    start,
                    textDelta(0, "Let me look."),
                    stop(0),
                    toolStart(1, "tooluse_1", "find_rooms"),
                    inputDelta(1, "{\"wi"),
                    inputDelta(1, "ng\":\"north\"}"),
                    stop(1),
                    toolStart(2, "tooluse_2", "book"),
                    inputDelta(2, "{\"room\":\"Kestrel\"}"),
                    stop(2),
                    ConverseStreamOutput.messageStopBuilder()
                        .stopReason(StopReason.TOOL_USE)
                        .build(),
                    usage)),
            List.of(
                role,
                chunk("{'content':'Let me look.'}", null),
                chunk(
                    "{'tool_calls':[{'index':0,'id':'tooluse_1','type':'function','function':"
                        + "{'name':'find_rooms','arguments':''}}]}",
                    null),
                chunk("{'tool_calls':[{'index':0,'function':{'arguments':'{\\'wi'}}]}", null),
                chunk(
                    "{'tool_calls':[{'index':0,'function':{'arguments':'ng\\':\\'north\\'}'}}]}",
                    null),
                chunk(
                    "{'tool_calls':[{'index':1,'id':'tooluse_2','type':'function','function':"
                        + "{'name':'book','arguments':''}}]}",
                    null),
                chunk(
                    "{'tool_calls':[{'index':1,'function':{'arguments':"
                        + "'{\\'room\\':\\'Kestrel\\'}'}}]}",
                    null),
                chunk("{}", "tool_calls"),
                usageChunk)),
        arguments(
            named(
                "a reasoning delta dropped",
                List.of(
                    start,
                    ConverseStreamOutput.contentBlockDeltaBuilder()
                        .contentBlockIndex(0)
                        .delta(
                            ContentBlockDelta.fromReasoningContent(
                                ReasoningContentBlockDelta.fromText("The person greets.")))
                        .build(),
                    stop(0),
                    textDelta(1, "Hello."),
                    stop(1),
                    ConverseStreamOutput.messageStopBuilder()
                        .stopReason(StopReason.END_TURN)
                        .build(),
                    usage)),
            List.of(role, chunk("{'content':'Hello.'}", null), chunk("{}", "stop"), usageChunk)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("streams")
  void givenConverseStreamsEvents_whenTranslated_thenChatCompletionChunksNamingTheGatewaysModel(
      List<ConverseStreamOutput> events, List<String> expected) {
    // Arrange
    long before = Instant.now().getEpochSecond();

    // Act
    List<ObjectNode> chunks = streamed(events.toArray(ConverseStreamOutput[]::new));

    // Assert: each created now, the same for all
    long created = chunks.getFirst().path("created").asLong();
    assertThat(created).isBetween(before, Instant.now().getEpochSecond());
    List<JsonNode> withoutCreated = new ArrayList<>();
    for (ObjectNode chunk : chunks) {
      assertThat(chunk.path("created").asLong()).isEqualTo(created);
      ObjectNode copy = chunk.deepCopy();
      copy.remove("created");
      withoutCreated.add(copy);
    }
    assertThat(withoutCreated)
        .containsExactlyElementsOf(
            expected.stream().map(chunk -> EXACT.readTree(json(chunk))).toList());
  }

  @Test
  void givenAJsonValue_whenADocumentAndBack_thenTheSameValueNumbersAsWritten() {
    // Arrange
    JsonNode value =
        EXACT.readTree(
            "{\"room\":\"Kestrel\",\"floor\":2,\"ratio\":0.70,\"big\":12345678901234567890,"
                + "\"tiny\":1E-7,\"free\":true,\"note\":null,\"wings\":[\"north\",{\"x\":[]}]}");

    // Act
    JsonNode back = JsonDocuments.toJson(JsonDocuments.toDocument(value));

    // Assert
    assertThat(back).isEqualTo(value);
    assertThat(EXACT.writeValueAsString(back)).isEqualTo(EXACT.writeValueAsString(value));
  }

  /** Parses a request for the Bedrock model as the gateway admits it. */
  static GatewayRequest parse(String rest) {
    return GatewayRequest.parse(
        json("{'model':'" + GATEWAY_MODEL + "'," + rest + "}").getBytes(UTF_8),
        1_048_576,
        List.of(GATEWAY_MODEL),
        id -> BEDROCK);
  }

  /** JSON written with single quotes, which no case's text holds, for legibility. */
  static String json(String singleQuoted) {
    return singleQuoted.replace('\'', '"');
  }

  /** A round trip of one call, whose assistant message's content is {@code content}. */
  static String roundTrip(String content) {
    return "'messages':["
        + QUESTION
        + ",{'role':'assistant','content':"
        + content
        + ",'tool_calls':["
        + CALL_FIND_ROOMS
        + "]},{'role':'tool','tool_call_id':'call_b','content':'Kestrel'}],"
        + TOOLS;
  }

  /** {@link #roundTrip} as Converse's, whatever the empty content was. */
  static String roundTripSent() {
    return "'messages':["
        + QUESTION_SENT
        + ",{'role':'assistant','content':["
        + TOOL_USE_FIND_ROOMS
        + "]},{'role':'user','content':[{'toolResult':{'toolUseId':'call_b','content':"
        + "[{'text':'Kestrel'}]}}]}],'toolConfig':{"
        + TOOL_SPECS
        + "}";
  }

  static ConverseResponse answer(StopReason reason, ContentBlock... content) {
    return ConverseResponse.builder()
        .output(
            ConverseOutput.fromMessage(
                Message.builder().role(ConversationRole.ASSISTANT).content(content).build()))
        .stopReason(reason)
        .usage(usage -> usage.inputTokens(12).outputTokens(3).totalTokens(15))
        .metrics(metrics -> metrics.latencyMs(120L))
        .build();
  }

  static ContentBlock toolUse(String id, String name, String input) {
    return ContentBlock.fromToolUse(
        ToolUseBlock.builder()
            .toolUseId(id)
            .name(name)
            .input(document(EXACT.readTree(input)))
            .build());
  }

  static ConverseStreamOutput textDelta(int block, String text) {
    return ConverseStreamOutput.contentBlockDeltaBuilder()
        .contentBlockIndex(block)
        .delta(ContentBlockDelta.fromText(text))
        .build();
  }

  static ConverseStreamOutput toolStart(int block, String id, String name) {
    return ConverseStreamOutput.contentBlockStartBuilder()
        .contentBlockIndex(block)
        .start(
            ContentBlockStart.fromToolUse(
                ToolUseBlockStart.builder().toolUseId(id).name(name).build()))
        .build();
  }

  static ConverseStreamOutput inputDelta(int block, String input) {
    return ConverseStreamOutput.contentBlockDeltaBuilder()
        .contentBlockIndex(block)
        .delta(ContentBlockDelta.fromToolUse(ToolUseBlockDelta.builder().input(input).build()))
        .build();
  }

  static ConverseStreamOutput stop(int block) {
    return ConverseStreamOutput.contentBlockStopBuilder().contentBlockIndex(block).build();
  }

  /** A JSON value as a document, made here rather than by {@link JsonDocuments}. */
  static Document document(JsonNode value) {
    if (value.isObject()) {
      Document.MapBuilder map = Document.mapBuilder();
      value
          .properties()
          .forEach(property -> map.putDocument(property.getKey(), document(property.getValue())));
      return map.build();
    }
    if (value.isArray()) {
      return Document.fromList(value.valueStream().map(ConverseTranslationTest::document).toList());
    }
    if (value.isString()) return Document.fromString(value.stringValue());
    if (value.isNumber()) return Document.fromNumber(SdkNumber.fromString(value.toString()));
    if (value.isBoolean()) return Document.fromBoolean(value.booleanValue());
    return Document.fromNull();
  }

  /** {@code chat.completion.chunk} of one choice, its delta and finish reason, single-quoted. */
  static String chunk(String delta, String finishReason) {
    return "{'id':'"
        + ID
        + "','object':'chat.completion.chunk','model':'nova','choices':[{'index':0,'delta':"
        + delta
        + ",'finish_reason':"
        + (finishReason == null ? "null" : "'" + finishReason + "'")
        + "}]}";
  }

  /** The chunks of one stream of these events, in order. */
  static List<ObjectNode> streamed(ConverseStreamOutput... events) {
    ConverseTranslation.Chunks chunks = new ConverseTranslation.Chunks(GATEWAY_MODEL, ID);
    List<ObjectNode> all = new ArrayList<>();
    for (ConverseStreamOutput event : events) {
      all.addAll(chunks.of(event));
    }
    return all;
  }

  /**
   * The body as the SDK writes it: each field in the body by its JSON name, a field never set left
   * out. Written independently of {@link JsonDocuments}, so that a document compares by its value.
   */
  static JsonNode wire(SdkPojo pojo) {
    return EXACT.readTree(text(pojo));
  }

  private static String text(Object value) {
    return switch (value) {
      case SdkPojo pojo -> {
        List<String> fields = new ArrayList<>();
        for (SdkField<?> field : pojo.sdkFields()) {
          Object fieldValue = field.getValueOrDefault(pojo);
          if (field.location() != MarshallLocation.PAYLOAD
              || fieldValue == null
              || fieldValue instanceof SdkAutoConstructList<?>
              || fieldValue instanceof SdkAutoConstructMap<?, ?>) {
            continue;
          }
          fields.add(EXACT.writeValueAsString(field.locationName()) + ":" + text(fieldValue));
        }
        yield "{" + String.join(",", fields) + "}";
      }
      case Collection<?> list ->
          "[" + String.join(",", list.stream().map(ConverseTranslationTest::text).toList()) + "]";
      case Map<?, ?> map -> {
        List<String> entries = new ArrayList<>();
        map.forEach((key, entry) -> entries.add(EXACT.writeValueAsString(key) + ":" + text(entry)));
        yield "{" + String.join(",", entries) + "}";
      }
      case Document document -> documentText(document);
      case Float number -> new BigDecimal(Float.toString(number)).toPlainString();
      case Number number -> number.toString();
      case Boolean bool -> bool.toString();
      default -> EXACT.writeValueAsString(value.toString());
    };
  }

  private static String documentText(Document document) {
    if (document.isNull()) return "null";
    if (document.isString()) return EXACT.writeValueAsString(document.asString());
    if (document.isNumber()) return document.asNumber().stringValue();
    if (document.isBoolean()) return Boolean.toString(document.asBoolean());
    if (document.isList()) {
      return "["
          + String.join(
              ",", document.asList().stream().map(ConverseTranslationTest::documentText).toList())
          + "]";
    }
    List<String> entries = new ArrayList<>();
    document
        .asMap()
        .forEach(
            (key, entry) -> entries.add(EXACT.writeValueAsString(key) + ":" + documentText(entry)));
    return "{" + String.join(",", entries) + "}";
  }
}
