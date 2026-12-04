package com.reportix.aisolate.airlock.domain.gateway;

import static com.reportix.aisolate.config.AirlockVersionDocument.BEDROCK;
import static com.reportix.aisolate.config.AirlockVersionDocument.OLLAMA;
import static com.reportix.aisolate.config.AirlockVersionDocument.OPENAI;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.openai.core.ObjectMappers;
import com.openai.models.FunctionDefinition;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionFunctionTool;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSeal;
import com.reportix.aisolate.config.AirlockVersionDocument;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class GatewayRequestTest {

  /** The gateway's models, one per provider. */
  static final List<String> MODELS = List.of("gpt", "granite", "nova");

  /**
   * The catalogue's provider of each model it holds. {@code titan} is in the catalogue and not
   * among the gateway's models, which alone decide what a caller may name.
   */
  static final Map<String, String> PROVIDER_OF =
      Map.of("gpt", OPENAI, "granite", OLLAMA, "nova", BEDROCK, "titan", BEDROCK);

  static final Map<String, String> MODEL_ON =
      Map.of(OPENAI, "gpt", OLLAMA, "granite", BEDROCK, "nova");

  /** Reads a body as the gateway does, numbers as written, to compare what it parsed. */
  static final JsonMapper EXACT =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  /** Writes a value as the backend stores a line in clear: each decimal written in full. */
  static final JsonMapper PLAIN =
      JsonMapper.builder()
          .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  static final JsonMapper JSON = JsonMapper.builder().build();

  static final String HELLO = "'messages':[{'role':'user','content':'Hello'}]";

  static final String TOOL =
      "{'type':'function','function':{'name':'find_rooms','description':'Free rooms on a day',"
          + "'parameters':{'type':'object','properties':{'day':{'type':'string'}},"
          + "'required':['day']},'strict':true}}";

  static final String PLAIN_TOOL = "{'type':'function','function':{'name':'find_rooms'}}";

  static final String CALL =
      "{'id':'call_1','type':'function','function':{'name':'find_rooms','arguments':'{}'}}";

  /** A question, the model's tool call and its result. */
  static final String ROUND_TRIP =
      "'messages':[{'role':'user','content':'Which room is free?'},"
          + "{'role':'assistant','content':null,'tool_calls':["
          + CALL
          + "]},{'role':'tool','tool_call_id':'call_1','content':'Kestrel'}]";

  /**
   * A tool round trip as OpenAI's client writes it back from an answer: the tool call's index, the
   * answer's refusal, audio and function call, null. No tools are offered.
   */
  static final String WRITTEN_BACK =
      "'messages':[{'role':'user','content':'Which room is free?'},"
          + "{'role':'assistant','content':null,'refusal':null,'audio':null,"
          + "'function_call':null,'tool_calls':[{'id':'call_1','index':0,'type':'function',"
          + "'function':{'name':'find_rooms','arguments':'{}'}}]},"
          + "{'role':'tool','tool_call_id':'call_1','content':'Kestrel'}]";

  /** JSON written with single quotes, which no case's text holds, for legibility. */
  static String json(String singleQuoted) {
    return singleQuoted.replace('\'', '"');
  }

  /** A request for the model: its messages and other fields, single-quoted, after model. */
  static String request(String model, String rest) {
    return json("{'model':'" + model + "'," + rest + "}");
  }

  /** A body of the given text with raw bytes put where {@code %} stands. */
  static byte[] withBytes(String text, int... raw) {
    String[] halves = text.split("%", 2);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(halves[0].getBytes(UTF_8));
    for (int b : raw) {
      out.write(b);
    }
    out.writeBytes(halves[1].getBytes(UTF_8));
    return out.toByteArray();
  }

  static GatewayRequest parse(String body) {
    return parse(body.getBytes(UTF_8));
  }

  static GatewayRequest parse(byte[] body) {
    return GatewayRequest.parse(body, LIMIT, MODELS, PROVIDER_OF::get);
  }

  /** {@code platform.gateway.maxRequestBytes}' default, far past every body here but the size's. */
  static final long LIMIT = 1_048_576;

  static GatewayRefusal refusal(String body) {
    return refusal(body.getBytes(UTF_8));
  }

  static GatewayRefusal refusal(byte[] body) {
    Throwable thrown = catchThrowable(() -> parse(body));
    assertThat(thrown).isInstanceOf(GatewayRefusal.class);
    return (GatewayRefusal) thrown;
  }

  /**
   * Each field a request may hold, in each shape admitted, for a model whose provider limits none.
   */
  static Stream<Arguments> admitted() {
    return Stream.of(
            arguments("a user message as a string", HELLO),
            arguments(
                "a system, a developer and a user message, each with a name",
                "'messages':[{'role':'system','content':'Be brief.','name':'house'},"
                    + "{'role':'developer','content':'Answer in English.','name':'house'},"
                    + "{'role':'user','content':'Hello','name':'eric'}]"),
            arguments(
                "text parts in every role",
                "'messages':[{'role':'system','content':[{'type':'text','text':'Be brief.'}]},"
                    + "{'role':'developer','content':[{'type':'text','text':'In English.'}]},"
                    + "{'role':'user','content':[{'type':'text','text':'Which room'},"
                    + "{'type':'text','text':' is free?'}]},"
                    + "{'role':'assistant','content':[{'type':'text','text':'Kestrel.'}]},"
                    + "{'role':'tool','tool_call_id':'call_1',"
                    + "'content':[{'type':'text','text':'Kestrel'}]}]"),
            arguments(
                "an assistant message as a string, with a name",
                "'messages':[{'role':'user','content':'Hello'},"
                    + "{'role':'assistant','content':'Kestrel is free.','name':'concierge'}]"),
            arguments("a tool round trip, the assistant's content null", ROUND_TRIP),
            arguments(
                "a tool round trip, the assistant's content absent",
                "'messages':[{'role':'user','content':'Which room is free?'},"
                    + "{'role':'assistant','tool_calls':["
                    + CALL
                    + "]},{'role':'tool','tool_call_id':'call_1','content':'Kestrel'}]"),
            arguments(
                "an assistant message with text beside its tool calls",
                "'messages':[{'role':'user','content':'Which room is free?'},"
                    + "{'role':'assistant','content':'Let me look.','tool_calls':["
                    + CALL
                    + "]}]"),
            // What OpenAI's client writes back from an answer
            arguments(
                "an assistant message as OpenAI's client writes it back, refusal null",
                "'messages':[{'role':'user','content':'Hello'},"
                    + "{'role':'assistant','content':'Kestrel is free.','refusal':null}]"),
            arguments(
                "an assistant message with an empty tool call list beside text",
                "'messages':[{'role':'user','content':'Hello'},"
                    + "{'role':'assistant','content':'Kestrel.','tool_calls':[]}]"),
            arguments("a tool with every field of its function", HELLO + ",'tools':[" + TOOL + "]"),
            arguments("a tool with its name alone", HELLO + ",'tools':[" + PLAIN_TOOL + "]"),
            arguments("an empty tool list", HELLO + ",'tools':[]"),
            arguments("tool_choice none", HELLO + ",'tools':[" + TOOL + "],'tool_choice':'none'"),
            arguments("tool_choice auto", HELLO + ",'tools':[" + TOOL + "],'tool_choice':'auto'"),
            arguments(
                "tool_choice required", HELLO + ",'tools':[" + TOOL + "],'tool_choice':'required'"),
            arguments(
                "tool_choice a named function",
                HELLO
                    + ",'tools':["
                    + TOOL
                    + "],'tool_choice':{'type':'function','function':{'name':'find_rooms'}}"),
            arguments("stream true", HELLO + ",'stream':true"),
            arguments(
                "stream true, asking for the usage",
                HELLO + ",'stream':true,'stream_options':{'include_usage':true}"),
            arguments(
                "stream true, not asking for the usage",
                HELLO + ",'stream':true,'stream_options':{'include_usage':false}"),
            arguments(
                "stream true with empty stream options",
                HELLO + ",'stream':true,'stream_options':{}"),
            arguments("stream false", HELLO + ",'stream':false"),
            arguments(
                "every sampling field",
                HELLO
                    + ",'temperature':0.7,'top_p':0.9,'max_tokens':256,"
                    + "'max_completion_tokens':256,'seed':42,'frequency_penalty':-0.5,"
                    + "'presence_penalty':1.5"),
            arguments("integers as numbers", HELLO + ",'temperature':1,'top_p':1"),
            arguments("stop a string", HELLO + ",'stop':'END'"),
            arguments("stop one string in a list", HELLO + ",'stop':['END']"),
            arguments("stop four strings", HELLO + ",'stop':['a','b','c','d']"),
            arguments("response_format text", HELLO + ",'response_format':{'type':'text'}"),
            arguments(
                "response_format json_object", HELLO + ",'response_format':{'type':'json_object'}"),
            arguments(
                "response_format json_schema with every field",
                HELLO
                    + ",'response_format':{'type':'json_schema','json_schema':{'name':'room',"
                    + "'description':'A room','schema':{'type':'object','properties':"
                    + "{'name':{'type':'string'}}},'strict':true}}"),
            arguments(
                "response_format json_schema with its name and schema",
                HELLO
                    + ",'response_format':{'type':'json_schema','json_schema':{'name':'room',"
                    + "'schema':{'type':'object'}}}"),
            arguments(
                "every optional top-level field null",
                HELLO
                    + ",'tools':null,'tool_choice':null,'stream':null,'stream_options':null,"
                    + "'temperature':null,'top_p':null,'max_tokens':null,"
                    + "'max_completion_tokens':null,'stop':null,'seed':null,"
                    + "'frequency_penalty':null,'presence_penalty':null,'response_format':null"),
            arguments(
                "every optional nested field null",
                "'messages':[{'role':'user','content':'Hello','name':null},"
                    + "{'role':'assistant','content':'Kestrel.','name':null,'tool_calls':null,"
                    + "'refusal':null}],'tools':[{'type':'function','function':{'name':'find_rooms',"
                    + "'description':null,'parameters':null,'strict':null}}],"
                    + "'stream':true,'stream_options':{'include_usage':null},"
                    + "'response_format':{'type':'json_schema','json_schema':{'name':'room',"
                    + "'description':null,'schema':{'type':'object'},'strict':null}}"))
        .map(row -> arguments(named((String) row.get()[0], request("gpt", (String) row.get()[1]))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("admitted")
  void givenAFieldInAShapeTheGatewayAdmits_whenParsed_thenTheRequestIsTheReceivedValue(
      String body) {
    // Arrange
    byte[] received = body.getBytes(UTF_8);

    // Act
    GatewayRequest request = parse(received);

    // Assert
    assertThat(request.body()).isEqualTo(EXACT.readTree(received));
    assertThat(request.modelId()).isEqualTo("gpt");
  }

  /** Every other field, and every shape the gateway does not admit, with the path refused. */
  static Stream<Arguments> notAdmitted() {
    return Stream.of(
        // OpenAI's own fields the gateway does not take, and one nobody defines
        refused("n", HELLO + ",'n':2", "n"),
        refused("user, the person coming from the token", HELLO + ",'user':'eric'", "user"),
        // Not admitted is not admitted, whatever its value
        refused("user set to null", HELLO + ",'user':null", "user"),
        refused("logprobs", HELLO + ",'logprobs':true", "logprobs"),
        refused("top_logprobs", HELLO + ",'top_logprobs':2", "top_logprobs"),
        refused("audio", HELLO + ",'audio':{'voice':'alloy','format':'mp3'}", "audio"),
        refused("functions", HELLO + ",'functions':[{'name':'find_rooms'}]", "functions"),
        refused("function_call", HELLO + ",'function_call':'auto'", "function_call"),
        refused(
            "parallel_tool_calls", HELLO + ",'parallel_tool_calls':false", "parallel_tool_calls"),
        refused("modalities", HELLO + ",'modalities':['text']", "modalities"),
        refused("store", HELLO + ",'store':true", "store"),
        refused("metadata", HELLO + ",'metadata':{'team':'facilities'}", "metadata"),
        refused("logit_bias", HELLO + ",'logit_bias':{'1734':-100}", "logit_bias"),
        refused("reasoning_effort", HELLO + ",'reasoning_effort':'low'", "reasoning_effort"),
        refused("service_tier", HELLO + ",'service_tier':'auto'", "service_tier"),
        refused("an invented field", HELLO + ",'x_room_filter':'north'", "x_room_filter"),
        // The messages
        refused("messages null", "'messages':null", "messages"),
        refused("messages absent", "'stream':false", "messages"),
        refused("no message", "'messages':[]", "messages"),
        refused("messages an object", "'messages':{'role':'user','content':'Hello'}", "messages"),
        refused("a message that is no object", "'messages':['Hello']", "messages[0]"),
        refused("a message without a role", "'messages':[{'content':'Hello'}]", "messages[0].role"),
        refused(
            "the role function",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'function','name':'find_rooms','content':'Kestrel'}]",
            "messages[1].role"),
        refused(
            "a role in capitals",
            "'messages':[{'role':'User','content':'Hello'}]",
            "messages[0].role"),
        refused(
            "a role that is no string",
            "'messages':[{'role':1,'content':'Hello'}]",
            "messages[0].role"),
        refused("content absent", "'messages':[{'role':'user'}]", "messages[0].content"),
        refused(
            "content null on a user message",
            "'messages':[{'role':'user','content':null}]",
            "messages[0].content"),
        refused(
            "content a number", "'messages':[{'role':'user','content':42}]", "messages[0].content"),
        refused(
            "content an object",
            "'messages':[{'role':'user','content':{'type':'text','text':'Hello'}}]",
            "messages[0].content"),
        refused("no part", "'messages':[{'role':'user','content':[]}]", "messages[0].content"),
        refused(
            "an image_url part",
            "'messages':[{'role':'user','content':[{'type':'text','text':'What is this?'},"
                + "{'type':'image_url','image_url':{'url':'data:image/png;base64,iVBORw0KGgo='}}]}]",
            "messages[0].content[1].type"),
        refused(
            "an input_audio part",
            "'messages':[{'role':'user','content':[{'type':'text','text':'Transcribe.'},"
                + "{'type':'input_audio','input_audio':{'data':'UklGRg==','format':'wav'}}]}]",
            "messages[0].content[1].type"),
        refused(
            "a file part",
            "'messages':[{'role':'user','content':[{'type':'text','text':'Summarise.'},"
                + "{'type':'file','file':{'file_id':'file-1'}}]}]",
            "messages[0].content[1].type"),
        refused(
            "a refusal part on an assistant message",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'assistant','content':[{'type':'refusal','refusal':'No.'}]}]",
            "messages[1].content[0].type"),
        refused(
            "a part without its type",
            "'messages':[{'role':'user','content':[{'text':'Hello'}]}]",
            "messages[0].content[0].type"),
        refused(
            "a part that is no object",
            "'messages':[{'role':'user','content':['Hello']}]",
            "messages[0].content[0]"),
        refused(
            "a text part without its text",
            "'messages':[{'role':'user','content':[{'type':'text'}]}]",
            "messages[0].content[0].text"),
        refused(
            "a text part whose text is null",
            "'messages':[{'role':'user','content':[{'type':'text','text':null}]}]",
            "messages[0].content[0].text"),
        refused(
            "a text part whose text is a number",
            "'messages':[{'role':'user','content':[{'type':'text','text':7}]}]",
            "messages[0].content[0].text"),
        refused(
            "a text part with a field more",
            "'messages':[{'role':'user','content':[{'type':'text','text':'Hello',"
                + "'cache_control':{'type':'ephemeral'}}]}]",
            "messages[0].content[0].cache_control"),
        refused(
            "refusal a string",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'assistant','content':'No.','refusal':'I cannot.'}]",
            "messages[1].refusal"),
        refused(
            "refusal on a user message",
            "'messages':[{'role':'user','content':'Hello','refusal':null}]",
            "messages[0].refusal"),
        refused(
            "name on a tool message",
            "'messages':[{'role':'user','content':'Which room is free?'},"
                + "{'role':'assistant','tool_calls':["
                + CALL
                + "]},{'role':'tool','tool_call_id':'call_1','content':'Kestrel',"
                + "'name':'find_rooms'}]",
            "messages[2].name"),
        refused(
            "a name that is no string",
            "'messages':[{'role':'user','content':'Hello','name':7}]",
            "messages[0].name"),
        refused(
            "tool_call_id on a user message",
            "'messages':[{'role':'user','content':'Hello','tool_call_id':'call_1'}]",
            "messages[0].tool_call_id"),
        refused(
            "tool_calls on a user message",
            "'messages':[{'role':'user','content':'Hello','tool_calls':[" + CALL + "]}]",
            "messages[0].tool_calls"),
        refused(
            "a tool message without tool_call_id",
            "'messages':[{'role':'user','content':'Which room is free?'},"
                + "{'role':'assistant','tool_calls':["
                + CALL
                + "]},{'role':'tool','content':'Kestrel'}]",
            "messages[2].tool_call_id"),
        refused(
            "a tool_call_id that is no string",
            "'messages':[{'role':'user','content':'Which room is free?'},"
                + "{'role':'assistant','tool_calls':["
                + CALL
                + "]},{'role':'tool','tool_call_id':1,'content':'Kestrel'}]",
            "messages[2].tool_call_id"),
        refused(
            "an assistant message with neither content nor tool calls",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant'}]",
            "messages[1].content"),
        refused(
            "an assistant message with content null and no tool calls",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','content':null}]",
            "messages[1].content"),
        refused(
            "content null beside an empty tool call list",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'assistant','content':null,'tool_calls':[]}]",
            "messages[1].content"),
        refused(
            "tool_calls that are no list",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'assistant','content':null,'tool_calls':"
                + CALL
                + "}]",
            "messages[1].tool_calls"),
        refused(
            "a tool call that is no object",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'assistant','content':null,'tool_calls':['call_1']}]",
            "messages[1].tool_calls[0]"),
        refused(
            "a tool call of another type",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','tool_calls':"
                + "[{'id':'call_1','type':'custom','custom':{'name':'x','input':'y'}}]}]",
            "messages[1].tool_calls[0].type"),
        refused(
            "a tool call without its id",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','tool_calls':"
                + "[{'type':'function','function':{'name':'find_rooms','arguments':'{}'}}]}]",
            "messages[1].tool_calls[0].id"),
        refused(
            "a tool call without its function",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','tool_calls':"
                + "[{'id':'call_1','type':'function'}]}]",
            "messages[1].tool_calls[0].function"),
        refused(
            "a tool call whose function has no name",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','tool_calls':"
                + "[{'id':'call_1','type':'function','function':{'arguments':'{}'}}]}]",
            "messages[1].tool_calls[0].function.name"),
        refused(
            "a tool call whose arguments are an object",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','tool_calls':"
                + "[{'id':'call_1','type':'function','function':{'name':'find_rooms',"
                + "'arguments':{}}}]}]",
            "messages[1].tool_calls[0].function.arguments"),
        refused(
            "a tool call's index that is a string",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','tool_calls':"
                + "[{'id':'call_1','index':'0','type':'function','function':{'name':'find_rooms',"
                + "'arguments':'{}'}}]}]",
            "messages[1].tool_calls[0].index"),
        refused(
            "a tool call's function with a field more",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','tool_calls':"
                + "[{'id':'call_1','type':'function','function':{'name':'find_rooms',"
                + "'arguments':'{}','x':1}}]}]",
            "messages[1].tool_calls[0].function.x"),
        refused(
            "an assistant's function_call",
            "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','content':null,"
                + "'function_call':{'name':'find_rooms','arguments':'{}'}}]",
            "messages[1].function_call"),
        refused(
            "an assistant's audio",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'assistant','content':'Hi','audio':{'id':'audio_1'}}]",
            "messages[1].audio"),
        refused(
            "an assistant's audio, empty",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'assistant','content':'Hi','audio':{}}]",
            "messages[1].audio"),
        refused(
            "audio null on a user message",
            "'messages':[{'role':'user','content':'Hello','audio':null}]",
            "messages[0].audio"),
        // An empty list is what OpenAI's Python client writes back; a citation is no request
        refused(
            "an assistant's annotations, a citation among them",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'assistant','content':'Hi','annotations':[{'type':'url_citation',"
                + "'url_citation':{'url':'https://example.com','title':'x','start_index':0,"
                + "'end_index':2}}]}]",
            "messages[1].annotations"),
        refused(
            "an assistant's annotations, no list",
            "'messages':[{'role':'user','content':'Hello'},"
                + "{'role':'assistant','content':'Hi','annotations':{}}]",
            "messages[1].annotations"),
        refused(
            "annotations on a user message",
            "'messages':[{'role':'user','content':'Hello','annotations':[]}]",
            "messages[0].annotations"),
        // The model
        refused("model null", "'model':null," + HELLO, "model"),
        refused("model a number", "'model':7," + HELLO, "model"),
        // The tools
        refused("tools that are no list", HELLO + ",'tools':" + PLAIN_TOOL, "tools"),
        refused("a tool that is no object", HELLO + ",'tools':['find_rooms']", "tools[0]"),
        refused(
            "a tool of another type",
            HELLO + ",'tools':[{'type':'custom','custom':{'name':'find_rooms'}}]",
            "tools[0].type"),
        refused(
            "a tool without its function",
            HELLO + ",'tools':[{'type':'function'}]",
            "tools[0].function"),
        refused(
            "a function without its name",
            HELLO + ",'tools':[{'type':'function','function':{'description':'Rooms'}}]",
            "tools[0].function.name"),
        refused(
            "parameters a string",
            HELLO + ",'tools':[{'type':'function','function':{'name':'f','parameters':'{}'}}]",
            "tools[0].function.parameters"),
        refused(
            "strict a string",
            HELLO + ",'tools':[{'type':'function','function':{'name':'f','strict':'true'}}]",
            "tools[0].function.strict"),
        refused(
            "a description that is no string",
            HELLO + ",'tools':[{'type':'function','function':{'name':'f','description':1}}]",
            "tools[0].function.description"),
        refused(
            "a tool with a field more",
            HELLO + ",'tools':[{'type':'function','function':{'name':'f'},'cache_control':{}}]",
            "tools[0].cache_control"),
        refused(
            "a function with a field more",
            HELLO + ",'tools':[{'type':'function','function':{'name':'f','returns':'string'}}]",
            "tools[0].function.returns"),
        // tool_choice
        refused("tool_choice another word", HELLO + ",'tool_choice':'any'", "tool_choice"),
        refused("tool_choice a number", HELLO + ",'tool_choice':1", "tool_choice"),
        refused(
            "tool_choice allowed tools",
            HELLO + ",'tool_choice':{'type':'allowed_tools','allowed_tools':{'mode':'auto'}}",
            "tool_choice.type"),
        refused(
            "a function choice without its function",
            HELLO + ",'tool_choice':{'type':'function'}",
            "tool_choice.function"),
        refused(
            "a function choice without its name",
            HELLO + ",'tool_choice':{'type':'function','function':{}}",
            "tool_choice.function.name"),
        refused(
            "a function choice with a field more",
            HELLO + ",'tool_choice':{'type':'function','function':{'name':'f'},'x':1}",
            "tool_choice.x"),
        // The stream
        refused("stream a string", HELLO + ",'stream':'yes'", "stream"),
        refused(
            "stream_options without stream",
            HELLO + ",'stream_options':{'include_usage':true}",
            "stream_options"),
        refused(
            "stream_options beside stream false",
            HELLO + ",'stream':false,'stream_options':{'include_usage':true}",
            "stream_options"),
        refused(
            "stream_options beside stream null",
            HELLO + ",'stream':null,'stream_options':{'include_usage':true}",
            "stream_options"),
        refused(
            "stream_options that are no object",
            HELLO + ",'stream':true,'stream_options':true",
            "stream_options"),
        refused(
            "include_usage a string",
            HELLO + ",'stream':true,'stream_options':{'include_usage':'true'}",
            "stream_options.include_usage"),
        refused(
            "stream_options with a field more",
            HELLO + ",'stream':true,'stream_options':{'include_obfuscation':false}",
            "stream_options.include_obfuscation"),
        // The numbers
        refused("temperature a string", HELLO + ",'temperature':'warm'", "temperature"),
        refused("top_p a boolean", HELLO + ",'top_p':true", "top_p"),
        refused("frequency_penalty a list", HELLO + ",'frequency_penalty':[]", "frequency_penalty"),
        refused("presence_penalty a string", HELLO + ",'presence_penalty':'0'", "presence_penalty"),
        refused("max_tokens a fraction", HELLO + ",'max_tokens':1.5", "max_tokens"),
        refused("max_tokens written with a fraction", HELLO + ",'max_tokens':10.0", "max_tokens"),
        refused(
            "max_completion_tokens a string",
            HELLO + ",'max_completion_tokens':'10'",
            "max_completion_tokens"),
        refused("seed written with an exponent", HELLO + ",'seed':1e3", "seed"),
        // stop
        refused("stop an empty list", HELLO + ",'stop':[]", "stop"),
        refused("stop five strings", HELLO + ",'stop':['a','b','c','d','e']", "stop"),
        refused("stop a number", HELLO + ",'stop':7", "stop"),
        refused("stop holding a number", HELLO + ",'stop':['a',7]", "stop[1]"),
        refused("stop holding null", HELLO + ",'stop':[null]", "stop[0]"),
        // response_format
        refused("response_format a string", HELLO + ",'response_format':'json'", "response_format"),
        refused(
            "response_format of another type",
            HELLO + ",'response_format':{'type':'xml'}",
            "response_format.type"),
        refused(
            "response_format without its type",
            HELLO + ",'response_format':{}",
            "response_format.type"),
        refused(
            "response_format text with a field more",
            HELLO + ",'response_format':{'type':'text','x':1}",
            "response_format.x"),
        refused(
            "response_format json_object with a schema",
            HELLO
                + ",'response_format':{'type':'json_object','json_schema':{'name':'room',"
                + "'schema':{}}}",
            "response_format.json_schema"),
        refused(
            "response_format json_schema without its json_schema",
            HELLO + ",'response_format':{'type':'json_schema'}",
            "response_format.json_schema"),
        refused(
            "a json_schema without its name",
            HELLO + ",'response_format':{'type':'json_schema','json_schema':{'schema':{}}}",
            "response_format.json_schema.name"),
        refused(
            "a json_schema without its schema",
            HELLO + ",'response_format':{'type':'json_schema','json_schema':{'name':'room'}}",
            "response_format.json_schema.schema"),
        refused(
            "a schema that is a string",
            HELLO
                + ",'response_format':{'type':'json_schema','json_schema':{'name':'room',"
                + "'schema':'{}'}}",
            "response_format.json_schema.schema"),
        refused(
            "a json_schema's strict a string",
            HELLO
                + ",'response_format':{'type':'json_schema','json_schema':{'name':'room',"
                + "'schema':{},'strict':'yes'}}",
            "response_format.json_schema.strict"),
        refused(
            "a json_schema with a field more",
            HELLO
                + ",'response_format':{'type':'json_schema','json_schema':{'name':'room',"
                + "'schema':{},'x':1}}",
            "response_format.json_schema.x"));
  }

  static Arguments refused(String name, String rest, String param) {
    // A rest that names its own model keeps it; every other is for a model that limits nothing
    String body = rest.startsWith("'model'") ? json("{" + rest + "}") : request("gpt", rest);
    return arguments(named(name, body), param);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notAdmitted")
  void givenAFieldOrAShapeTheGatewayDoesNotAdmit_whenParsed_thenRefusedAsFieldNamingItsPath(
      String body, String param) {
    // Act
    GatewayRefusal refusal = refusal(body);

    // Assert
    assertThat(refusal.status()).isEqualTo(400);
    assertThat(refusal.reason()).isEqualTo("field");
    assertThat(refusal.code()).isEqualTo("field");
    assertThat(refusal.param()).isEqualTo(param);
  }

  @Test
  void givenNoModel_whenParsed_thenRefusedAsField() {
    // Arrange
    String body = json("{" + HELLO + "}");

    // Act
    GatewayRefusal refusal = refusal(body);

    // Assert
    assertThat(refusal.reason()).isEqualTo("field");
    assertThat(refusal.param()).isEqualTo("model");
  }

  /** What is checked, sealed and sent must be one JSON value. */
  static Stream<Arguments> invalid() {
    String valid = request("gpt", HELLO);
    return Stream.of(
        arguments(named("an array", ("[" + valid + "]").getBytes(UTF_8))),
        arguments(named("a number", "42".getBytes(UTF_8))),
        arguments(named("a string", "\"gpt\"".getBytes(UTF_8))),
        arguments(named("null", "null".getBytes(UTF_8))),
        arguments(named("nothing", new byte[0])),
        arguments(named("white space", " \n".getBytes(UTF_8))),
        arguments(named("two objects", (valid + valid).getBytes(UTF_8))),
        arguments(named("an object and words after it", (valid + " thanks").getBytes(UTF_8))),
        arguments(named("form fields", "model=gpt&messages=Hello".getBytes(UTF_8))),
        arguments(named("single quotes", "{'model':'gpt'}".getBytes(UTF_8))),
        arguments(
            named("a trailing comma", json("{'model':'gpt'," + HELLO + ",}").getBytes(UTF_8))),
        arguments(named("a comment", json("{'model':'gpt',/* x */" + HELLO + "}").getBytes(UTF_8))),
        arguments(named("NaN", request("gpt", HELLO + ",'temperature':NaN").getBytes(UTF_8))),
        arguments(
            named("a leading zero", request("gpt", HELLO + ",'max_tokens':010").getBytes(UTF_8))),
        // A key twice could be read one way here and another by the model's server
        arguments(
            named("a key twice", request("gpt", HELLO + ",'model':'granite'").getBytes(UTF_8))),
        arguments(
            named(
                "a key twice in a message",
                request("gpt", "'messages':[{'role':'user','role':'system','content':'Hello'}]")
                    .getBytes(UTF_8))),
        arguments(
            named(
                "a key twice deep in a tool's parameters",
                request(
                        "gpt",
                        HELLO
                            + ",'tools':[{'type':'function','function':{'name':'f','parameters':"
                            + "{'type':'object','properties':{'day':{'type':'string',"
                            + "'type':'integer'}}}}}]")
                    .getBytes(UTF_8))),
        arguments(
            named(
                "a key twice, written two ways",
                request("gpt", HELLO + ",'\\u006dodel':'granite'").getBytes(UTF_8))),
        // A byte order mark is no part of a JSON text sent over a network (RFC 8259, 8.1)
        arguments(named("a byte order mark first", withBytes("%" + valid, 0xEF, 0xBB, 0xBF))),
        arguments(named("UTF-16", valid.getBytes(StandardCharsets.UTF_16LE))),
        arguments(named("a lone continuation byte", withBytes(contentWith("%"), 0x80))),
        arguments(named("an overlong encoding", withBytes(contentWith("%"), 0xC0, 0xAF))),
        arguments(named("an encoded surrogate", withBytes(contentWith("%"), 0xED, 0xA0, 0x80))),
        arguments(
            named(
                "a code point past U+10FFFF", withBytes(contentWith("%"), 0xF4, 0x90, 0x80, 0x80))),
        arguments(named("a sequence cut short", withBytes(contentWith("Room %"), 0xE2, 0x82))),
        arguments(named("Latin-1", withBytes(contentWith("caf%"), 0xE9))),
        arguments(named("0xFF", withBytes(contentWith("%"), 0xFF))),
        // Valid JSON, but no UTF-8 can carry the string, so what is sent could not be what was read
        arguments(named("an escaped lone surrogate", contentWith("\\ud83d").getBytes(UTF_8))),
        arguments(
            named(
                "an escaped lone low surrogate in a key",
                request("gpt", HELLO + ",'\\udc00':1").getBytes(UTF_8))));
  }

  /**
   * A request whose deepest value is {@code depth} levels down, the body itself the first: a tool's
   * parameters, the caller's own JSON, nested object in object.
   */
  static String nested(int depth) {
    // body, tools, the tool, function, parameters: five levels before the nesting
    int inner = depth - 5;
    return request(
        "gpt",
        HELLO
            + ",'tools':[{'type':'function','function':{'name':'f','parameters':"
            + "{'a':".repeat(inner)
            + "{}"
            + "}".repeat(inner)
            + "}}]");
  }

  @Test
  void givenABodyNestedToTheGatewaysDepth_whenParsed_thenAdmitted() {
    // Act
    GatewayRequest request = parse(nested(GatewayRequest.MAX_DEPTH));

    // Assert
    assertThat(request.toolCount()).isEqualTo(1);
  }

  /**
   * Its request line puts the body a level deeper, and the line could not be built at the parser's
   * own limit: refused as invalid, with its refusal line, before the request line.
   */
  @ParameterizedTest
  @ValueSource(ints = {GatewayRequest.MAX_DEPTH + 1, 500})
  void givenABodyNestedPastTheGatewaysDepth_whenParsed_thenRefusedAsInvalid(int depth) {
    // Act
    GatewayRefusal refusal = refusal(nested(depth));

    // Assert
    assertThat(refusal.status()).isEqualTo(400);
    assertThat(refusal.reason()).isEqualTo("invalid");
    assertThat(refusal.param()).isNull();
    assertThat(refusal.getMessage()).contains(String.valueOf(GatewayRequest.MAX_DEPTH));
  }

  /** A request whose one tool's parameters, the caller's own JSON, hold this number as written. */
  static String withNumber(String number) {
    return request(
        "gpt",
        HELLO
            + ",'tools':[{'type':'function','function':{'name':'f','parameters':"
            + "{'type':'number','maximum':"
            + number
            + "}}}]");
  }

  /**
   * Numbers of a thousand characters once written in full, without an exponent, as a reader of the
   * trail may write them: a sign, digits, a point and the zeros an exponent stands for counted.
   */
  @ParameterizedTest
  @ValueSource(strings = {"1e999", "-1e998", "1e-998", "-1e-997", "123.456e996", "0e1200", "0.5"})
  void givenANumberOfAThousandCharactersWrittenInFull_whenParsed_thenAdmitted(String number) {
    // Act
    GatewayRequest request = parse(withNumber(number));

    // Assert
    assertThat(request.toolCount()).isEqualTo(1);
  }

  /**
   * Short with an exponent, longer in full than any reader of the trail reads back: refused as
   * invalid, with its refusal line, before the request line. A zero is written {@code 0} whatever
   * its exponent, but no writer writes one in full past an exponent of 9999.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "1e1000",
        "-1e999",
        "1e-999",
        "-1e-998",
        "1e9999",
        "1e-1200",
        "1e-999999999",
        "0e10000"
      })
  void givenANumberLongerThanAThousandCharactersWrittenInFull_whenParsed_thenRefusedAsInvalid(
      String number) {
    // Act
    GatewayRefusal refusal = refusal(withNumber(number));

    // Assert
    assertThat(refusal.status()).isEqualTo(400);
    assertThat(refusal.reason()).isEqualTo("invalid");
    assertThat(refusal.param()).isNull();
    assertThat(refusal.getMessage())
        .isEqualTo("the body holds a number longer than 1000 characters written in full");
  }

  static String contentWith(String text) {
    return request("gpt", "'messages':[{'role':'user','content':'" + text + "'}]");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalid")
  void givenABodyThatIsNotOneJsonObjectInUtf8_whenParsed_thenRefusedAsInvalid(byte[] body) {
    // Act
    GatewayRefusal refusal = refusal(body);

    // Assert
    assertThat(refusal.status()).isEqualTo(400);
    assertThat(refusal.reason()).isEqualTo("invalid");
    assertThat(refusal.code()).isEqualTo("invalid");
    assertThat(refusal.param()).isNull();
  }

  /**
   * Bodies whose canonical form, which the request line seals, is longer than they came: a number
   * as a decimal writes it, whitespace gone. {@code parameters} and {@code schema} take any JSON.
   */
  static Stream<Arguments> longerWhenSealed() {
    String tenths = ",1e-6".repeat(200).substring(1);
    String thousands = ",1e3".repeat(200).substring(1);
    return Stream.of(
        arguments(
            named(
                "1e-6, written 0.000001, in a tool's parameters",
                request(
                    "gpt",
                    HELLO
                        + ",'tools':[{'type':'function','function':{'name':'f','parameters':"
                        + "{'enum':["
                        + tenths
                        + "]}}}]"))),
        arguments(
            named(
                "1e3, written 1E+3, in a response format's schema",
                request(
                    "gpt",
                    HELLO
                        + ",'response_format':{'type':'json_schema','json_schema':{'name':'r',"
                        + "'schema':{'enum':["
                        + thousands
                        + "]}}}"))));
  }

  /**
   * The body as received is within the limit, the value the request line seals is not: refused
   * before any line of the call, so no request line can pass what the backend takes.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("longerWhenSealed")
  void givenABodyWithinTheLimitWhoseCanonicalFormIsPastIt_whenParsed_thenRefusedAsSize(
      String body) {
    // Arrange: the limit the body as received just meets
    byte[] received = body.getBytes(UTF_8);
    assertThat(AuditSeal.canonical(EXACT.readTree(received))).hasSizeGreaterThan(received.length);

    // Act
    Throwable thrown =
        catchThrowable(
            () -> GatewayRequest.parse(received, received.length, MODELS, PROVIDER_OF::get));

    // Assert
    assertThat(thrown).isInstanceOf(GatewayRefusal.class);
    GatewayRefusal refusal = (GatewayRefusal) thrown;
    assertThat(refusal.status()).isEqualTo(413);
    assertThat(refusal.reason()).isEqualTo("size");
    assertThat(refusal.code()).isEqualTo("request_too_large");
    assertThat(refusal.param()).isNull();
  }

  @Test
  void givenACanonicalFormOfExactlyTheLimit_whenParsed_thenAdmittedAndOneByteLessRefused() {
    // Arrange
    byte[] received = request("gpt", HELLO + ",'temperature':1e-6,'top_p':1e3").getBytes(UTF_8);
    int sealed = AuditSeal.canonical(EXACT.readTree(received)).length;

    // Act
    GatewayRequest admitted = GatewayRequest.parse(received, sealed, MODELS, PROVIDER_OF::get);
    Throwable refused =
        catchThrowable(() -> GatewayRequest.parse(received, sealed - 1, MODELS, PROVIDER_OF::get));

    // Assert: request_bytes stays the body as received
    assertThat(admitted.bytes()).isEqualTo(received.length);
    assertThat(refused).isInstanceOf(GatewayRefusal.class);
    assertThat(((GatewayRefusal) refused).reason()).isEqualTo("size");
  }

  /**
   * An enum of {@code 1e999}, each six bytes as sent and {@code 1E+999} in the canonical form, but
   * a thousand characters as the backend stores a line in clear: within the limit as the request
   * line seals it, some 140 times the limit as it would be stored.
   */
  @Test
  void givenDecimalsWithinTheLimitCanonicallyButPastItWrittenInFull_whenParsed_thenRefusedAsSize() {
    // Arrange
    int count = 149_000;
    byte[] received =
        request(
                "gpt",
                HELLO
                    + ",'tools':[{'type':'function','function':{'name':'f','parameters':"
                    + "{'enum':["
                    + ",1e999".repeat(count).substring(1)
                    + "]}}}]")
            .getBytes(UTF_8);
    assertThat((long) AuditSeal.canonical(EXACT.readTree(received)).length)
        .isLessThanOrEqualTo(LIMIT);

    // Act
    Throwable thrown =
        catchThrowable(() -> GatewayRequest.parse(received, LIMIT, MODELS, PROVIDER_OF::get));

    // Assert: refused as any request past the limit, before its request line
    assertThat(thrown).isInstanceOf(GatewayRefusal.class);
    GatewayRefusal refusal = (GatewayRefusal) thrown;
    assertThat(refusal.status()).isEqualTo(413);
    assertThat(refusal.reason()).isEqualTo("size");
  }

  @Test
  void givenADecimalWrittenInFullToExactlyTheLimit_whenParsed_thenAdmittedAndOneByteLessRefused() {
    // Arrange: 1e999 is six characters canonically, a thousand written in full
    byte[] received =
        request(
                "gpt",
                HELLO
                    + ",'tools':[{'type':'function','function':{'name':'f','parameters':"
                    + "{'maximum':1e999}}}]")
            .getBytes(UTF_8);
    int inFull = AuditSeal.canonical(EXACT.readTree(received)).length - "1E+999".length() + 1000;

    // Act
    GatewayRequest admitted = GatewayRequest.parse(received, inFull, MODELS, PROVIDER_OF::get);
    Throwable refused =
        catchThrowable(() -> GatewayRequest.parse(received, inFull - 1, MODELS, PROVIDER_OF::get));

    // Assert
    assertThat(admitted.toolCount()).isEqualTo(1);
    assertThat(refused).isInstanceOf(GatewayRefusal.class);
    assertThat(((GatewayRefusal) refused).reason()).isEqualTo("size");
  }

  /** A tool whose parameters are an enum of {@code values}, as one request. */
  static byte[] enumOf(String values) {
    return request(
            "gpt",
            HELLO
                + ",'tools':[{'type':'function','function':{'name':'f','parameters':"
                + "{'enum':["
                + values
                + "]}}}]")
        .getBytes(UTF_8);
  }

  /**
   * An enum of {@code 1e1}, {@code 1E+1} canonically and {@code 10} written in full, or of {@code
   * 12e1}, {@code 1.2E+2} and {@code 120}, as many as the limit holds as received: within it as the
   * backend stores a line in clear, past it as the request line seals the body and as a line in
   * clear is sent.
   */
  @ParameterizedTest
  @ValueSource(strings = {"1e1", "12e1"})
  void givenDecimalsWithinTheLimitWrittenInFullButPastItCanonically_whenParsed_thenRefusedAsSize(
      String decimal) {
    // Arrange
    int count = (int) ((LIMIT - enumOf("").length + 1) / (decimal.length() + 1));
    byte[] received = enumOf(("," + decimal).repeat(count).substring(1));
    JsonNode value = EXACT.readTree(received);
    assertThat((long) received.length).isLessThanOrEqualTo(LIMIT);
    assertThat((long) PLAIN.writeValueAsBytes(value).length).isLessThanOrEqualTo(LIMIT);
    assertThat((long) AuditSeal.canonical(value).length).isGreaterThan(LIMIT);

    // Act
    Throwable thrown =
        catchThrowable(() -> GatewayRequest.parse(received, LIMIT, MODELS, PROVIDER_OF::get));

    // Assert: refused before its request line, which the backend would not take
    assertThat(thrown).isInstanceOf(GatewayRefusal.class);
    GatewayRefusal refusal = (GatewayRefusal) thrown;
    assertThat(refusal.status()).isEqualTo(413);
    assertThat(refusal.reason()).isEqualTo("size");
    assertThat(refusal.code()).isEqualTo("request_too_large");
  }

  /**
   * {@code 1e999}, a thousand characters written in full, beside {@code 1e1}s, each shorter in
   * full: longer canonically with 600 of them, longer written in full with 100. Every writer of the
   * trail writes each decimal of a value one way, so the limit bounds the longer of the two whole
   * forms; a form with each decimal at its longer, which no writer writes, is not measured.
   */
  @ParameterizedTest(name = "1e999 and {0} times 1e1")
  @ValueSource(ints = {100, 600})
  void givenDecimalsLongerAndShorterWrittenInFull_whenParsed_thenTheLongerWholeFormIsMeasured(
      int shorter) {
    // Arrange
    byte[] received = enumOf("1e999" + ",1e1".repeat(shorter));
    JsonNode value = EXACT.readTree(received);
    int longer = Math.max(AuditSeal.canonical(value).length, PLAIN.writeValueAsBytes(value).length);

    // Act
    GatewayRequest admitted = GatewayRequest.parse(received, longer, MODELS, PROVIDER_OF::get);
    Throwable refused =
        catchThrowable(() -> GatewayRequest.parse(received, longer - 1, MODELS, PROVIDER_OF::get));

    // Assert
    assertThat(admitted.toolCount()).isEqualTo(1);
    assertThat(refused).isInstanceOf(GatewayRefusal.class);
    assertThat(((GatewayRefusal) refused).reason()).isEqualTo("size");
  }

  @Test
  void givenACanonicalFormPastTheLimitBesideAFieldNotAdmitted_whenParsed_thenRefusedAsSize() {
    // Arrange: the size before what the body holds, as the received size is
    byte[] received = request("gpt", HELLO + ",'n':2,'temperature':1e-6").getBytes(UTF_8);

    // Act
    Throwable thrown =
        catchThrowable(
            () -> GatewayRequest.parse(received, received.length, MODELS, PROVIDER_OF::get));

    // Assert
    assertThat(((GatewayRefusal) thrown).reason()).isEqualTo("size");
  }

  static Stream<Arguments> notOffered() {
    return Stream.of(
        arguments(named("a model nobody defines", "llama")),
        arguments(named("a model in other capitals", "GPT")),
        arguments(named("an empty model", "")),
        arguments(named("a catalogue model the gateway does not offer", "titan")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notOffered")
  void givenAModelTheGatewayDoesNotOffer_whenParsed_thenModelNotFound(String model) {
    // Act
    GatewayRefusal refusal = refusal(request(model, HELLO));

    // Assert
    assertThat(refusal.status()).isEqualTo(404);
    assertThat(refusal.reason()).isEqualTo("model");
    assertThat(refusal.code()).isEqualTo("model_not_found");
    assertThat(refusal.param()).isEqualTo("model");
  }

  /** The order of the checks: the body, its fields and shapes, the model, its provider. */
  static Stream<Arguments> order() {
    return Stream.of(
        arguments(
            named(
                "bytes that are no UTF-8 beside a field not admitted",
                withBytes(request("gpt", HELLO + ",'n':2,'stop':'%'"), 0xFF)),
            "invalid"),
        arguments(
            named(
                "a key twice beside a field not admitted",
                request("gpt", HELLO + ",'n':2,'n':3").getBytes(UTF_8)),
            "invalid"),
        arguments(
            named(
                "a field not admitted for a model not offered",
                request("llama", HELLO + ",'n':2").getBytes(UTF_8)),
            "field"),
        arguments(
            named(
                "a shape refused for a model not offered",
                request("llama", HELLO + ",'stop':[]").getBytes(UTF_8)),
            "field"),
        arguments(
            named(
                "a field no Bedrock model honours, for a model not offered",
                request("titan", HELLO + ",'seed':1").getBytes(UTF_8)),
            "model"),
        arguments(
            named(
                "a field its provider cannot honour beside a shape refused",
                request("nova", HELLO + ",'seed':1,'stop':[]").getBytes(UTF_8)),
            "field"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("order")
  void givenTwoFaults_whenParsed_thenTheFirstInTheOrderIsRefused(byte[] body, String reason) {
    // Act
    GatewayRefusal refusal = refusal(body);

    // Assert
    assertThat(refusal.reason()).isEqualTo(reason);
  }

  /**
   * Each field a provider cannot honour, and the path its refusal names, by provider.
   *
   * <p>Ollama's rows were measured against Ollama 0.17.5 ({@code max_completion_tokens}, {@code
   * tool_choice}) or read in its source at that tag, {@code openai/openai.go}, {@code
   * middleware/openai.go} and {@code api/types.go} (2026-12-04). {@code ChatMiddleware} binds the
   * body into {@code openai.ChatCompletionRequest}, which has no {@code max_completion_tokens} and
   * no {@code tool_choice}, with Go's decoder, which drops what a struct has no field for; {@code
   * FromChatRequest} converts it to the {@code api.ChatRequest} the model is asked with. Its {@code
   * Tools} are {@code []api.Tool}, whose {@code api.ToolFunction} holds {@code name}, {@code
   * description} and {@code parameters}: a tool's {@code strict} is dropped, so {@code strict:
   * true} is refused ({@code false}, OpenAI's default, asks for nothing to be enforced). {@code
   * openai.Message} holds {@code role}, {@code content}, {@code reasoning}, {@code tool_calls},
   * {@code name} and {@code tool_call_id}, but {@code FromChatRequest} reads {@code name} for a
   * {@code tool} message alone, as its tool's name, and {@code api.Message} ({@code role}, {@code
   * content}, {@code thinking}, {@code images}, {@code tool_calls}, {@code tool_name}, {@code
   * tool_call_id}) has no place for it: a {@code name} on a system, developer, user or assistant
   * message, the roles a name is admitted on, never reaches the model. A {@code tool} message whose
   * content is parts is refused: {@code FromChatRequest} makes each part an {@code
   * api.Message{Role, Content}} of its own and sets the tool call's id and name on the string form
   * alone, and {@code collate} ({@code template/template.go}), which merges consecutive messages of
   * one role, keeps tool messages apart, so the parts would reach the model as several tool results
   * with no id. A {@code developer} message is refused: its role goes on unmapped, and only {@code
   * system} is collated, kept when {@code server/prompt.go} truncates, or read by the older
   * templates. {@code openai.JsonSchema} holds {@code schema} alone: a schema's {@code
   * description}, guidance to the model, never reaches it and is refused; its {@code name}, which
   * OpenAI's format requires and which changes no output, and its {@code strict}, since Ollama
   * constrains decoding to the schema so a strict schema holds, are admitted.
   */
  static final List<Unhonoured> UNHONOURED =
      List.of(
          new Unhonoured(
              "max_completion_tokens",
              HELLO + ",'max_completion_tokens':64",
              Map.of(OLLAMA, "max_completion_tokens")),
          new Unhonoured(
              "tool_choice none",
              HELLO + ",'tools':[" + PLAIN_TOOL + "],'tool_choice':'none'",
              Map.of(OLLAMA, "tool_choice", BEDROCK, "tool_choice")),
          new Unhonoured(
              "tool_choice required",
              HELLO + ",'tools':[" + PLAIN_TOOL + "],'tool_choice':'required'",
              Map.of(OLLAMA, "tool_choice")),
          new Unhonoured(
              "tool_choice a named function",
              HELLO
                  + ",'tools':["
                  + PLAIN_TOOL
                  + "],'tool_choice':{'type':'function','function':{'name':'find_rooms'}}",
              Map.of(OLLAMA, "tool_choice")),
          new Unhonoured(
              "tool_choice required with no tools",
              HELLO + ",'tool_choice':'required'",
              Map.of(OLLAMA, "tool_choice", BEDROCK, "tool_choice")),
          new Unhonoured(
              "tool_choice required beside an empty tool list",
              HELLO + ",'tools':[],'tool_choice':'required'",
              Map.of(OLLAMA, "tool_choice", BEDROCK, "tool_choice")),
          new Unhonoured(
              "tool_choice a named function with no tools",
              HELLO + ",'tool_choice':{'type':'function','function':{'name':'find_rooms'}}",
              Map.of(OLLAMA, "tool_choice", BEDROCK, "tool_choice")),
          new Unhonoured(
              "tool_choice a named function beside tools null",
              HELLO
                  + ",'tools':null,'tool_choice':{'type':'function','function':"
                  + "{'name':'find_rooms'}}",
              Map.of(OLLAMA, "tool_choice", BEDROCK, "tool_choice")),
          new Unhonoured(
              "a name on a system message",
              "'messages':[{'role':'system','content':'Be brief.','name':'house'},"
                  + "{'role':'user','content':'Hello'}]",
              Map.of(OLLAMA, "messages[0].name", BEDROCK, "messages[0].name")),
          new Unhonoured(
              "a name on a developer message",
              "'messages':[{'role':'developer','content':'Be brief.','name':'house'},"
                  + "{'role':'user','content':'Hello'}]",
              Map.of(OLLAMA, "messages[0].name", BEDROCK, "messages[0].name")),
          new Unhonoured(
              "a name on a user message",
              "'messages':[{'role':'user','content':'Hello','name':'eric'}]",
              Map.of(OLLAMA, "messages[0].name", BEDROCK, "messages[0].name")),
          new Unhonoured(
              "a name on an assistant message",
              "'messages':[{'role':'user','content':'Hello'},"
                  + "{'role':'assistant','content':'Hi.','name':'concierge'},"
                  + "{'role':'user','content':'Which room is free?'}]",
              Map.of(OLLAMA, "messages[1].name", BEDROCK, "messages[1].name")),
          new Unhonoured(
              "a tool with strict true",
              HELLO + ",'tools':[" + TOOL + "]",
              Map.of(OLLAMA, "tools[0].function.strict", BEDROCK, "tools[0].function.strict")),
          new Unhonoured(
              "a schema's description",
              HELLO
                  + ",'response_format':{'type':'json_schema','json_schema':{'name':'room',"
                  + "'description':'A free meeting room','schema':{'type':'object'}}}",
              Map.of(OLLAMA, "response_format.json_schema.description")),
          new Unhonoured(
              "a developer message",
              "'messages':[{'role':'developer','content':'In English.'},"
                  + "{'role':'user','content':'Hello'}]",
              Map.of(OLLAMA, "messages[0].role")),
          new Unhonoured(
              "a tool result of text parts",
              "'messages':[{'role':'user','content':'Which room is free?'},"
                  + "{'role':'assistant','content':null,'tool_calls':["
                  + CALL
                  + "]},{'role':'tool','tool_call_id':'call_1','content':[{'type':'text',"
                  + "'text':'Kestrel'},{'type':'text','text':' and Osprey'}]}],'tools':["
                  + PLAIN_TOOL
                  + "]",
              Map.of(OLLAMA, "messages[2].content")),
          new Unhonoured("a tool round trip with no tools", WRITTEN_BACK, Map.of(BEDROCK, "tools")),
          new Unhonoured(
              "a tool round trip beside an empty tool list",
              ROUND_TRIP + ",'tools':[]",
              Map.of(BEDROCK, "tools")),
          new Unhonoured(
              "a tool round trip beside tools null",
              ROUND_TRIP + ",'tools':null",
              Map.of(BEDROCK, "tools")),
          new Unhonoured(
              "a tool call with no tools",
              "'messages':[{'role':'user','content':'Which room is free?'},"
                  + "{'role':'assistant','content':null,'tool_calls':["
                  + CALL
                  + "]}]",
              Map.of(BEDROCK, "tools")),
          new Unhonoured(
              "a tool result with no tools",
              "'messages':[{'role':'user','content':'Which room is free?'},"
                  + "{'role':'tool','tool_call_id':'call_1','content':'Kestrel'}]",
              Map.of(BEDROCK, "tools")),
          new Unhonoured("seed", HELLO + ",'seed':42", Map.of(BEDROCK, "seed")),
          new Unhonoured(
              "frequency_penalty",
              HELLO + ",'frequency_penalty':0.5",
              Map.of(BEDROCK, "frequency_penalty")),
          new Unhonoured(
              "presence_penalty",
              HELLO + ",'presence_penalty':0.5",
              Map.of(BEDROCK, "presence_penalty")),
          new Unhonoured(
              "response_format json_object",
              HELLO + ",'response_format':{'type':'json_object'}",
              Map.of(BEDROCK, "response_format.type")),
          new Unhonoured(
              "max_tokens beside max_completion_tokens",
              HELLO + ",'max_tokens':64,'max_completion_tokens':64",
              Map.of(OLLAMA, "max_completion_tokens", BEDROCK, "max_tokens")),
          new Unhonoured(
              "max_tokens past 32 bits",
              HELLO + ",'max_tokens':2147483648",
              Map.of(BEDROCK, "max_tokens")),
          new Unhonoured(
              "max_completion_tokens past 32 bits",
              HELLO + ",'max_completion_tokens':2147483648",
              Map.of(OLLAMA, "max_completion_tokens", BEDROCK, "max_completion_tokens")),
          new Unhonoured(
              "a system message after a user message",
              "'messages':[{'role':'user','content':'Hello'},"
                  + "{'role':'system','content':'Be brief.'}]",
              Map.of(BEDROCK, "messages[1].role")),
          new Unhonoured(
              "a developer message after an assistant message",
              "'messages':[{'role':'system','content':'Be brief.'},"
                  + "{'role':'user','content':'Hello'},{'role':'assistant','content':'Hi.'},"
                  + "{'role':'developer','content':'In English.'},"
                  + "{'role':'user','content':'Which room is free?'}]",
              Map.of(BEDROCK, "messages[3].role", OLLAMA, "messages[3].role")),
          new Unhonoured(
              "an assistant message of empty text",
              "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','content':''}]",
              Map.of(BEDROCK, "messages[1].content")),
          new Unhonoured(
              "an assistant message of blank text",
              "'messages':[{'role':'user','content':'Hello'},{'role':'assistant','content':'  '}]",
              Map.of(BEDROCK, "messages[1].content")),
          new Unhonoured(
              "an assistant message of an empty text part",
              "'messages':[{'role':'user','content':'Hello'},"
                  + "{'role':'assistant','content':[{'type':'text','text':''}]}]",
              Map.of(BEDROCK, "messages[1].content")),
          new Unhonoured(
              "an assistant message of empty text beside an empty tool call list",
              "'messages':[{'role':'user','content':'Hello'},"
                  + "{'role':'assistant','content':'','tool_calls':[]}]",
              Map.of(BEDROCK, "messages[1].content")));

  /**
   * @param paramByProvider the path each provider that cannot honour it names; every other provider
   *     parses it
   */
  record Unhonoured(String name, String rest, Map<String, String> paramByProvider) {}

  static Stream<Arguments> unhonoured() {
    return UNHONOURED.stream()
        .flatMap(row ->
            row.paramByProvider().entrySet().stream()
                .map(refusing ->
                    arguments(
                        named(row.name() + " for " + refusing.getKey(), refusing.getKey()),
                        row.rest(),
                        refusing.getValue())));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unhonoured")
  void givenAFieldTheModelsProviderCannotHonour_whenParsed_thenRefusedAsUnsupportedNamingIt(
      String provider, String rest, String param) {
    // Act
    GatewayRefusal refusal = refusal(request(MODEL_ON.get(provider), rest));

    // Assert
    assertThat(refusal.status()).isEqualTo(400);
    assertThat(refusal.reason()).isEqualTo("unsupported");
    assertThat(refusal.code()).isEqualTo("unsupported");
    assertThat(refusal.param()).isEqualTo(param);
  }

  /** The same cells, for each provider that honours them. */
  static Stream<Arguments> honouredElsewhere() {
    return UNHONOURED.stream()
        .flatMap(row ->
            AirlockVersionDocument.PROVIDERS.stream()
                .filter(provider -> !row.paramByProvider().containsKey(provider))
                .map(provider ->
                    arguments(named(row.name() + " for " + provider, provider), row.rest())));
  }

  /** What every provider honours, a field set to null counting as absent. */
  static final List<String> HONOURED_BY_EVERY_PROVIDER =
      List.of(
          // What OpenAI's client writes back from an answer of an Ollama server, and of others
          WRITTEN_BACK + ",'tools':[" + PLAIN_TOOL + "]",
          HELLO + ",'tools':[]",
          "'messages':[{'role':'user','content':'Hello'},"
              + "{'role':'assistant','content':'Kestrel.','tool_calls':[]}]",
          HELLO + ",'tools':[{'type':'function','function':{'name':'f','strict':false}}]",
          HELLO + ",'tools':[{'type':'function','function':{'name':'f','strict':null}}]",
          HELLO + ",'tools':[" + PLAIN_TOOL + "],'tool_choice':'auto'",
          HELLO + ",'tools':[" + PLAIN_TOOL + "],'tool_choice':null",
          // Converse takes no tool choice without a tool, and auto is its default
          HELLO + ",'tool_choice':'auto'",
          HELLO + ",'tools':[],'tool_choice':'auto'",
          "'messages':[{'role':'system','content':'Be brief.','name':null},"
              + "{'role':'system','content':'In English.','name':null},"
              + "{'role':'user','content':'Hello','name':null},"
              + "{'role':'assistant','content':'Hi.','name':null},"
              + "{'role':'user','content':'Which room is free?'}]",
          "'messages':[{'role':'user','content':'Which room is free?'},"
              + "{'role':'assistant','content':'','tool_calls':["
              + CALL
              + "]},{'role':'tool','tool_call_id':'call_1','content':'Kestrel'}],"
              + "'tools':["
              + PLAIN_TOOL
              + "]",
          HELLO + ",'max_tokens':64",
          HELLO + ",'max_tokens':2147483647",
          HELLO + ",'max_tokens':64,'max_completion_tokens':null",
          HELLO + ",'seed':null,'frequency_penalty':null,'presence_penalty':null",
          HELLO + ",'response_format':null",
          HELLO + ",'response_format':{'type':'text'}",
          HELLO
              + ",'response_format':{'type':'json_schema','json_schema':{'name':'room',"
              + "'description':null,'schema':{'type':'object'},'strict':true}}",
          HELLO + ",'temperature':0.2,'top_p':0.9,'stop':['END'],'stream':true");

  static Stream<Arguments> honoured() {
    return Stream.concat(
        honouredElsewhere(),
        HONOURED_BY_EVERY_PROVIDER.stream()
            .flatMap(rest ->
                AirlockVersionDocument.PROVIDERS.stream()
                    .map(provider -> arguments(named(rest + " for " + provider, provider), rest))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("honoured")
  void givenAFieldTheModelsProviderHonours_whenParsed_thenAdmitted(String provider, String rest) {
    // Arrange
    String model = MODEL_ON.get(provider);

    // Act
    GatewayRequest request = parse(request(model, rest));

    // Assert
    assertThat(request.modelId()).isEqualTo(model);
  }

  /**
   * A tool call's arguments that are no JSON object: Converse takes a tool use's input as an object
   * alone (Decision 14), while an OpenAI or Ollama server judges what it is sent.
   */
  static Stream<Arguments> argumentsNoObject() {
    return Stream.of(
        arguments("no JSON", "{\"wing\":"),
        arguments("an array", "[\"north\"]"),
        arguments("a string", "\"north\""),
        arguments("a number", "42"),
        arguments("empty", ""),
        arguments("a key twice", "{\"wing\":\"north\",\"wing\":\"south\"}"),
        arguments("two values", "{} {}"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("argumentsNoObject")
  void givenToolCallArgumentsThatAreNoJsonObject_whenParsedForBedrock_thenRefusedAsField(
      String name, String arguments) {
    // Act
    GatewayRefusal refusal = refusal(withSecondCall(MODEL_ON.get(BEDROCK), arguments));

    // Assert: the path names the call, the message none of its text
    assertThat(refusal.reason()).isEqualTo("field");
    assertThat(refusal.param()).isEqualTo("messages[1].tool_calls[1].function.arguments");
    assertThat(refusal.getMessage()).doesNotContain("north");
    assertThat(refusal.getCause()).isNull();
  }

  static Stream<Arguments> argumentsNoObjectElsewhere() {
    return argumentsNoObject()
        .flatMap(row ->
            Stream.of(OPENAI, OLLAMA)
                .map(provider ->
                    arguments(named(row.get()[0] + " for " + provider, provider), row.get()[1])));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("argumentsNoObjectElsewhere")
  void givenToolCallArgumentsThatAreNoJsonObject_whenParsedForAnotherProvider_thenAdmitted(
      String provider, String arguments) {
    // Act
    GatewayRequest request = parse(withSecondCall(MODEL_ON.get(provider), arguments));

    // Assert
    assertThat(request.body().at("/messages/1/tool_calls/1/function/arguments").stringValue())
        .isEqualTo(arguments);
  }

  /** {@link #ROUND_TRIP} with the tools offered and a second call of these arguments. */
  private static String withSecondCall(String model, String arguments) {
    ObjectNode body = JSON.readValue(request(model, ROUND_TRIP), ObjectNode.class);
    ObjectNode call =
        ((ObjectNode) body.get("messages").get(1)).withArray("tool_calls").addObject();
    call.put("id", "call_2").put("type", "function");
    call.putObject("function").put("name", "find_rooms").put("arguments", arguments);
    body.putArray("tools").add(JSON.readTree(json(PLAIN_TOOL)));
    return JSON.writeValueAsString(body);
  }

  /**
   * Answers with a tool call as servers write them, which OpenAI's client reads, and the path of
   * what its {@code toParam()} writes back from each that a request would not otherwise hold.
   */
  static Stream<Arguments> writtenBack() {
    // Ollama 0.17.5's openai.ToolCall writes its index, with no omitempty
    String ollama =
        json(
            "{'id':'chatcmpl-1','object':'chat.completion','created':1,'model':'granite',"
                + "'system_fingerprint':'fp_ollama','choices':[{'index':0,'message':"
                + "{'role':'assistant','content':'','tool_calls':[{'id':'call_1','index':0,"
                + "'type':'function','function':{'name':'find_rooms','arguments':'{}'}}]},"
                + "'finish_reason':'tool_calls'}],'usage':{'prompt_tokens':9,"
                + "'completion_tokens':5,'total_tokens':14}}");
    String openAi =
        json(
            "{'id':'chatcmpl-2','object':'chat.completion','created':1,'model':'gpt',"
                + "'choices':[{'index':0,'message':{'role':'assistant','content':null,"
                + "'refusal':null,'annotations':[],'tool_calls':[{'id':'call_1',"
                + "'type':'function','function':{'name':'find_rooms','arguments':'{}'}}]},"
                + "'logprobs':null,'finish_reason':'tool_calls'}]}");
    String nulls =
        json(
            "{'id':'chatcmpl-3','object':'chat.completion','created':1,'model':'x',"
                + "'choices':[{'index':0,'message':{'role':'assistant','content':null,"
                + "'refusal':null,'audio':null,'function_call':null,'tool_calls':"
                + "[{'id':'call_1','type':'function','function':{'name':'find_rooms',"
                + "'arguments':'{}'}}]},'finish_reason':'tool_calls'}]}");
    return Stream.of(
            arguments("an Ollama server's answer", ollama, "/messages/1/tool_calls/0/index"),
            arguments("OpenAI's answer", openAi, "/messages/1/refusal"),
            arguments("an answer with audio and function_call null", nulls, "/messages/1/audio"))
        .flatMap(answer ->
            AirlockVersionDocument.PROVIDERS.stream()
                .map(provider ->
                    arguments(
                        named(answer.get()[0] + " for " + provider, provider),
                        answer.get()[1],
                        answer.get()[2])));
  }

  /** A tool round trip as OpenAI's own client makes it, whichever provider answered. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("writtenBack")
  void givenAnAnswerWrittenBackByOpenAisClient_whenTheToolRoundTripIsParsed_thenAdmitted(
      String provider, String answer, String writtenBack) throws Exception {
    // Arrange: the client reads the answer, writes its message back beside the tool's result,
    // and serialises the request as it sends it
    ChatCompletion completion = ObjectMappers.jsonMapper().readValue(answer, ChatCompletion.class);
    ChatCompletionCreateParams params =
        ChatCompletionCreateParams.builder()
            .model(MODEL_ON.get(provider))
            .addUserMessage("Which room is free?")
            .addTool(
                ChatCompletionFunctionTool.builder()
                    .function(FunctionDefinition.builder().name("find_rooms").build())
                    .build())
            .addMessage(completion.choices().getFirst().message().toParam())
            .addMessage(
                ChatCompletionToolMessageParam.builder()
                    .toolCallId("call_1")
                    .content("Kestrel")
                    .build())
            .build();
    byte[] sent = ObjectMappers.jsonMapper().writeValueAsBytes(params._body());

    // Act
    GatewayRequest request = parse(sent);

    // Assert: admitted, holding what the client wrote back
    assertThat(request.messageCount()).isEqualTo(3);
    assertThat(request.body().at(writtenBack).isMissingNode()).isFalse();
  }

  /**
   * An answer's message as OpenAI's Python client 3.57.0 sends it back, measured against that
   * client: appended to {@code messages} as the object it read, and as its {@code model_dump()}.
   * Both carry {@code annotations: []}, which OpenAI's answers hold.
   */
  static Stream<Arguments> writtenBackByPython() {
    String asRead =
        "'messages':[{'role':'user','content':'Which room is free?'},"
            + "{'annotations':[],'content':null,'refusal':null,'role':'assistant','tool_calls':"
            + "[{'function':{'arguments':'{}','name':'find_rooms'},'id':'call_1',"
            + "'type':'function'}]},{'role':'tool','tool_call_id':'call_1','content':'Kestrel'}],"
            + "'tools':[{'type':'function','function':{'name':'find_rooms'}}]";
    String dumped =
        "'messages':[{'role':'user','content':'Hi'},{'annotations':[],'audio':null,"
            + "'content':'Kestrel','function_call':null,'refusal':null,'role':'assistant',"
            + "'tool_calls':null},{'role':'user','content':'And?'}]";
    return Stream.of(
            arguments("the message object it read, a tool round trip", asRead),
            arguments("its model_dump()", dumped))
        .flatMap(row ->
            AirlockVersionDocument.PROVIDERS.stream()
                .map(provider ->
                    arguments(
                        named(row.get()[0] + " for " + provider, MODEL_ON.get(provider)),
                        row.get()[1])));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("writtenBackByPython")
  void givenAnAnswerWrittenBackByOpenAisPythonClient_whenParsed_thenAdmitted(
      String model, String rest) {
    // Act
    GatewayRequest request = parse(request(model, rest));

    // Assert: admitted, holding what the client wrote back
    assertThat(request.body().at("/messages/1/annotations").isArray()).isTrue();
  }

  static Stream<Arguments> counts() {
    return Stream.of(
        arguments(named("one message", HELLO), 1, 0, false, false),
        arguments(
            named(
                "a round trip with two tools, streamed, asking for the usage",
                ROUND_TRIP
                    + ",'tools':["
                    + TOOL
                    + ","
                    + PLAIN_TOOL
                    + "],'stream':true,'stream_options':{'include_usage':true}"),
            3,
            2,
            true,
            true),
        arguments(
            named(
                "streamed, not asking for the usage",
                HELLO + ",'stream':true,'stream_options':{'include_usage':false}"),
            1,
            0,
            true,
            false),
        arguments(
            named("streamed without stream_options", HELLO + ",'stream':true"), 1, 0, true, false),
        arguments(named("stream false", HELLO + ",'stream':false"), 1, 0, false, false),
        arguments(named("tools null", HELLO + ",'tools':null"), 1, 0, false, false),
        arguments(named("an empty tool list", HELLO + ",'tools':[]"), 1, 0, false, false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("counts")
  void givenARequest_whenParsed_thenItsCountsAndItsStreamAreRead(
      String rest, int messages, int tools, boolean stream, boolean usageAsked) {
    // Arrange
    byte[] received = request("gpt", rest).getBytes(UTF_8);

    // Act
    GatewayRequest request = parse(received);

    // Assert
    assertThat(request.messageCount()).isEqualTo(messages);
    assertThat(request.toolCount()).isEqualTo(tools);
    assertThat(request.stream()).isEqualTo(stream);
    assertThat(request.usageAsked()).isEqualTo(usageAsked);
    assertThat(request.bytes()).isEqualTo(received.length);
  }

  /** Every field the gateway admits, in one request. */
  static final String EVERY_FIELD =
      ROUND_TRIP
          + ",'tools':["
          + TOOL
          + "],'tool_choice':'auto','temperature':0.70,'top_p':1.0,'max_tokens':256,"
          + "'max_completion_tokens':128,'stop':['END','STOP'],'seed':123456789012345678901234567890,"
          + "'frequency_penalty':0.1000000000000000055511151231257827,'presence_penalty':-0.50,"
          + "'response_format':{'type':'json_schema','json_schema':{'name':'room','description':'A"
          + " room','schema':{'type':'object','properties':{'floor':"
          + "{'type':'integer','minimum':1.0}}},'strict':true}}";

  @Test
  void givenARequest_whenUpstreamBodyMade_thenTheModelIsReplacedAndEveryOtherValueKept() {
    // Arrange
    GatewayRequest request = parse(request("gpt", EVERY_FIELD));
    ObjectNode received = request.body().deepCopy();

    // Act
    ObjectNode upstream = request.upstreamBody("gpt-5.1-mini");

    // Assert: the received value untouched, and the copy the same but for its model
    assertThat(request.body()).isEqualTo(received);
    assertThat(upstream.get("model").stringValue()).isEqualTo("gpt-5.1-mini");
    assertThat(upstream.has("stream_options")).isFalse();
    assertThat(without(upstream, "model")).isEqualTo(without(received, "model"));
  }

  @Test
  void givenARequest_whenUpstreamBodyWritten_thenNumbersKeepTheirWrittenForm() {
    // Arrange
    GatewayRequest request = parse(request("gpt", EVERY_FIELD));

    // Act
    String written = JSON.writeValueAsString(request.upstreamBody("gpt-5.1-mini"));

    // Assert
    assertThat(written)
        .contains(
            "\"temperature\":0.70",
            "\"top_p\":1.0",
            "\"seed\":123456789012345678901234567890",
            "\"frequency_penalty\":0.1000000000000000055511151231257827",
            "\"presence_penalty\":-0.50",
            "\"minimum\":1.0");
  }

  static Stream<Arguments> streamed() {
    return Stream.of(
        arguments(named("without stream_options", HELLO + ",'stream':true"), false),
        arguments(
            named(
                "not asking for the usage",
                HELLO + ",'stream':true,'stream_options':{'include_usage':false}"),
            false),
        arguments(
            named(
                "asking for the usage",
                HELLO + ",'stream':true,'stream_options':{'include_usage':true}"),
            true),
        arguments(
            named("with empty stream_options", HELLO + ",'stream':true,'stream_options':{}"),
            false),
        arguments(
            named(
                "with include_usage null",
                HELLO + ",'stream':true,'stream_options':{'include_usage':null}"),
            false),
        arguments(
            named("with stream_options null", HELLO + ",'stream':true,'stream_options':null"),
            false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("streamed")
  void givenAStreamedRequest_whenUpstreamBodyMade_thenTheModelsServerIsAskedForTheUsage(
      String rest, boolean usageAsked) {
    // Arrange
    GatewayRequest request = parse(request("granite", rest));
    ObjectNode received = request.body().deepCopy();

    // Act
    ObjectNode upstream = request.upstreamBody("granite4.1:8b");

    // Assert: always asked of the model's server, relayed only when the caller asked
    assertThat(request.usageAsked()).isEqualTo(usageAsked);
    assertThat(upstream.get("stream_options"))
        .isEqualTo(EXACT.readTree("{\"include_usage\":true}"));
    assertThat(upstream.get("model").stringValue()).isEqualTo("granite4.1:8b");
    assertThat(without(upstream, "model", "stream_options"))
        .isEqualTo(without(received, "model", "stream_options"));
    assertThat(request.body()).isEqualTo(received);
  }

  static ObjectNode without(ObjectNode node, String... keys) {
    ObjectNode copy = node.deepCopy();
    copy.remove(List.of(keys));
    return copy;
  }

  static Stream<Arguments> texts() {
    return Stream.of(
        arguments(named("accents", "Grüße aus Zürich: café, naïve façade, smørrebrød")),
        arguments(named("a right-to-left script", "שלום, איזה חדר פנוי? مرحبا، أي غرفة متاحة؟")),
        arguments(named("an emoji outside the basic plane", "Room 🦊 is free 𝄞 after two")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("texts")
  void givenTextBeyondAscii_whenParsedAndSentUpstream_thenTheSameStringsAreWrittenBack(
      String text) {
    // Arrange
    byte[] received =
        request(
                "nova",
                "'messages':[{'role':'user','content':'"
                    + text
                    + "'}],'tools':[{'type':'function','function':{'name':'find_rooms',"
                    + "'description':'"
                    + text
                    + "'}}]")
            .getBytes(UTF_8);

    // Act
    GatewayRequest request = parse(received);
    byte[] sent = JSON.writeValueAsBytes(request.upstreamBody("amazon.nova-pro-v1:0"));

    // Assert: the received length, and the strings written back as they came, not escaped
    assertThat(request.bytes()).isEqualTo(received.length);
    JsonNode upstream = JSON.readTree(sent);
    assertThat(upstream.at("/messages/0/content").stringValue()).isEqualTo(text);
    assertThat(upstream.at("/tools/0/function/description").stringValue()).isEqualTo(text);
    assertThat(new String(sent, UTF_8)).contains(text);
  }

  /** A refusal's message may reach a log: it names the gateway's paths, never the caller's text. */
  static Stream<Arguments> callersText() {
    return Stream.of(
        arguments(
            named("a key nobody defines", request("gpt", HELLO + ",'kestrel_wing_north':1")),
            "kestrel_wing_north"),
        arguments(
            named(
                "a key inside a message",
                request("gpt", "'messages':[{'role':'user','content':'Hi','kestrel_wing':1}]")),
            "kestrel_wing"),
        arguments(
            named(
                "a role nobody defines",
                request("gpt", "'messages':[{'role':'kestrel_wing','content':'Hi'}]")),
            "kestrel_wing"),
        arguments(
            named(
                "a part of another type",
                request(
                    "gpt",
                    "'messages':[{'role':'user','content':[{'type':'kestrel_wing','x':1}]}]")),
            "kestrel_wing"),
        arguments(named("a model not offered", request("kestrel_wing", HELLO)), "kestrel_wing"),
        arguments(
            named("a key twice", request("gpt", HELLO + ",'kestrel_wing':1,'kestrel_wing':2")),
            "kestrel_wing"),
        arguments(
            named("a field Bedrock cannot honour", request("nova", HELLO + ",'seed':4242424242")),
            "4242424242"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("callersText")
  void givenARefusedBody_whenRefused_thenTheMessageHoldsNoneOfTheCallersText(
      String body, String callersText) {
    // Act
    GatewayRefusal refusal = refusal(body);

    // Assert: nor in a cause, whose parser's message may quote the body
    assertThat(refusal.getMessage()).isNotBlank().doesNotContain(callersText);
    assertThat(refusal.getCause()).isNull();
  }

  static Stream<Arguments> reasons() {
    return Stream.of(
        arguments("invalid", 400, "invalid"),
        arguments("field", 400, "field"),
        arguments("unsupported", 400, "unsupported"),
        arguments("on_behalf_of_person", 400, "on_behalf_of_person"),
        arguments("on_behalf_of_invalid", 400, "on_behalf_of_invalid"),
        arguments("role", 403, "forbidden"),
        arguments("client", 403, "forbidden"),
        arguments("on_behalf_of_unlisted", 403, "forbidden"),
        arguments("model", 404, "model_not_found"),
        arguments("size", 413, "request_too_large"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("reasons")
  void givenAReason_whenRefused_thenItAnswersItsStatusAndCode(
      String reason, int status, String code) {
    // Act
    GatewayRefusal refusal = new GatewayRefusal(reason, null, "refused");

    // Assert
    assertThat(refusal.status()).isEqualTo(status);
    assertThat(refusal.code()).isEqualTo(code);
    assertThat(refusal.reason()).isEqualTo(reason);
    assertThat(refusal.getMessage()).isEqualTo("refused");
  }

  @Test
  void givenAReasonOutsideTheSet_whenRefused_thenRefusedItself() {
    // Act
    Throwable thrown = catchThrowable(() -> new GatewayRefusal("tester", null, "refused"));

    // Assert
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
  }
}
