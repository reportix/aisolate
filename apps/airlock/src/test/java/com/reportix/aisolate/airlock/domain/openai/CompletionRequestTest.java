package com.reportix.aisolate.airlock.domain.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.application.ChatController.ChatRequest;
import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.sdk.Conversation;
import com.reportix.aisolate.sdk.PastQuestion;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** OpenAI's chat completion request beside the chat endpoint's own rule, and what it is read as. */
class CompletionRequestTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String AIRLOCK = "hr-contracts";

  private static final String QUESTION = "What is my notice period?";

  private static final List<String> EARLIER =
      List.of("How many days of leave do I have?", "And how many have I taken?");

  private static ValidatorFactory validators;

  private static Validator chatEndpoint;

  @BeforeAll
  static void openTheChatEndpointsValidator() {
    validators = Validation.buildDefaultValidatorFactory();
    chatEndpoint = validators.getValidator();
  }

  @AfterAll
  static void closeIt() {
    validators.close();
  }

  @Test
  void
      givenEarlierQuestions_whenTheConversationIsTaken_thenDefaultWithoutTimesAndNothingRecorded() {
    // Arrange
    CompletionRequest request = CompletionRequest.parse(body(EARLIER, QUESTION), AIRLOCK);

    // Act
    OpenConversation conversation = request.conversation();
    conversation.record(Instant.now(), null, QUESTION, "{\"answer\":\"Three months.\"}");

    // Assert: what the caller carries is read as a stored conversation is, without its times
    assertThat(conversation.requested()).isNull();
    assertThat(conversation.view().id()).isEqualTo(Conversation.DEFAULT_ID);
    assertThat(conversation.view().questions())
        .containsExactly(
            new PastQuestion(EARLIER.get(0), null), new PastQuestion(EARLIER.get(1), null));
    assertThat(conversation.toString())
        .doesNotContain("leave")
        .doesNotContain("taken")
        .doesNotContain("notice")
        .doesNotContain("Three months");
  }

  @Test
  void givenARequest_whenPrinted_thenNeitherItsQuestionNorAnEarlierOne() {
    // Arrange
    CompletionRequest request = CompletionRequest.parse(body(EARLIER, QUESTION), AIRLOCK);

    // Act
    String printed = request.toString();

    // Assert
    assertThat(printed).doesNotContain("notice").doesNotContain("leave").doesNotContain("taken");
  }

  static Stream<Arguments> keysOutsideTheBasicMultilingualPlane() {
    return Stream.of(arguments(25000, true), arguments(25001, false));
  }

  /**
   * The reader counts a key in the UTF-16 units of the text it reads: a character outside the Basic
   * Multilingual Plane is two, so 25,000 of them reach the limit of 50,000 and one more is past it,
   * where a count of characters would take both and a count of UTF-8 bytes refuse both. The Python
   * airlock pins the same.
   */
  @ParameterizedTest(name = "{0} characters")
  @MethodSource("keysOutsideTheBasicMultilingualPlane")
  void givenAKeyOfCharactersOutsideTheBasicMultilingualPlane_whenRead_thenCountedInUtf16Units(
      int characters, boolean taken) {
    // Arrange: under a setting nothing reads, a key of emoji, each four bytes of UTF-8
    ObjectNode request = JSON.createObjectNode().put("model", AIRLOCK);
    request.putArray("messages").addObject().put("role", "user").put("content", QUESTION);
    request.putObject("stop").put("\uD83D\uDE00".repeat(characters), 1);
    byte[] body = JSON.writeValueAsBytes(request);

    // Act
    String refusal;
    try {
      CompletionRequest.parse(body, AIRLOCK);
      refusal = null;
    } catch (CompletionRefusal refused) {
      refusal = refused.callerMessage();
    }

    // Assert
    assertThat(refusal)
        .isEqualTo(taken ? null : "the body is not one JSON value with each key once");
  }

  static Stream<Arguments> questions() {
    return Stream.of(
        arguments(named("a word", "a")),
        arguments(named("a word between spaces", " a ")),
        arguments(named("a space", " ")),
        arguments(named("spaces", "   ")),
        arguments(named("a tab", "\t")),
        arguments(named("a newline", "\n")),
        arguments(named("EM SPACE", "\u2003")),
        arguments(named("NO-BREAK SPACE", "\u00a0")),
        arguments(named("IDEOGRAPHIC SPACE", "\u3000")),
        arguments(named("ZERO WIDTH SPACE", "\u200b")),
        arguments(named("NEXT LINE", "\u0085")),
        arguments(named("INFORMATION SEPARATOR FOUR", "\u001c")),
        arguments(named("4000 letters", "a".repeat(4000))),
        arguments(named("4001 letters", "a".repeat(4001))),
        arguments(named("3998 letters and an emoji", "a".repeat(3998) + "\uD83D\uDE00")),
        arguments(named("3999 letters and an emoji", "a".repeat(3999) + "\uD83D\uDE00")));
  }

  /**
   * A question the chat endpoint would refuse must not reach a model through OpenAI's format, nor
   * one it takes be refused there: the two read the same rule.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("questions")
  void givenAQuestion_whenJudgedByTheChatEndpointAndInOpenAisFormat_thenBothAgree(String question) {
    // Arrange
    boolean chatEndpointTakesIt =
        chatEndpoint.validateProperty(new ChatRequest(question, null), "message").isEmpty();
    byte[] asQuestion = body(List.of(), question);
    byte[] asEarlierQuestion = body(List.of(question), QUESTION);

    // Act
    boolean takenAsQuestion = taken(asQuestion);
    boolean takenAsEarlierQuestion = taken(asEarlierQuestion);

    // Assert
    assertThat(takenAsQuestion).isEqualTo(chatEndpointTakesIt);
    assertThat(takenAsEarlierQuestion).isEqualTo(chatEndpointTakesIt);
  }

  static Stream<Arguments> refusals() {
    return Stream.of(
        arguments(
            made("invalid", () -> CompletionRefusal.invalid("model", "model must be a string")),
            400,
            "invalid_request_error",
            "invalid",
            "model",
            "model must be a string"),
        arguments(
            made("field", () -> CompletionRefusal.field("messages[0].audio")),
            400,
            "invalid_request_error",
            "field",
            "messages[0].audio",
            "messages[0].audio is not a field this airlock takes"),
        arguments(
            made(
                "unsupported",
                () -> CompletionRefusal.unsupported("n", "an airlock gives one answer")),
            400,
            "invalid_request_error",
            "unsupported",
            "n",
            "n: an airlock gives one answer"),
        arguments(
            made("model not found", () -> CompletionRefusal.modelNotFound()),
            404,
            "invalid_request_error",
            "model_not_found",
            "model",
            "model: not this airlock's id"),
        arguments(
            made("not found", () -> CompletionRefusal.notFound()),
            404,
            "invalid_request_error",
            "not_found",
            null,
            "no airlock version answers at this path"),
        arguments(
            made("forbidden", () -> CompletionRefusal.forbidden()),
            403,
            "permission_error",
            "forbidden",
            null,
            "forbidden"),
        arguments(
            made("audit unavailable", () -> CompletionRefusal.auditUnavailable()),
            503,
            "server_error",
            "audit_unavailable",
            null,
            "audit unavailable"),
        arguments(
            made(
                "exchange failed",
                () -> CompletionRefusal.exchangeFailed("The model could not be reached.")),
            502,
            "server_error",
            "exchange_failed",
            null,
            "The model could not be reached."));
  }

  /**
   * The caller reads OpenAI's error object; a log line or a span that prints the exception reads
   * its code and status alone, since the caller's sentence may name a key the caller chose.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("refusals")
  void givenARefusal_whenMade_thenOpenAisErrorObjectAndAMessageOfItsCodeAndStatusAlone(
      Supplier<CompletionRefusal> factory,
      int status,
      String type,
      String code,
      String param,
      String callerMessage) {
    // Arrange: the error object as the caller must read it
    List<Object> errorObject = Arrays.asList(status, type, code, param, callerMessage);

    // Act
    CompletionRefusal refusal = factory.get();

    // Assert
    assertThat(
            Arrays.asList(
                refusal.status(),
                refusal.type(),
                refusal.code(),
                refusal.param(),
                refusal.callerMessage()))
        .isEqualTo(errorObject);
    assertThat(refusal.getMessage()).isEqualTo(code + " (" + status + ")");
    assertThat(refusal.getCause()).isNull();
  }

  private static Named<Supplier<CompletionRefusal>> made(
      String name, Supplier<CompletionRefusal> factory) {
    return named(name, factory);
  }

  private static boolean taken(byte[] body) {
    try {
      CompletionRequest.parse(body, AIRLOCK);
      return true;
    } catch (CompletionRefusal refused) {
      // For the question's rule, and for nothing else the body holds
      assertThat(refused.callerMessage()).endsWith("is blank or longer than 4000 characters");
      return false;
    }
  }

  /** A request whose user messages are the earlier questions, then the question. */
  private static byte[] body(List<String> earlier, String question) {
    ObjectNode body = JSON.createObjectNode().put("model", AIRLOCK);
    ArrayNode messages = body.putArray("messages");
    for (String text : earlier) {
      messages.addObject().put("role", "user").put("content", text);
    }
    messages.addObject().put("role", "user").put("content", question);
    return JSON.writeValueAsBytes(body);
  }
}
