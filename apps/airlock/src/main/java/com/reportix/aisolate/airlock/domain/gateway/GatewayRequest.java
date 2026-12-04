package com.reportix.aisolate.airlock.domain.gateway;

import static com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal.FIELD;
import static com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal.INVALID;
import static com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal.MODEL;
import static com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal.UNSUPPORTED;

import com.reportix.aisolate.airlock.domain.chat.audit.AuditSeal;
import com.reportix.aisolate.config.AirlockVersionDocument;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A caller's OpenAI chat completion request as a gateway admits it: the one JSON value that is
 * checked, sealed as the request line's {@code request} and sent to the model's server.
 *
 * <p>{@link #parse} refuses the first fault in this order: a body that is not one JSON object in
 * UTF-8 with each key once, or nested deeper than {@value #MAX_DEPTH} ({@code invalid}); one whose
 * canonical form, which its request line seals, is past the limit ({@code size}, 413); a field the
 * gateway does not admit or a shape it does not take ({@code field}); a model it does not offer
 * ({@code model}, 404); a field the model's provider cannot honour ({@code unsupported}). Nothing
 * is dropped: what the gateway does not take is refused. A field set to null counts as absent, so a
 * required one set to null is refused and an optional one passes every rule; a field the gateway
 * does not admit is refused whatever its value.
 *
 * @param body the request as received, never changed: {@link #upstreamBody} copies it
 * @param modelId the gateway's id of the model asked for, one of its models
 * @param stream whether the caller asked for the answer streamed
 * @param usageAsked whether the caller asked for the token counts of a streamed answer; false for
 *     an answer not streamed, which holds them anyway
 * @param messageCount the messages the request holds, at least one
 * @param toolCount the caller's tools it offers, 0 without
 * @param bytes the length of the body as received
 */
public record GatewayRequest(
    ObjectNode body,
    String modelId,
    boolean stream,
    boolean usageAsked,
    int messageCount,
    int toolCount,
    long bytes) {

  /**
   * How deep a body may nest, the body itself the first level. Its request line holds it a level
   * deeper, and a reader that opens the line holds it deeper again in its own answer, while Jackson
   * reads and writes 500 levels and no more by default: a body near that limit would pass every
   * check and leave a line that cannot be built, or one no reader can open. 128 leaves that room
   * several times over and is far deeper than a tool's parameters or a response format's schema
   * need.
   */
  public static final int MAX_DEPTH = 128;

  /**
   * The longest a number may be once written in full, without an exponent: Jackson's own bound on a
   * number's written length, which every reader of the trail parses under. A decimal is kept as it
   * came, so {@code 1e-1200} is a few characters here, but a reader that writes it in full ({@code
   * 0.000…1}, as the backend stores a line in clear) would write 1,202 characters that no reader
   * could read back, and {@code 1e9999} ten thousand.
   */
  public static final int MAX_NUMBER_LENGTH = StreamReadConstraints.DEFAULT_MAX_NUM_LEN;

  /**
   * Jackson writes no decimal in full whose scale passes this either way ({@code
   * GeneratorBase.MAX_BIG_DECIMAL_SCALE}), a zero among them, which it would otherwise write as
   * {@code 0}.
   */
  private static final int MAX_PLAIN_SCALE = 9999;

  /**
   * A duplicate key refused, since it could be read one way here and another way by the model's
   * server; no deeper than {@link #MAX_DEPTH}; numbers as written, so that {@code 0.70} reaches the
   * model as {@code 0.70} and a number past a double's range or precision keeps its value; one
   * value and nothing after it.
   */
  private static final JsonMapper JSON =
      JsonMapper.builder(
              JsonFactory.builder()
                  .streamReadConstraints(
                      StreamReadConstraints.builder().maxNestingDepth(MAX_DEPTH).build())
                  .build())
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final Set<String> FIELDS =
      Set.of(
          "model",
          "messages",
          "tools",
          "tool_choice",
          "stream",
          "stream_options",
          "temperature",
          "top_p",
          "max_tokens",
          "max_completion_tokens",
          "stop",
          "seed",
          "frequency_penalty",
          "presence_penalty",
          "response_format");

  private static final List<String> NUMBERS =
      List.of("temperature", "top_p", "frequency_penalty", "presence_penalty");

  private static final List<String> INTEGERS =
      List.of("max_tokens", "max_completion_tokens", "seed");

  private static final String SYSTEM = "system";
  private static final String DEVELOPER = "developer";
  private static final String ASSISTANT = "assistant";
  private static final String TOOL = "tool";

  /** Each role and the fields its messages may hold. */
  private static final Map<String, Set<String>> MESSAGE_FIELDS =
      Map.ofEntries(
          Map.entry(SYSTEM, Set.of("role", "content", "name")),
          Map.entry(DEVELOPER, Set.of("role", "content", "name")),
          Map.entry("user", Set.of("role", "content", "name")),
          Map.entry(
              ASSISTANT,
              Set.of(
                  "role",
                  "content",
                  "name",
                  "tool_calls",
                  "refusal",
                  "audio",
                  "function_call",
                  "annotations")),
          Map.entry(TOOL, Set.of("role", "content", "tool_call_id")));

  private static final String ROLES = "system, developer, user, assistant or tool";

  private static final Set<String> FUNCTION = Set.of("function");

  private static final Set<String> TOOL_CHOICES = Set.of("none", "auto", "required");

  private static final String TOOL_CHOICE_RULE = "must be none, auto, required or a function";

  private static final Set<String> FORMATS = Set.of("text", "json_object", "json_schema");

  /**
   * Parses and checks what a caller sent.
   *
   * @param received the body as it came, within {@code maxBytes}
   * @param maxBytes {@code platform.gateway.maxRequestBytes}, which also bounds the canonical form
   *     the request line seals: written as a decimal, a number can be longer than it came ({@code
   *     1e-6} is {@code 0.000001}), and {@code parameters} and {@code schema} take any JSON, so a
   *     body within the limit could make a line the backend refuses for good, after its model was
   *     called
   * @param gatewayModels the gateway's models by id, the only ones a caller may name
   * @param providerOf the catalogue's provider of each of the gateway's models
   * @throws GatewayRefusal for the first fault, in the order above
   */
  public static GatewayRequest parse(
      byte[] received,
      long maxBytes,
      List<String> gatewayModels,
      UnaryOperator<String> providerOf) {
    ObjectNode body = jsonObject(received);
    if (AuditSeal.canonical(body).length > maxBytes) {
      throw GatewayRefusal.tooLarge();
    }
    checkShapes(body);
    String modelId = body.get("model").stringValue();
    if (!gatewayModels.contains(modelId)) {
      throw new GatewayRefusal(MODEL, "model", "model: this gateway offers no such model");
    }
    checkHonoured(providerOf.apply(modelId), new At(body, ""));
    // The shapes are checked: a field absent or null reads as false, or as no tool
    boolean stream = body.path("stream").booleanValue(false);
    return new GatewayRequest(
        body,
        modelId,
        stream,
        stream && body.path("stream_options").path("include_usage").booleanValue(false),
        body.get("messages").size(),
        body.path("tools").size(),
        received.length);
  }

  /**
   * What the model's server is sent: a copy of the request with {@code model} its catalogue name
   * and, when streamed, {@code stream_options.include_usage} true, since the gateway always asks
   * for the token counts and relays them only when the caller asked. Every other value is the
   * received one.
   *
   * @param modelName the catalogue's name of the model, which its server knows it by
   */
  public ObjectNode upstreamBody(String modelName) {
    Objects.requireNonNull(modelName, "modelName");
    ObjectNode upstream = body.deepCopy();
    upstream.put("model", modelName);
    if (stream) {
      ObjectNode options =
          upstream.get("stream_options") instanceof ObjectNode given
              ? given
              : upstream.putObject("stream_options");
      options.put("include_usage", true);
    }
    return upstream;
  }

  private static ObjectNode jsonObject(byte[] received) {
    String text;
    try {
      // Strict, so that no byte is replaced: what is read must be what was sent
      text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(received))
              .toString();
    } catch (CharacterCodingException e) {
      throw new GatewayRefusal(INVALID, null, "the body is not UTF-8");
    }
    JsonNode parsed;
    try {
      // From the decoded text, not the bytes, which the parser would take for UTF-16 or UTF-32 if
      // they looked like it
      parsed = JSON.readTree(text);
    } catch (StreamConstraintsException e) {
      // The depth, or a number of more than 1000 characters: the parser's own limits
      throw new GatewayRefusal(
          INVALID,
          null,
          "the body nests deeper than " + MAX_DEPTH + " or holds a number past what is read");
    } catch (JacksonException e) {
      // The parser's message may quote the body, a duplicate key among it: none of it goes on
      throw new GatewayRefusal(INVALID, null, "the body is not one JSON value with each key once");
    }
    if (!parsed.isObject()) {
      throw new GatewayRefusal(INVALID, null, "the body is not a JSON object");
    }
    if (!unicode(parsed)) {
      // An escaped lone surrogate is valid JSON, but no UTF-8 carries it: what was sealed and
      // sent could not be what was read
      throw new GatewayRefusal(INVALID, null, "the body holds a string that is not Unicode");
    }
    if (!readableInFull(parsed)) {
      throw new GatewayRefusal(
          INVALID,
          null,
          "the body holds a number longer than "
              + MAX_NUMBER_LENGTH
              + " characters written in full");
    }
    return (ObjectNode) parsed;
  }

  /** Whether every number of the value, written in full, is within {@link #MAX_NUMBER_LENGTH}. */
  private static boolean readableInFull(JsonNode node) {
    if (node.isBigDecimal()) {
      BigDecimal value = node.decimalValue();
      return Math.abs((long) value.scale()) <= MAX_PLAIN_SCALE
          && plainLength(value) <= MAX_NUMBER_LENGTH;
    }
    for (JsonNode child : node) {
      if (!readableInFull(child)) return false;
    }
    return true;
  }

  /**
   * The length of {@link BigDecimal#toPlainString}, counted rather than written: {@code
   * 1e-999999999} would be a gigabyte of zeros. The parser's own bound keeps an integer, which has
   * no exponent, within it already.
   */
  private static long plainLength(BigDecimal value) {
    long sign = value.signum() < 0 ? 1 : 0;
    long digits = value.precision();
    long scale = value.scale();
    if (scale <= 0) {
      // The digits and as many zeros as the scale is below zero; a zero is "0" whatever its scale
      return value.signum() == 0 ? 1 : sign + digits - scale;
    }
    // A point among the digits, or "0." and the zeros before them
    return digits > scale ? sign + digits + 1 : sign + 2 + scale;
  }

  private static boolean unicode(JsonNode node) {
    if (node.isString()) {
      return unicode(node.stringValue());
    }
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> property : node.properties()) {
        if (!unicode(property.getKey()) || !unicode(property.getValue())) {
          return false;
        }
      }
    }
    if (node.isArray()) {
      for (JsonNode element : node.values()) {
        if (!unicode(element)) {
          return false;
        }
      }
    }
    return true;
  }

  private static boolean unicode(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (Character.isHighSurrogate(c)
          && i + 1 < text.length()
          && Character.isLowSurrogate(text.charAt(i + 1))) {
        i++;
      } else if (Character.isSurrogate(c)) {
        return false;
      }
    }
    return true;
  }

  /** The fields a request may hold, and their shapes. */
  private static void checkShapes(ObjectNode received) {
    At body = new At(received, "");
    body.only(FIELDS);
    body.get("model").string(true);
    At messages = body.get("messages");
    if (messages.array(true).isEmpty()) {
      throw messages.refuse("must hold at least one message");
    }
    for (int i = 0; i < messages.value().size(); i++) {
      checkMessage(messages.get(i));
    }
    checkTools(body.get("tools"));
    checkToolChoice(body.get("tool_choice"));
    checkResponseFormat(body.get("response_format"));
    checkStop(body.get("stop"));
    NUMBERS.forEach(key -> body.get(key).number());
    INTEGERS.forEach(key -> body.get(key).integer());
    boolean stream = Boolean.TRUE.equals(body.get("stream").bool());
    At options = body.get("stream_options");
    if (options.object(false) != null) {
      if (!stream) {
        throw options.refuse("is admitted only beside stream true");
      }
      options.only(Set.of("include_usage"));
      options.get("include_usage").bool();
    }
  }

  private static void checkMessage(At message) {
    message.item();
    String role = message.get("role").word(MESSAGE_FIELDS.keySet(), ROLES);
    message.only(MESSAGE_FIELDS.get(role));
    if (MESSAGE_FIELDS.get(role).contains("name")) {
      message.get("name").string(false);
    }
    if (TOOL.equals(role)) {
      message.get("tool_call_id").string(true);
    }
    if (!ASSISTANT.equals(role)) {
      checkContent(message.get("content"), true);
      return;
    }
    At calls = message.get("tool_calls");
    int callCount = 0;
    if (calls.array(false) != null) {
      callCount = calls.value().size();
      for (int i = 0; i < callCount; i++) {
        checkToolCall(calls.get(i));
      }
    }
    // OpenAI's client writes an answer's refusal, audio and function call back, null when the
    // answer had none, so that a tool round trip works whatever the provider; a value is no request
    for (String writtenBack : List.of("refusal", "audio", "function_call")) {
      At field = message.get(writtenBack);
      if (field.given()) {
        throw field.refuse("must be null");
      }
    }
    // OpenAI's answers hold annotations, an empty list without citations, which OpenAI's Python
    // client writes back as it read them; a citation is no request either
    At annotations = message.get("annotations");
    if (annotations.given() && !(annotations.value().isArray() && annotations.value().isEmpty())) {
      throw annotations.refuse("must be null or empty");
    }
    At content = message.get("content");
    if (!content.given() && callCount == 0) {
      throw content.refuse("is required without tool calls");
    }
    checkContent(content, false);
  }

  /** A string, or parts of type text alone. */
  private static void checkContent(At content, boolean required) {
    if (!content.given()) {
      if (required) {
        throw content.refuse("is required");
      }
      return;
    }
    if (content.value().isString()) {
      return;
    }
    if (!content.value().isArray()) {
      throw content.refuse("must be a string or an array of text parts");
    }
    if (content.value().isEmpty()) {
      throw content.refuse("must hold at least one part");
    }
    for (int i = 0; i < content.value().size(); i++) {
      At part = content.get(i);
      part.item();
      part.get("type").word(Set.of("text"), "text");
      part.only(Set.of("type", "text"));
      part.get("text").string(true);
    }
  }

  private static void checkToolCall(At call) {
    call.item();
    call.get("type").word(FUNCTION, "function");
    call.only(Set.of("id", "index", "type", "function"));
    call.get("id").string(true);
    // Ollama's answers number their tool calls and OpenAI's client writes the number back; it goes
    // on as received to an OpenAI or Ollama server, and Converse has no field for it
    call.get("index").integer();
    At function = call.get("function");
    function.object(true);
    function.only(Set.of("name", "arguments"));
    function.get("name").string(true);
    function.get("arguments").string(true);
  }

  private static void checkTools(At tools) {
    if (tools.array(false) == null) {
      return;
    }
    for (int i = 0; i < tools.value().size(); i++) {
      At tool = tools.get(i);
      tool.item();
      tool.get("type").word(FUNCTION, "function");
      tool.only(Set.of("type", "function"));
      At function = tool.get("function");
      function.object(true);
      function.only(Set.of("name", "description", "parameters", "strict"));
      function.get("name").string(true);
      function.get("description").string(false);
      // The caller's JSON Schema, which its model's server judges
      function.get("parameters").object(false);
      function.get("strict").bool();
    }
  }

  private static void checkToolChoice(At choice) {
    if (!choice.given()) {
      return;
    }
    if (choice.value().isString()) {
      if (!TOOL_CHOICES.contains(choice.value().stringValue())) {
        throw choice.refuse(TOOL_CHOICE_RULE);
      }
      return;
    }
    if (!choice.value().isObject()) {
      throw choice.refuse(TOOL_CHOICE_RULE);
    }
    choice.get("type").word(FUNCTION, "function");
    choice.only(Set.of("type", "function"));
    At function = choice.get("function");
    function.object(true);
    function.only(Set.of("name"));
    function.get("name").string(true);
  }

  private static void checkResponseFormat(At format) {
    if (format.object(false) == null) {
      return;
    }
    String type = format.get("type").word(FORMATS, "text, json_object or json_schema");
    if (!"json_schema".equals(type)) {
      format.only(Set.of("type"));
      return;
    }
    format.only(Set.of("type", "json_schema"));
    At schema = format.get("json_schema");
    schema.object(true);
    schema.only(Set.of("name", "description", "schema", "strict"));
    // OpenAI's server requires the name; without a schema an Ollama model answers in words and a
    // Bedrock model has nothing to hold its answer to
    schema.get("name").string(true);
    schema.get("description").string(false);
    schema.get("schema").object(true);
    schema.get("strict").bool();
  }

  private static void checkStop(At stop) {
    if (!stop.given() || stop.value().isString()) {
      return;
    }
    if (!stop.value().isArray() || stop.value().isEmpty() || stop.value().size() > 4) {
      throw stop.refuse("must be a string or 1 to 4 strings");
    }
    for (int i = 0; i < stop.value().size(); i++) {
      At word = stop.get(i);
      if (!word.value().isString()) {
        throw word.refuse("must be a string");
      }
    }
  }

  /** What a provider cannot honour is refused for its models, never dropped. */
  private static void checkHonoured(String provider, At body) {
    if (provider == null) {
      throw new IllegalStateException("the catalogue names no provider for a gateway's model");
    }
    switch (provider) {
      // Its server judges its own model
      case AirlockVersionDocument.OPENAI -> {}
      case AirlockVersionDocument.OLLAMA -> checkOllama(body);
      case AirlockVersionDocument.BEDROCK -> checkBedrock(body);
      default -> throw new IllegalStateException("no rules for the provider " + provider);
    }
  }

  /**
   * Ollama 0.17.5 ignored {@code max_completion_tokens}, and called the tool with {@code
   * tool_choice} {@code none} or {@code required}: its OpenAI layer has no field for either. Its
   * layer has no place for a tool's {@code strict}, for a message's {@code name} but a tool
   * message's, nor for a schema's {@code description}, guidance the model never sees. It passes a
   * {@code developer} message on unmapped, where its templates and its truncation know {@code
   * system} alone, and makes each part of a tool message a tool result of its own without the
   * call's id (GatewayRequestTest says what its source holds).
   */
  private static void checkOllama(At body) {
    body.get("max_completion_tokens").unhonoured();
    At format = body.get("response_format");
    if (format.given()) {
      format.get("json_schema").get("description").unhonoured();
    }
    At choice = body.get("tool_choice");
    if (choice.given() && !"auto".equals(choice.value().stringValue(null))) {
      throw choice.unsupported();
    }
    checkNoStrictTool(body);
    checkNoName(body);
    At messages = body.get("messages");
    for (int i = 0; i < messages.value().size(); i++) {
      At message = messages.get(i);
      String role = message.value().get("role").stringValue();
      if (DEVELOPER.equals(role)) {
        throw message.get("role").unsupported("this model cannot honour this role");
      }
      if (TOOL.equals(role) && message.value().get("content").isArray()) {
        throw message
            .get("content")
            .unsupported("this model takes a tool result as a string alone");
      }
    }
  }

  /**
   * Converse has no seed and no penalties, no way to forbid the tools but to offer none, no JSON
   * mode without a schema, no strict tool, no name on a message, one token limit of 32 bits, its
   * system blocks before every message, and refuses an assistant message without content, a blank
   * text block among it, and tool calls or tool results without the tools offered, which the
   * gateway does not invent. Its tool choice lives beside the tools, so one that asks for a tool
   * needs them. A tool use's input is a JSON object: arguments that are none have no form in it,
   * and are refused as a shape ({@code field}, Decision 14) among the provider's rules, after the
   * model, since an OpenAI or Ollama server judges them itself.
   */
  private static void checkBedrock(At body) {
    body.get("seed").unhonoured();
    body.get("frequency_penalty").unhonoured();
    body.get("presence_penalty").unhonoured();
    At choice = body.get("tool_choice");
    if (choice.given() && "none".equals(choice.value().stringValue(null))) {
      throw choice.unsupported();
    }
    if (body.get("response_format").given()) {
      At type = body.get("response_format").get("type");
      if ("json_object".equals(type.value().stringValue())) {
        throw type.unsupported();
      }
    }
    checkNoStrictTool(body);
    checkNoName(body);
    if (body.get("max_tokens").given() && body.get("max_completion_tokens").given()) {
      throw body.get("max_tokens")
          .unsupported("this model takes max_tokens or max_completion_tokens, not both");
    }
    for (String limit : List.of("max_tokens", "max_completion_tokens")) {
      At tokens = body.get(limit);
      if (tokens.given() && !tokens.value().canConvertToInt()) {
        throw tokens.unsupported("this model takes a token limit of at most 2147483647");
      }
    }
    At messages = body.get("messages");
    boolean noTools = !body.get("tools").given() || body.get("tools").value().isEmpty();
    // none is refused above: what is left asks for a tool, or for any
    if (choice.given() && !"auto".equals(choice.value().stringValue(null)) && noTools) {
      throw choice.unsupported("this model needs the tools offered beside this tool choice");
    }
    if (noTools) {
      for (int i = 0; i < messages.value().size(); i++) {
        JsonNode message = messages.value().get(i);
        if (TOOL.equals(message.get("role").stringValue())
            || hasToolCalls(message.get("tool_calls"))) {
          throw body.get("tools")
              .unsupported("this model needs the tools offered beside tool calls and results");
        }
      }
    }
    boolean otherSeen = false;
    for (int i = 0; i < messages.value().size(); i++) {
      At message = messages.get(i);
      String role = message.value().get("role").stringValue();
      if (SYSTEM.equals(role) || DEVELOPER.equals(role)) {
        if (otherSeen) {
          throw message
              .get("role")
              .unsupported("this model takes system and developer messages ahead of all others");
        }
        continue;
      }
      otherSeen = true;
      if (ASSISTANT.equals(role)
          && !hasText(message.value().get("content"))
          && !hasToolCalls(message.value().get("tool_calls"))) {
        throw message
            .get("content")
            .unsupported("this model needs text or tool calls in an assistant message");
      }
      if (hasToolCalls(message.value().get("tool_calls"))) {
        At calls = message.get("tool_calls");
        for (int j = 0; j < calls.value().size(); j++) {
          At arguments = calls.get(j).get("function").get("arguments");
          if (!jsonObject(arguments.value().stringValue())) {
            throw arguments.refuse("must hold a JSON object for this model");
          }
        }
      }
    }
  }

  /** Whether {@code text} is one JSON object, each key once, as the body is read. */
  private static boolean jsonObject(String text) {
    try {
      return JSON.readTree(text).isObject();
    } catch (JacksonException notJson) {
      // Its message may quote the arguments: none of it goes on
      return false;
    }
  }

  private static void checkNoStrictTool(At body) {
    At tools = body.get("tools");
    if (!tools.given()) {
      return;
    }
    for (int i = 0; i < tools.value().size(); i++) {
      At strict = tools.get(i).get("function").get("strict");
      if (Boolean.TRUE.equals(strict.bool())) {
        throw strict.unsupported();
      }
    }
  }

  private static void checkNoName(At body) {
    At messages = body.get("messages");
    for (int i = 0; i < messages.value().size(); i++) {
      messages.get(i).get("name").unhonoured();
    }
  }

  private static boolean hasText(JsonNode content) {
    if (content == null || content.isNull()) {
      return false;
    }
    if (content.isString()) {
      return !content.stringValue().isBlank();
    }
    for (JsonNode part : content.values()) {
      if (!part.get("text").stringValue().isBlank()) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasToolCalls(JsonNode calls) {
    return calls != null && calls.isArray() && !calls.isEmpty();
  }

  /**
   * A value of the body, null when absent, and the path a refusal names it by: {@code
   * messages[2].content[0].type}, empty for the body itself.
   */
  private record At(JsonNode value, String path) {

    At get(String key) {
      return new At(value == null ? null : value.get(key), path.isEmpty() ? key : path + "." + key);
    }

    At get(int index) {
      return new At(value.get(index), path + "[" + index + "]");
    }

    /** Present and not null: a field set to null counts as absent. */
    boolean given() {
      return value != null && !value.isNull();
    }

    GatewayRefusal refuse(String rule) {
      return new GatewayRefusal(FIELD, path, path + " " + rule);
    }

    GatewayRefusal unsupported(String why) {
      return new GatewayRefusal(UNSUPPORTED, path, path + ": " + why);
    }

    GatewayRefusal unsupported() {
      return unsupported("this model cannot honour it");
    }

    void unhonoured() {
      if (given()) {
        throw unsupported();
      }
    }

    /** Refuses a key not admitted here, whatever its value. */
    void only(Set<String> admitted) {
      for (String key : value.propertyNames()) {
        if (!admitted.contains(key)) {
          // The key is the caller's: param names it to the caller, the message, which may reach a
          // log, does not
          String message;
          if (!path.isEmpty()) {
            message = path + " holds a field the gateway does not admit";
          } else if ("user".equals(key)) {
            message = "user is not admitted: the person comes from the token";
          } else {
            message = "the request holds a field the gateway does not admit";
          }
          throw new GatewayRefusal(FIELD, get(key).path(), message);
        }
      }
    }

    /** An element of an array, which must be an object. */
    void item() {
      if (!given() || !value.isObject()) {
        throw refuse("must be an object");
      }
    }

    String string(boolean required) {
      if (!given()) {
        if (required) {
          throw refuse("is required");
        }
        return null;
      }
      if (!value.isString()) {
        throw refuse("must be a string");
      }
      return value.stringValue();
    }

    /** One of the words, which {@code wording} lists for the caller. */
    String word(Set<String> words, String wording) {
      String word = string(true);
      if (!words.contains(word)) {
        throw refuse("must be " + wording);
      }
      return word;
    }

    ObjectNode object(boolean required) {
      if (!given()) {
        if (required) {
          throw refuse("is required");
        }
        return null;
      }
      if (!value.isObject()) {
        throw refuse("must be an object");
      }
      return (ObjectNode) value;
    }

    JsonNode array(boolean required) {
      if (!given()) {
        if (required) {
          throw refuse("is required");
        }
        return null;
      }
      if (!value.isArray()) {
        throw refuse("must be an array");
      }
      return value;
    }

    Boolean bool() {
      if (!given()) {
        return null;
      }
      if (!value.isBoolean()) {
        throw refuse("must be true or false");
      }
      return value.booleanValue();
    }

    void number() {
      if (given() && !value.isNumber()) {
        throw refuse("must be a number");
      }
    }

    /** Written without a fraction or an exponent, as the model's servers read an integer. */
    void integer() {
      if (given() && !value.isIntegralNumber()) {
        throw refuse("must be an integer");
      }
    }
  }
}
