package com.reportix.aisolate.airlock.domain.openai;

import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.airlock.domain.chat.QuestionRule;
import com.reportix.aisolate.airlock.domain.chat.audit.RequestFormat;
import com.reportix.aisolate.sdk.Conversation;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A request in OpenAI's chat completion format, as an airlock reads it: the question, the earlier
 * questions the caller carries, whether it sent system text the exchange ignores, and whether it
 * asked for a stream. Nothing else in the body is read.
 *
 * <p>{@link #parse} refuses the first fault, in this order. The body: UTF-8, one JSON value with
 * each key once, an object, no string holding a lone surrogate. Its top-level keys in the body's
 * order: a key the airlock knows and refuses ({@code tools}, {@code tool_choice}) or does not take.
 * Then the values, in a fixed order: {@code model}, {@code messages} one message after the other,
 * {@code stream}, {@code stream_options}, {@code n}, {@code response_format}. Every one of these is
 * a 400. Then {@code model}, which must be the airlock's id (404). A key whose value is null counts
 * as absent, everywhere. {@code conformance/README.md} spells out each check and its message;
 * {@code conformance/cases/openai/request.json} pins them for both runtimes.
 *
 * <p>Its {@code toString} prints no question: like a stored question, a carried one is what the
 * person typed.
 *
 * @param question the last message's text, the question
 * @param earlierQuestions the text of each earlier user message, oldest first, the last {@value
 *     Conversation#MAX_QUESTIONS}; each was held to the question's rule, as the question was
 * @param callerSystemText whether the body held a system or developer message, which the exchange
 *     never reads
 * @param stream whether the caller asked for the answer streamed
 */
public record CompletionRequest(
    String question, List<String> earlierQuestions, boolean callerSystemText, boolean stream) {

  /**
   * A key given twice refused, since a caller could mean one value and the airlock read the other;
   * nothing after the one value. The reader's limits are its defaults, the chat endpoint's.
   */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  private static final String SYSTEM = "system";
  private static final String DEVELOPER = "developer";
  private static final String USER = "user";
  private static final String ASSISTANT = "assistant";
  private static final String TOOL = "tool";
  private static final String TEXT = "text";

  /** The keys refused as {@code unsupported}: an airlock's tools are its own. */
  private static final Set<String> TOOLS = Set.of("tools", "tool_choice");

  /**
   * The keys taken: those read, and the sampling settings, which the airlock decides itself and are
   * not read whatever their value.
   */
  private static final Set<String> TAKEN =
      Set.of(
          "model",
          "messages",
          "stream",
          "stream_options",
          "n",
          "response_format",
          "temperature",
          "top_p",
          "max_tokens",
          "max_completion_tokens",
          "stop",
          "seed",
          "frequency_penalty",
          "presence_penalty");

  /** Each role and the keys its messages may hold. */
  private static final Map<String, Set<String>> MESSAGE_FIELDS =
      Map.of(
          SYSTEM, Set.of("role", "content", "name"),
          DEVELOPER, Set.of("role", "content", "name"),
          USER, Set.of("role", "content", "name"),
          ASSISTANT,
              // As OpenAI's clients send an answer back: annotations among it, [] without citations
              Set.of(
                  "role",
                  "content",
                  "name",
                  "tool_calls",
                  "refusal",
                  "audio",
                  "function_call",
                  "annotations"),
          TOOL, Set.of("role", "content", "tool_call_id"));

  private static final String ROLES = "system, developer, user, assistant or tool";

  private static final String CONTENT = "a string or an array of text parts";

  public CompletionRequest {
    earlierQuestions = List.copyOf(earlierQuestions);
  }

  /**
   * Reads what a caller sent.
   *
   * @param body the request body as received
   * @param airlockId the id of the airlock whose version is asked: the one model a request may name
   * @throws CompletionRefusal for the first fault, in the order above
   */
  public static CompletionRequest parse(byte[] body, String airlockId) {
    At request = new At(jsonObject(body), "");
    for (String key : request.keys()) {
      if (TOOLS.contains(key)) {
        throw CompletionRefusal.unsupported(key, "an airlock runs its own tools");
      }
      if (!TAKEN.contains(key)) {
        throw CompletionRefusal.field(key);
      }
    }
    At model = request.get("model");
    if (!model.isString()) {
      throw model.mustBe("a string");
    }
    At messages = request.get("messages");
    if (!messages.given() || !messages.value().isArray() || messages.value().isEmpty()) {
      throw messages.mustBe("an array of at least one message");
    }
    List<String> questions = new ArrayList<>();
    boolean systemText = false;
    int last = messages.value().size() - 1;
    for (int i = 0; i <= last; i++) {
      String role = checkMessage(messages.get(i), i == last, questions);
      systemText |= SYSTEM.equals(role) || DEVELOPER.equals(role);
    }
    boolean stream = request.get("stream").bool();
    checkStreamOptions(request.get("stream_options"));
    checkN(request.get("n"));
    checkResponseFormat(request.get("response_format"));
    if (!airlockId.equals(model.value().stringValue())) {
      throw CompletionRefusal.modelNotFound();
    }
    int earlier = questions.size() - 1;
    return new CompletionRequest(
        questions.get(earlier),
        questions.subList(Math.max(0, earlier - Conversation.MAX_QUESTIONS), earlier),
        systemText,
        stream);
  }

  /** The conversation the caller carries: no id, and the earlier questions without their times. */
  public OpenConversation conversation() {
    return OpenConversation.carried(earlierQuestions);
  }

  /** How the audit line names this request. */
  public RequestFormat format() {
    return RequestFormat.openAi(callerSystemText);
  }

  @Override
  public String toString() {
    return "CompletionRequest[earlierQuestions="
        + earlierQuestions.size()
        + ", callerSystemText="
        + callerSystemText
        + ", stream="
        + stream
        + "]";
  }

  private static JsonNode jsonObject(byte[] body) {
    String text;
    try {
      // Strict, so that no byte is replaced: what is read must be what was sent
      text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(body))
              .toString();
    } catch (CharacterCodingException e) {
      throw CompletionRefusal.invalid(null, "the body is not UTF-8");
    }
    JsonNode parsed;
    try {
      // From the decoded text, not the bytes, which the reader would take for UTF-16 or UTF-32 if
      // they looked like it
      parsed = JSON.readTree(text);
    } catch (JacksonException e) {
      // The reader's message may quote the body, a key among it: none of it goes on
      throw notOneValue();
    }
    // An empty body, or one of whitespace alone, reads as no node rather than failing
    if (parsed == null || parsed.isMissingNode()) {
      throw notOneValue();
    }
    if (!parsed.isObject()) {
      throw CompletionRefusal.invalid(null, "the body is not a JSON object");
    }
    if (!unicode(parsed)) {
      // An escaped lone surrogate is JSON, but no text: a question holding one could not be
      // written to the audit line as it was asked
      throw CompletionRefusal.invalid(null, "the body holds a string that is not Unicode");
    }
    return parsed;
  }

  private static CompletionRefusal notOneValue() {
    return CompletionRefusal.invalid(null, "the body is not one JSON value with each key once");
  }

  private static boolean unicode(JsonNode node) {
    if (node.isString()) {
      return unicode(node.stringValue());
    }
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> property : node.properties()) {
        // The key's check is defence alone: Jackson 3.3.0 refuses a lone surrogate in a key while
        // parsing, so such a body is not one JSON value (lone-surrogate-in-key), never this refusal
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

  /**
   * Checks one message whole: an object, its role, the last one a user message, its keys, its
   * content, and a user message's text against the question's rule, which it then adds to {@code
   * questions}.
   *
   * @return its role
   */
  private static String checkMessage(At message, boolean last, List<String> questions) {
    if (!message.given() || !message.value().isObject()) {
      throw message.mustBe("an object");
    }
    At roleAt = message.get("role");
    String role = roleAt.isString() ? roleAt.value().stringValue() : null;
    if (role == null || !MESSAGE_FIELDS.containsKey(role)) {
      throw roleAt.mustBe(ROLES);
    }
    if (last && !USER.equals(role)) {
      throw roleAt.mustBe("user: the last message is the question");
    }
    message.only(MESSAGE_FIELDS.get(role));
    At content = message.get("content");
    // An assistant message may hold tool calls alone, and neither it nor a tool's is read
    if (!content.given() && (ASSISTANT.equals(role) || TOOL.equals(role))) {
      return role;
    }
    String text = text(content);
    if (USER.equals(role)) {
      if (!QuestionRule.admits(text)) {
        throw CompletionRefusal.invalid(
            content.path(),
            content.path() + " is blank or longer than " + QuestionRule.MAX_LENGTH + " characters");
      }
      questions.add(text);
    }
    return role;
  }

  /** A message's text: its string, or its text parts joined with a newline. */
  private static String text(At content) {
    if (content.isString()) {
      return content.value().stringValue();
    }
    if (!content.given() || !content.value().isArray()) {
      throw content.mustBe(CONTENT);
    }
    StringJoiner joined = new StringJoiner("\n");
    for (int j = 0; j < content.value().size(); j++) {
      At part = content.get(j);
      if (!part.given() || !part.value().isObject()) {
        throw part.mustBe("an object");
      }
      // The type first: a part of another type holds other keys, and is refused for its type
      At type = part.get("type");
      if (!type.isString() || !TEXT.equals(type.value().stringValue())) {
        throw CompletionRefusal.unsupported(type.path(), "an airlock reads text only");
      }
      part.only(Set.of("type", TEXT));
      At partText = part.get(TEXT);
      if (!partText.isString()) {
        throw partText.mustBe("a string");
      }
      joined.add(partText.value().stringValue());
    }
    return joined.toString();
  }

  /** Taken and not read: the last chunk of a stream always carries the usage. */
  private static void checkStreamOptions(At options) {
    if (!options.given()) {
      return;
    }
    if (!options.value().isObject()) {
      throw options.mustBe("an object");
    }
    options.only(Set.of("include_usage"));
    options.get("include_usage").bool();
  }

  private static void checkN(At n) {
    if (!n.given()) {
      return;
    }
    if (!n.value().isIntegralNumber()) {
      throw n.mustBe("an integer");
    }
    if (!n.value().canConvertToInt() || n.value().intValue() != 1) {
      throw CompletionRefusal.unsupported(n.path(), "an airlock gives one answer");
    }
  }

  private static void checkResponseFormat(At format) {
    if (!format.given()) {
      return;
    }
    if (!format.value().isObject()) {
      throw format.mustBe("an object");
    }
    // The type first: another format holds other keys, and is refused for its type
    At type = format.get("type");
    if (!type.isString() || !TEXT.equals(type.value().stringValue())) {
      throw CompletionRefusal.unsupported(format.path(), "an airlock answers in text");
    }
    format.only(Set.of("type"));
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

    /** Present and not null: a key set to null counts as absent. */
    boolean given() {
      return value != null && !value.isNull();
    }

    boolean isString() {
      return given() && value.isString();
    }

    /** The keys given, null ones left out, in the body's order. */
    List<String> keys() {
      List<String> keys = new ArrayList<>();
      for (Map.Entry<String, JsonNode> property : value.properties()) {
        if (!property.getValue().isNull()) {
          keys.add(property.getKey());
        }
      }
      return keys;
    }

    /** Refuses the first key given that is not among {@code taken}, in the body's order. */
    void only(Set<String> taken) {
      for (String key : keys()) {
        if (!taken.contains(key)) {
          throw CompletionRefusal.field(get(key).path());
        }
      }
    }

    /** False when absent; refused when given and not a boolean. */
    boolean bool() {
      if (!given()) {
        return false;
      }
      if (!value.isBoolean()) {
        throw mustBe("true or false");
      }
      return value.booleanValue();
    }

    CompletionRefusal mustBe(String shape) {
      return CompletionRefusal.invalid(path, path + " must be " + shape);
    }
  }
}
