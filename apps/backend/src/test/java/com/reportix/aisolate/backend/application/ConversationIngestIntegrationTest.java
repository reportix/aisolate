package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.application.ConversationPod.JSON;
import static com.reportix.aisolate.backend.application.ConversationPod.TRACE_ID;
import static com.reportix.aisolate.backend.application.ConversationPod.appendBody;
import static com.reportix.aisolate.backend.application.ConversationPod.appendJson;
import static com.reportix.aisolate.backend.application.ConversationPod.openBody;
import static com.reportix.aisolate.backend.application.ConversationPod.payload;
import static com.reportix.aisolate.backend.application.ConversationPod.signed;
import static com.reportix.aisolate.backend.application.ConversationPod.subject;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.audit.NewKeyLimiter;
import com.reportix.aisolate.backend.domain.conversation.MemoryKeys;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Address;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Part;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationUnreadableException;
import com.reportix.aisolate.backend.infrastructure.keys.CreatedKey;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeyService;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.SecretKeyService;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.Containers;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Tokens;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import javax.crypto.SecretKey;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A pod opens a person's conversation and appends to it on the ingest port (C2, C4): each refusal
 * is the first failing check's and holds no stored question; what is stored is the person's alone,
 * in that airlock and that conversation, sealed; and nothing of a question or its answer is kept in
 * clear.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=conversation_ingest")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@Import(ConversationIngestIntegrationTest.KeyServiceThatGoesDown.class)
@ExtendWith(OutputCaptureExtension.class)
class ConversationIngestIntegrationTest {

  static final String QUESTION = "What is my notice period? ZXQJ-7731";

  /** The exchange's answer document, as the pod writes it and sends it as text. */
  static final String ANSWER = "{\"answer\":\"Three months. QWRT-5519\",\"dont_know\":false}";

  /** What of {@link #QUESTION} and {@link #ANSWER} no table may hold in clear. */
  private static final List<String> MARKERS =
      List.of("ZXQJ-7731", "notice period", "QWRT-5519", "Three months");

  /** Where a conversation or a person's key is kept. */
  private static final List<String> CONVERSATION_TABLES =
      List.of("conversations", "conversation_exchanges", "conversation_events", "person_keys");

  private static final String CONVERSATION = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10";
  private static final Instant AT = Instant.parse("2026-12-03T10:15:30.123Z");

  /**
   * Two airlocks that keep conversations, and one that keeps none: what each is, its id being the
   * test's own ({@link #airlock}).
   */
  private static final String KEEPS = "keeps";

  private static final String KEEPS_TOO = "keeps-too";
  private static final String KEEPS_NONE = "keeps-none";

  /** How long a test of several callers waits for one of them before it fails. */
  private static final long PATIENCE_SECONDS = 60;

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;
  @Autowired MeterRegistry meters;
  @Autowired NewKeyLimiter newKeys;
  @Autowired MemoryKeys memoryKeys;

  private final String admin = Tokens.forOperator("andrew", "password");
  private final String eric = Tokens.forUser("eric", "password");
  private final String ivy = Tokens.forUser("ivy", "password");

  private ConversationPod pod;

  /** Each test's own, so that no test meets another's conversations. */
  private String space;

  /** Each test's own as well: an airlock's id is the install's, whatever its space. */
  private final String suffix = UUID.randomUUID().toString().substring(0, 8);

  /**
   * The {@code secret} key service on the tests' master key, which fails every call but {@code
   * provider()} while {@link #DOWN} is set, as a key service that cannot serve does.
   */
  @TestConfiguration
  static class KeyServiceThatGoesDown {

    static final AtomicBoolean DOWN = new AtomicBoolean();

    @Bean
    @Primary
    KeyService keyServiceThatGoesDown() {
      KeyService served = new SecretKeyService(BackendTestConfig.AUDIT_KEY, false);
      return new KeyService() {
        @Override
        public String provider() {
          return served.provider();
        }

        @Override
        public String masterKeyRef() {
          failIfDown();
          return served.masterKeyRef();
        }

        @Override
        public CreatedKey createKeyPair(String subject, KeyPurpose purpose) {
          failIfDown();
          return served.createKeyPair(subject, purpose);
        }

        @Override
        public CreatedKey createDataKey(String subject, KeyPurpose purpose) {
          failIfDown();
          return served.createDataKey(subject, purpose);
        }

        @Override
        public byte[] unwrap(
            String subject, KeyPurpose purpose, byte[] wrappedKey, String masterKeyRef) {
          failIfDown();
          return served.unwrap(subject, purpose, wrappedKey, masterKeyRef);
        }
      };
    }

    private static void failIfDown() {
      if (DOWN.get()) {
        throw new KeyServiceUnavailableException("the key service is down, as the test says", null);
      }
    }
  }

  @BeforeEach
  void aSpaceOfItsOwn() {
    pod = new ConversationPod(port, auditIngestConnector.getLocalPort());
    space =
        pod.space(
            admin,
            Map.of(airlock(KEEPS), true, airlock(KEEPS_TOO), true, airlock(KEEPS_NONE), false));
  }

  @AfterEach
  void theKeyServiceServesAgain() {
    KeyServiceThatGoesDown.DOWN.set(false);
  }

  // Open and append

  @Test
  void givenAnExchangeStored_whenTheConversationIsOpenedAgain_thenItsQuestionAndItsTime() {
    // Arrange
    String token = token(KEEPS, "v1");
    HttpResponse<String> first = pod.open(token, eric, body(KEEPS, "v1"));
    String ticket = JSON.readTree(first.body()).path("ticket").asString();

    // Act
    HttpResponse<String> appended = pod.append(token, appendBody(ticket, AT, QUESTION));
    HttpResponse<String> again = pod.open(token, eric, body(KEEPS, "v1"));

    // Assert
    assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
    JsonNode opened = JSON.readTree(first.body());
    assertThat(opened.path("conversation").asString()).isEqualTo(CONVERSATION);
    assertThat(opened.path("questions")).isEqualTo(JSON.createArrayNode());
    assertThat(ticket).isNotBlank();
    assertThat(appended.statusCode()).as(appended.body()).isEqualTo(201);
    assertThat(JSON.readTree(appended.body())).isEqualTo(JSON.readTree("{\"position\":1}"));
    assertThat(again.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(again.body()).path("questions")).isEqualTo(questions(QUESTION, AT));
  }

  @Test
  void givenAnotherConversation_whenOpened_thenNoQuestions() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, AT);

    // Act
    JsonNode another = opened(eric, "another-conversation-1");
    JsonNode none = opened(eric, null);

    // Assert
    assertThat(another.path("questions")).isEqualTo(JSON.createArrayNode());
    assertThat(none.path("conversation").asString()).isEqualTo("default");
    assertThat(none.path("questions")).isEqualTo(JSON.createArrayNode());
  }

  @Test
  void givenAnotherPerson_whenTheSameIdIsOpened_thenNoQuestions() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, AT);

    // Act
    JsonNode ivys = opened(ivy, CONVERSATION);

    // Assert
    assertThat(ivys.path("questions")).isEqualTo(JSON.createArrayNode());
  }

  @Test
  void givenAnotherAirlock_whenTheSameIdIsOpened_thenNoQuestions() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, AT);

    // Act
    HttpResponse<String> other = pod.open(token(KEEPS_TOO, "v1"), eric, body(KEEPS_TOO, "v1"));

    // Assert
    assertThat(other.statusCode()).as(other.body()).isEqualTo(200);
    assertThat(JSON.readTree(other.body()).path("questions")).isEqualTo(JSON.createArrayNode());
  }

  /** Each gives the open's body that names no conversation. */
  static Stream<Arguments> noConversationNamed() {
    return Stream.of(
        arguments(
            named(
                "the key left out, as the pod sends it",
                (Call) t -> t.pod.open(t.token(KEEPS, "v1"), t.eric, t.body(null)))),
        arguments(
            named(
                "the key null",
                (Call)
                    t ->
                        t.pod.open(
                            t.token(KEEPS, "v1"),
                            t.eric,
                            t.openJson(KEEPS, null).putNull("conversation").toString()))));
  }

  @ParameterizedTest
  @MethodSource("noConversationNamed")
  void givenNoConversationNamed_whenStored_thenUnderDefault(Call open) {
    // Arrange
    String token = token(KEEPS, "v1");
    HttpResponse<String> opened = open.made(this);
    String ticket = JSON.readTree(opened.body()).path("ticket").asString();

    // Act
    HttpResponse<String> appended = pod.append(token, appendBody(ticket, AT, QUESTION));

    // Assert
    assertThat(JSON.readTree(opened.body()).path("conversation").asString()).isEqualTo("default");
    assertThat(appended.statusCode()).as(appended.body()).isEqualTo(201);
    assertThat(
            db.sql("SELECT conversation_id FROM conversations WHERE space = ?")
                .param(space)
                .query(String.class)
                .list())
        .containsExactly("default");
  }

  @Test
  void givenTwentyFiveExchanges_whenOpened_thenTheLastTwentyOldestFirst() {
    // Arrange
    for (int i = 1; i <= 25; i++) {
      store(eric, CONVERSATION, "question " + i, AT.plusSeconds(i));
    }

    // Act
    JsonNode opened = opened(eric, CONVERSATION);

    // Assert
    ArrayNode expected = JSON.createArrayNode();
    for (int i = 6; i <= 25; i++) {
      expected.add(question("question " + i, AT.plusSeconds(i)));
    }
    assertThat(opened.path("questions")).isEqualTo(expected);
  }

  @Test
  void givenAnOpen_whenAnswered_thenItCarriesTheAnswerLimit() {
    // Arrange
    String token = token(KEEPS, "v1");

    // Act
    HttpResponse<String> response = pod.open(token, eric, body(KEEPS, "v1"));

    // Assert: a whole number, the install's, after the ticket
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode opened = JSON.readTree(response.body());
    assertThat(opened.propertyNames())
        .containsExactly("conversation", "questions", "ticket", "max_answer_bytes");
    assertThat(opened.get("max_answer_bytes")).isEqualTo(JSON.getNodeFactory().numberNode(262_144));
  }

  // The answer

  @Test
  void givenAnAppendWithAnAnswer_whenStored_thenTheAnswerOpensAtItsPositionAsSent() {
    // Arrange: an exchange before it, so that the answer's position is not the conversation's first
    store(eric, CONVERSATION, "first", AT);
    String token = token(KEEPS, "v1");
    String ticket = pod.ticket(token, eric, body(KEEPS, "v1"));

    // Act
    HttpResponse<String> appended =
        pod.append(
            token,
            appendJson(ticket, AT.plusSeconds(1), QUESTION).put("answer", ANSWER).toString());

    // Assert: sealed under the person's memory key for its own place, and no other
    assertThat(appended.statusCode()).as(appended.body()).isEqualTo(201);
    assertThat(JSON.readTree(appended.body())).isEqualTo(JSON.readTree("{\"position\":2}"));
    String subject = subject(eric);
    SecretKey key = memoryKeys.of(subject).key();
    byte[] sealed = answerAt(2);
    Address itsOwn = new Address(space, airlock(KEEPS), CONVERSATION, 2, subject);
    Address theOneBefore = new Address(space, airlock(KEEPS), CONVERSATION, 1, subject);
    assertThat(ConversationSeal.open(key, itsOwn, Part.ANSWER, sealed))
        .isEqualTo(ANSWER.getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> ConversationSeal.open(key, itsOwn, Part.QUESTION, sealed))
        .isInstanceOf(ConversationUnreadableException.class);
    assertThatThrownBy(() -> ConversationSeal.open(key, theOneBefore, Part.ANSWER, sealed))
        .isInstanceOf(ConversationUnreadableException.class);
  }

  /** Each makes an append's body carry no answer. */
  static Stream<Arguments> noAnswer() {
    return Stream.of(
        arguments(named("the key left out", (UnaryOperator<ObjectNode>) json -> json)),
        arguments(
            named(
                "the key null, as a pod sends an answer larger than the open's limit",
                (UnaryOperator<ObjectNode>) json -> json.putNull("answer"))));
  }

  @ParameterizedTest
  @MethodSource("noAnswer")
  void givenAnAppendWithoutAnAnswer_whenStored_thenTheAnswerIsNull(
      UnaryOperator<ObjectNode> withoutAnAnswer) {
    // Arrange
    String token = token(KEEPS, "v1");
    String ticket = pod.ticket(token, eric, body(KEEPS, "v1"));

    // Act
    HttpResponse<String> appended =
        pod.append(token, withoutAnAnswer.apply(appendJson(ticket, AT, QUESTION)).toString());

    // Assert: the question is kept all the same
    assertThat(appended.statusCode()).as(appended.body()).isEqualTo(201);
    assertThat(answerAt(1)).isNull();
    assertThat(opened(eric, CONVERSATION).path("questions")).isEqualTo(questions(QUESTION, AT));
  }

  // The open's checks, in their order

  /** One call of the pod's, made in the test's own space. */
  @FunctionalInterface
  interface Call {
    HttpResponse<String> made(ConversationIngestIntegrationTest test);
  }

  static Stream<Arguments> failingOpens() {
    return Stream.of(
        failing(
            "no Authorization",
            401,
            "an ingest token is required",
            t -> t.pod.open(null, t.eric, t.body(KEEPS, "v1"))),
        failing(
            "a body that is no JSON object",
            400,
            "not a JSON object",
            t -> t.pod.open(t.token(KEEPS, "v1"), t.eric, "[\"" + t.space + "\"]")),
        failing(
            "a body larger than 1 MiB",
            400,
            "larger than 1 MiB",
            t ->
                t.pod.open(
                    t.token(KEEPS, "v1"),
                    t.eric,
                    t.openJson(KEEPS, CONVERSATION)
                        .put("padding", "a".repeat(1024 * 1024))
                        .toString())),
        failing(
            "no space",
            400,
            "space",
            t ->
                t.pod.open(
                    t.token(KEEPS, "v1"),
                    t.eric,
                    t.openJson(KEEPS, CONVERSATION).without("space").toString())),
        failing(
            "a blank airlock",
            400,
            "airlock",
            t ->
                t.pod.open(
                    t.token(KEEPS, "v1"),
                    t.eric,
                    t.openJson(KEEPS, CONVERSATION).put("airlock", " ").toString())),
        failing(
            "a version that is a number",
            400,
            "version",
            t ->
                t.pod.open(
                    t.token(KEEPS, "v1"),
                    t.eric,
                    t.openJson(KEEPS, CONVERSATION).put("version", 1).toString())),
        failing(
            "a conversation 'short'",
            400,
            "conversation",
            t -> t.pod.open(t.token(KEEPS, "v1"), t.eric, t.body("short"))),
        failing(
            "a conversation 'default', which no client may name",
            400,
            "conversation",
            t -> t.pod.open(t.token(KEEPS, "v1"), t.eric, t.body("default"))),
        failing(
            "a conversation of 65 characters",
            400,
            "conversation",
            t -> t.pod.open(t.token(KEEPS, "v1"), t.eric, t.body("c".repeat(65)))),
        failing(
            "a conversation of a character the pattern lacks",
            400,
            "conversation",
            t -> t.pod.open(t.token(KEEPS, "v1"), t.eric, t.body(CONVERSATION + "|"))),
        failing(
            "a conversation that is a number",
            400,
            "conversation",
            t ->
                t.pod.open(
                    t.token(KEEPS, "v1"),
                    t.eric,
                    t.openJson(KEEPS, CONVERSATION).put("conversation", 12345678).toString())),
        failing(
            "v2's token for a body naming v1",
            403,
            "forbidden",
            t -> t.pod.open(t.token(KEEPS, "v2"), t.eric, t.body(KEEPS, "v1"))),
        failing(
            "the other airlock's token",
            403,
            "forbidden",
            t -> t.pod.open(t.token(KEEPS_TOO, "v1"), t.eric, t.body(KEEPS, "v1"))),
        failing(
            "another install's token",
            403,
            "forbidden",
            t ->
                t.pod.open(
                    AuditIngestToken.of("another-ingest-key", t.space, t.airlock(KEEPS), "v1"),
                    t.eric,
                    t.body(KEEPS, "v1"))),
        failing(
            "the airlock that keeps none",
            409,
            "the airlock keeps no conversations",
            t -> t.pod.open(t.token(KEEPS_NONE, "v1"), t.eric, t.body(KEEPS_NONE, "v1"))),
        failing(
            "an airlock that does not exist, under a token derived for it",
            409,
            "the airlock keeps no conversations",
            t ->
                t.pod.open(
                    t.token("no-such-airlock", "v1"), t.eric, t.body("no-such-airlock", "v1"))),
        failing(
            "the airlock named under another space, with a token derived for that",
            409,
            "the airlock keeps no conversations",
            t ->
                t.pod.open(
                    ConversationPod.ingestToken("hr-acme", t.airlock(KEEPS), "v1"),
                    t.eric,
                    openBody("hr-acme", t.airlock(KEEPS), "v1", CONVERSATION))),
        failing(
            "no AIsolate-User-Token",
            401,
            "user token refused",
            t -> t.pod.open(t.token(KEEPS, "v1"), null, t.body(KEEPS, "v1"))),
        failing(
            "an operator's token",
            401,
            "user token refused",
            t -> t.pod.open(t.token(KEEPS, "v1"), t.admin, t.body(KEEPS, "v1"))),
        failing(
            "not.a.token",
            401,
            "user token refused",
            t -> t.pod.open(t.token(KEEPS, "v1"), "not.a.token", t.body(KEEPS, "v1"))));
  }

  @ParameterizedTest
  @MethodSource("failingOpens")
  void givenAnOpenThatFails_whenAnswered_thenItsStatusAndNoText(
      Call call, int status, String detail) {
    // Arrange: the conversation every failing open names holds the question already
    store(eric, CONVERSATION, QUESTION, AT);

    // Act
    HttpResponse<String> response = call.made(this);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(detail(response)).isEqualTo(detail);
    assertNoText(response);
    assertThat(JSON.readTree(response.body()).has("ticket")).isFalse();
  }

  static Stream<Arguments> twoFailingOpenChecks() {
    return Stream.of(
        failing(
            "no Authorization, and a body that is no JSON object: check 1",
            401,
            "an ingest token is required",
            t -> t.pod.open(null, t.eric, "not json")),
        failing(
            "a conversation 'short' under another version's token: check 2",
            400,
            "conversation",
            t -> t.pod.open(t.token(KEEPS, "v2"), t.eric, t.body("short"))),
        failing(
            "a wrong ingest token on the airlock that keeps none: check 3",
            403,
            "forbidden",
            t -> t.pod.open(t.token(KEEPS, "v1"), t.eric, t.body(KEEPS_NONE, "v1"))),
        failing(
            "a refused person's token on the airlock that keeps none: check 4",
            409,
            "the airlock keeps no conversations",
            t -> t.pod.open(t.token(KEEPS_NONE, "v1"), "not.a.token", t.body(KEEPS_NONE, "v1"))),
        failing(
            "a refused person's token while the key service is down: check 5",
            401,
            "user token refused",
            t -> {
              KeyServiceThatGoesDown.DOWN.set(true);
              return t.pod.open(t.token(KEEPS, "v1"), "not.a.token", t.body(KEEPS, "v1"));
            }));
  }

  @ParameterizedTest
  @MethodSource("twoFailingOpenChecks")
  void givenTwoFailingChecks_whenOpened_thenTheEarlierAnswers(
      Call call, int status, String detail) {
    // Arrange
    store(eric, CONVERSATION, QUESTION, AT);

    // Act
    HttpResponse<String> response = call.made(this);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(detail(response)).isEqualTo(detail);
    assertNoText(response);
  }

  @Test
  void givenTheKeyServiceIsDown_whenANewPersonOpens_then503AndNoKey() {
    // Arrange: leo asks no other test of this class, so has no memory key
    String leo = Tokens.forUser("leo", "password");
    KeyServiceThatGoesDown.DOWN.set(true);

    // Act
    HttpResponse<String> response = pod.open(token(KEEPS, "v1"), leo, body(KEEPS, "v1"));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
    assertThat(detail(response)).isEqualTo("key service unavailable");
    assertThat(purposes(subject(leo))).isEmpty();
  }

  @Test
  void givenAFirstOpen_whenAnswered_thenThePersonHasAMemoryKeyAndNoConversation() {
    // Arrange: nora asks no other test of this class
    String nora = Tokens.forUser("nora", "password");
    String subject = subject(nora);
    assertThat(purposes(subject)).as("nora's keys before her first open").isEmpty();

    // Act
    HttpResponse<String> response = pod.open(token(KEEPS, "v1"), nora, body(KEEPS, "v1"));

    // Assert: the first append makes the conversation
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(purposes(subject)).containsExactly("memory");
    assertThat(
            db.sql("SELECT count(*) FROM conversations WHERE subject = ?")
                .param(subject)
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void
      givenTheAirlocksNewKeysOfTheMinuteSpent_whenANewPersonOpens_thenTheirMemoryKeyIsMadeAllTheSame() {
    // Arrange: the limit bounds the audit keys a pod's code could have made for subjects it names;
    // an open's person is the one the users' identity provider signed for, so it is not counted
    String jasmine = Tokens.forUser("jasmine", "password");
    String subject = subject(jasmine);
    assertThat(purposes(subject)).as("jasmine's keys before her first open").isEmpty();
    String spent = space + "/" + airlock(KEEPS);
    while (newKeys.tryAcquire(spent)) {
      // the minute's new keys of this airlock, all of them
    }

    // Act
    HttpResponse<String> response = pod.open(token(KEEPS, "v1"), jasmine, body(KEEPS, "v1"));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(purposes(subject)).containsExactly("memory");
  }

  // The append's checks, in their order

  @Test
  void givenATicketThatStored_whenAppendedAgain_then200WithTheSamePosition() {
    // Arrange
    String token = token(KEEPS, "v1");
    String ticket = pod.ticket(token, eric, body(KEEPS, "v1"));
    String body = appendBody(ticket, AT, QUESTION);

    // Act
    HttpResponse<String> first = pod.append(token, body);
    HttpResponse<String> again = pod.append(token, body);

    // Assert
    assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
    assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
    assertThat(JSON.readTree(first.body())).isEqualTo(JSON.readTree("{\"position\":1}"));
    assertThat(JSON.readTree(again.body())).isEqualTo(JSON.readTree("{\"position\":1}"));
    // one row, with the pod's trace id as it was sent
    assertThat(
            db.sql(
                    "SELECT e.trace_id FROM conversation_exchanges e JOIN conversations c"
                        + " ON c.id = e.conversation WHERE c.space = ?")
                .param(space)
                .query(String.class)
                .list())
        .containsExactly(TRACE_ID);
  }

  /** One call of the pod's with the ticket of an open of the test's own. */
  @FunctionalInterface
  interface Append {
    HttpResponse<String> made(ConversationIngestIntegrationTest test, String ticket);
  }

  static Stream<Arguments> failingAppends() {
    return Stream.of(
        failing(
            "no token",
            401,
            "an ingest token is required",
            (t, ticket) -> t.pod.append(null, appendBody(ticket, AT, QUESTION))),
        failing(
            "a body that is no JSON object",
            400,
            "not a JSON object",
            (t, ticket) -> t.pod.append(t.token(KEEPS, "v1"), ticket)),
        failing(
            "a body larger than 1 MiB and twice the largest answer kept",
            400,
            "larger than 1572864 bytes",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION)
                        .put("padding", "a".repeat(1024 * 1024 + 2 * 262_144))
                        .toString())),
        failing(
            // the reader would choose one: such a body is not the request
            "a body naming its ticket twice",
            400,
            "not a JSON object",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendBody(ticket, AT, QUESTION)
                        .replaceFirst("\\{", "{\"ticket\":\"" + ticket + "\","))),
        failing(
            "no ticket",
            403,
            "ticket refused",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION).without("ticket").toString())),
        failing(
            "a ticket that is a number",
            403,
            "ticket refused",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION).put("ticket", 42).toString())),
        failing(
            "a ticket with one character changed",
            403,
            "ticket refused",
            (t, ticket) ->
                t.pod.append(t.token(KEEPS, "v1"), appendBody(changed(ticket), AT, QUESTION))),
        failing(
            "a ticket issued 31 minutes ago",
            403,
            "ticket refused",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendBody(
                        signed(
                            payload(ticket)
                                .put("exp", Instant.now().minusSeconds(60).getEpochSecond())),
                        AT,
                        QUESTION))),
        failing(
            // Signed, current and of this version: only its length refuses it, where without the
            // cap it would store, under an id of 3,100 characters
            "a ticket of more than 4,096 characters, its id long",
            403,
            "ticket refused",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendBody(
                        signed(payload(ticket).put("id", "0".repeat(3_100))), AT, QUESTION))),
        failing(
            "v2's token with v1's ticket",
            403,
            "forbidden",
            (t, ticket) -> t.pod.append(t.token(KEEPS, "v2"), appendBody(ticket, AT, QUESTION))),
        failing(
            "the other airlock's token",
            403,
            "forbidden",
            (t, ticket) ->
                t.pod.append(t.token(KEEPS_TOO, "v1"), appendBody(ticket, AT, QUESTION))),
        failing(
            "no at",
            400,
            "at",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION).without("at").toString())),
        failing(
            "an at that is no instant",
            400,
            "at",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION).put("at", "yesterday").toString())),
        failing(
            "an at that is a number",
            400,
            "at",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION).put("at", AT.toEpochMilli()).toString())),
        failing(
            // PostgreSQL would take it, but no time of a pod's is, and a year of five digits or
            // more is past what every reader of the column expects
            "an at in the year 10000",
            400,
            "at",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION)
                        .put("at", "+10000-01-01T00:00:00Z")
                        .toString())),
        failing(
            "no question",
            400,
            "question",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION).without("question").toString())),
        failing(
            "a blank question",
            400,
            "question",
            (t, ticket) -> t.pod.append(t.token(KEEPS, "v1"), appendBody(ticket, AT, " \n\t"))),
        failing(
            "a question of 16,385 bytes",
            400,
            "question",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"), appendBody(ticket, AT, "é".repeat(8_192) + "a"))),
        failing(
            "a question that is a number",
            400,
            "question",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION).put("question", 42).toString())),
        failing(
            // its UTF-8 would hold ? in its place: not the question that was asked
            "a question no UTF-8 can carry: a lone surrogate",
            400,
            "question",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, "LONE").toString().replace("LONE", "a\\ud800b"))),
        failing(
            "a trace_id that is a number",
            400,
            "trace_id",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION).put("trace_id", 42).toString())),
        // The column is kept in clear: the audit line's shape, the whole value, or nothing
        failingTraceId("a trace_id of 31 characters", TRACE_ID.substring(1)),
        failingTraceId("a trace_id of 33 characters", TRACE_ID + "0"),
        failingTraceId("a trace_id in upper case", TRACE_ID.toUpperCase(Locale.ROOT)),
        failingTraceId(
            "a trace_id of 32 characters, one not hexadecimal", TRACE_ID.substring(0, 31) + "g"),
        failingTraceId("an empty trace_id", ""),
        failingTraceId("the trace id with a space before it", " " + TRACE_ID),
        failingTraceId("the trace id and a line break", TRACE_ID + "\n"),
        failingTraceId("the question itself as the trace_id", QUESTION),
        // The answer travels as text: the document itself, byte for byte, and nothing else
        failingAnswer("an answer that is a number", json -> json.put("answer", 42).toString()),
        failingAnswer(
            "an answer that is the object itself, not its text",
            json -> json.set("answer", JSON.readTree(ANSWER)).toString()),
        failingAnswer(
            "an answer that is a list",
            json -> json.set("answer", JSON.createArrayNode().add(ANSWER)).toString()),
        failingAnswer(
            "an answer whose text is no JSON", json -> json.put("answer", "not json").toString()),
        failingAnswer(
            "an answer whose text is a JSON list", json -> json.put("answer", "[1,2]").toString()),
        failingAnswer(
            // what follows the object would be embedded with it, and no reader could parse both
            "an answer whose text is a JSON object and more",
            json -> json.put("answer", ANSWER + " {}").toString()),
        failingAnswer(
            // its UTF-8 would hold ? in its place: not the document the pod wrote
            "an answer no UTF-8 can carry: a lone surrogate",
            json ->
                json.put("answer", "{\"answer\":\"LONE\"}")
                    .toString()
                    .replace("LONE", "a\\ud800b")));
  }

  /** An append right but for its trace_id. */
  private static Arguments failingTraceId(String name, String traceId) {
    return failing(
        name,
        400,
        "trace_id",
        (t, ticket) ->
            t.pod.append(
                t.token(KEEPS, "v1"),
                appendJson(ticket, AT, QUESTION).put("trace_id", traceId).toString()));
  }

  /** An append right but for its answer: the body as the function writes it. */
  private static Arguments failingAnswer(String name, Function<ObjectNode, String> body) {
    return failing(
        name,
        400,
        "answer",
        (t, ticket) ->
            t.pod.append(t.token(KEEPS, "v1"), body.apply(appendJson(ticket, AT, QUESTION))));
  }

  @ParameterizedTest
  @MethodSource("failingAppends")
  void givenAnAppendThatFails_whenAnswered_thenItsStatusAndNothingStored(
      Append call, int status, String detail) {
    // Arrange
    String ticket = pod.ticket(token(KEEPS, "v1"), eric, body(KEEPS, "v1"));

    // Act
    HttpResponse<String> response = call.made(this, ticket);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(detail(response)).isEqualTo(detail);
    assertNoText(response);
    assertThat(conversations()).isZero();
    assertThat(exchanges()).isZero();
  }

  static Stream<Arguments> twoFailingAppendChecks() {
    return Stream.of(
        failing(
            "no token, and a ticket with one character changed: check 1",
            401,
            "an ingest token is required",
            (t, ticket) -> t.pod.append(null, appendBody(changed(ticket), AT, QUESTION))),
        failing(
            // the ticket is in the body: no ticket is read from a body that is not the request
            "a body that is no JSON object, under another version's token: the body",
            400,
            "not a JSON object",
            (t, ticket) -> t.pod.append(t.token(KEEPS, "v2"), "not json")),
        failing(
            "a ticket with one character changed, under another version's token: check 2",
            403,
            "ticket refused",
            (t, ticket) ->
                t.pod.append(t.token(KEEPS, "v2"), appendBody(changed(ticket), AT, QUESTION))),
        failing(
            "another version's token, and a blank question: check 3",
            403,
            "forbidden",
            (t, ticket) -> t.pod.append(t.token(KEEPS, "v2"), appendBody(ticket, AT, " "))),
        failing(
            "another version's token, and a trace_id that is a number: check 3",
            403,
            "forbidden",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v2"),
                    appendJson(ticket, AT, QUESTION).put("trace_id", 42).toString())),
        failing(
            "a trace_id that is a number, and an answer that is a number: trace_id first",
            400,
            "trace_id",
            (t, ticket) ->
                t.pod.append(
                    t.token(KEEPS, "v1"),
                    appendJson(ticket, AT, QUESTION)
                        .put("trace_id", 42)
                        .put("answer", 42)
                        .toString())),
        failing(
            "a blank question, on an airlock that keeps none since the open: check 4",
            400,
            "question",
            (t, ticket) -> {
              t.pod.keep(t.admin, t.space, t.airlock(KEEPS), false);
              return t.pod.append(t.token(KEEPS, "v1"), appendBody(ticket, AT, " "));
            }),
        failing(
            "a ticket that stored, on an airlock that keeps none since: check 5",
            409,
            "the airlock keeps no conversations",
            (t, ticket) -> {
              String body = appendBody(ticket, AT, "stored before");
              assertThat(t.pod.append(t.token(KEEPS, "v1"), body).statusCode()).isEqualTo(201);
              t.pod.keep(t.admin, t.space, t.airlock(KEEPS), false);
              return t.pod.append(t.token(KEEPS, "v1"), body);
            }));
  }

  @ParameterizedTest
  @MethodSource("twoFailingAppendChecks")
  void givenTwoFailingChecks_whenAppended_thenTheEarlierAnswers(
      Append call, int status, String detail) {
    // Arrange
    String ticket = pod.ticket(token(KEEPS, "v1"), eric, body(KEEPS, "v1"));

    // Act
    HttpResponse<String> response = call.made(this, ticket);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(detail(response)).isEqualTo(detail);
    assertNoText(response);
  }

  @Test
  void givenTheKeyServiceIsDown_whenAPersonWhoseKeyIsNotInMemoryAppends_then503AndNothingStored() {
    // Arrange: a ticket for a person no open has met, so no key of theirs is in memory
    String someone = "someone-" + UUID.randomUUID();
    String ticket =
        ConversationPod.ticket(
            space, airlock(KEEPS), "v1", someone, CONVERSATION, Instant.now().plusSeconds(600));
    KeyServiceThatGoesDown.DOWN.set(true);

    // Act
    HttpResponse<String> response =
        pod.append(token(KEEPS, "v1"), appendBody(ticket, AT, QUESTION));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
    assertThat(detail(response)).isEqualTo("key service unavailable");
    assertThat(purposes(someone)).isEmpty();
    assertThat(conversations()).isZero();
  }

  /**
   * Only a forged ticket can name such an id, the open's check 2 refusing it; the fault is still
   * the backend's to keep out of its log, where PostgreSQL's message would quote the whole row.
   */
  @Test
  void givenATicketWhoseConversationTheTableRefuses_whenAppended_thenAFaultThatLogsNoneOfIt(
      CapturedOutput output) {
    // Arrange: signed, so past every check, with an id the table's own check refuses
    String someone = "someone-" + UUID.randomUUID();
    String refused = "refused|conversation-QX7W";
    String ticket =
        ConversationPod.ticket(
            space, airlock(KEEPS), "v1", someone, refused, Instant.now().plusSeconds(600));

    // Act
    HttpResponse<String> response =
        pod.append(token(KEEPS, "v1"), appendBody(ticket, AT, QUESTION));

    // Assert: the fault reached the log, and neither the person, nor the id, nor the question
    assertThat(response.statusCode()).isEqualTo(500);
    assertThat(output.getAll())
        .contains("the exchange was not stored: DataIntegrityViolationException (SQL state 23514)")
        .doesNotContain(someone)
        .doesNotContain("QX7W")
        .doesNotContain("Failing row")
        .doesNotContain(MARKERS);
    assertThat(response.body()).doesNotContain(someone).doesNotContain("QX7W");
    assertThat(conversations()).isZero();
  }

  @Test
  void givenAQuestionOf16384Bytes_whenAppended_thenStored() {
    // Arrange: two bytes of UTF-8 each
    String longest = "é".repeat(8_192);
    String token = token(KEEPS, "v1");
    String ticket = pod.ticket(token, eric, body(KEEPS, "v1"));

    // Act
    HttpResponse<String> appended = pod.append(token, appendBody(ticket, AT, longest));

    // Assert
    assertThat(appended.statusCode()).as(appended.body()).isEqualTo(201);
    assertThat(opened(eric, CONVERSATION).path("questions")).isEqualTo(questions(longest, AT));
  }

  @Test
  void givenThePersonsTokenIsGone_whenAppended_thenStored() {
    // Arrange: the append never reads a person's token, whether there is one or not
    String token = token(KEEPS, "v1");
    String first = pod.ticket(token, eric, body(KEEPS, "v1"));
    String second = pod.ticket(token, eric, body(KEEPS, "v1"));

    // Act
    HttpResponse<String> withNone = pod.append(token, appendBody(first, AT, "first"));
    HttpResponse<String> withARefusedOne =
        pod.append(token, "not.a.token", appendBody(second, AT.plusSeconds(1), "second"));

    // Assert
    assertThat(withNone.statusCode()).as(withNone.body()).isEqualTo(201);
    assertThat(withARefusedOne.statusCode()).as(withARefusedOne.body()).isEqualTo(201);
    assertThat(exchanges()).isEqualTo(2);
  }

  @Test
  void givenKeepSwitchedOffSinceTheOpen_whenAppended_then409AndNothingStored() {
    // Arrange
    String token = token(KEEPS, "v1");
    String ticket = pod.ticket(token, eric, body(KEEPS, "v1"));
    pod.keep(admin, space, airlock(KEEPS), false);

    // Act
    HttpResponse<String> response = pod.append(token, appendBody(ticket, AT, QUESTION));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(409);
    assertThat(detail(response)).isEqualTo("the airlock keeps no conversations");
    assertThat(conversations()).isZero();
    assertThat(exchanges()).isZero();
  }

  @Test
  void
      givenTheConversationWasDeletedSinceTheOpen_whenAppended_thenMadeAgainWithThatExchangeAlone() {
    // Arrange
    store(eric, CONVERSATION, "first", AT);
    store(eric, CONVERSATION, "second", AT.plusSeconds(1));
    String token = token(KEEPS, "v1");
    String ticket = pod.ticket(token, eric, body(KEEPS, "v1"));
    db.sql("DELETE FROM conversations WHERE space = ?").param(space).update();

    // Act
    HttpResponse<String> appended =
        pod.append(token, appendBody(ticket, AT.plusSeconds(2), "third"));

    // Assert
    assertThat(appended.statusCode()).as(appended.body()).isEqualTo(201);
    assertThat(JSON.readTree(appended.body())).isEqualTo(JSON.readTree("{\"position\":1}"));
    assertThat(opened(eric, CONVERSATION).path("questions"))
        .isEqualTo(questions("third", AT.plusSeconds(2)));
  }

  // At once

  @Test
  void givenTwelveAppendsAtOnce_whenStored_thenPositionsOneToTwelve() throws Exception {
    // Arrange
    String token = token(KEEPS, "v1");
    List<String> tickets =
        IntStream.range(0, 12).mapToObj(i -> pod.ticket(token, eric, body(KEEPS, "v1"))).toList();
    CyclicBarrier together = new CyclicBarrier(tickets.size());
    ExecutorService threads = Executors.newFixedThreadPool(tickets.size());
    List<Future<HttpResponse<String>>> appends = new ArrayList<>();

    // Act
    try {
      for (int i = 0; i < tickets.size(); i++) {
        String body = appendBody(tickets.get(i), AT.plusSeconds(i), "question " + i);
        appends.add(
            threads.submit(() -> {
              together.await(PATIENCE_SECONDS, TimeUnit.SECONDS);
              return pod.append(token, body);
            }));
      }
      for (Future<HttpResponse<String>> append : appends) {
        HttpResponse<String> response = append.get(PATIENCE_SECONDS, TimeUnit.SECONDS);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
      }
    } finally {
      threads.shutdownNow();
    }

    // Assert
    assertThat(
            db.sql(
                    "SELECT e.position FROM conversation_exchanges e JOIN conversations c"
                        + " ON c.id = e.conversation WHERE c.space = ? ORDER BY e.position")
                .param(space)
                .query(Long.class)
                .list())
        .containsExactlyElementsOf(LongStream.rangeClosed(1, 12).boxed().toList());
  }

  @Test
  void givenTheSameTicketTwiceAtOnce_whenStored_thenOnce() throws Exception {
    // Arrange: the conversation's row held here, so that both appends are past every check and
    // wait on it together, as two calls at once do
    store(eric, CONVERSATION, "first", AT);
    String token = token(KEEPS, "v1");
    String ticket = pod.ticket(token, eric, body(KEEPS, "v1"));
    String body = appendBody(ticket, AT.plusSeconds(1), QUESTION);
    ExecutorService threads = Executors.newFixedThreadPool(2);
    List<HttpResponse<String>> responses = new ArrayList<>();

    // Act
    try (Connection holder = ownDatabase()) {
      holder.setAutoCommit(false);
      try (PreparedStatement lock =
          holder.prepareStatement("SELECT 1 FROM conversations WHERE space = ? FOR UPDATE")) {
        lock.setString(1, space);
        lock.executeQuery();
      }
      List<Future<HttpResponse<String>>> twice =
          List.of(
              threads.submit(() -> pod.append(token, body)),
              threads.submit(() -> pod.append(token, body)));
      awaitWaitingOnALock(2);
      holder.commit();
      for (Future<HttpResponse<String>> append : twice) {
        responses.add(append.get(PATIENCE_SECONDS, TimeUnit.SECONDS));
      }
    } finally {
      threads.shutdownNow();
    }
    HttpResponse<String> next =
        pod.append(
            token,
            appendBody(pod.ticket(token, eric, body(KEEPS, "v1")), AT.plusSeconds(2), "third"));

    // Assert: the second rolled back, gave its position back and answered the first's
    assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 200);
    assertThat(responses)
        .extracting(r -> JSON.readTree(r.body()).path("position").asLong())
        .containsExactly(2L, 2L);
    assertThat(
            db.sql("SELECT count(*) FROM conversation_exchanges WHERE ticket = ?")
                .param(payload(ticket).path("id").asString())
                .query(Long.class)
                .single())
        .isEqualTo(1);
    assertThat(JSON.readTree(next.body()).path("position").asLong()).isEqualTo(3);
  }

  // What is kept, and where

  @Test
  void givenAKnownQuestion_whenStored_thenNoTableHoldsItInClear() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);
    store(ivy, CONVERSATION, QUESTION, ANSWER, AT.plusSeconds(1));

    // Act
    Map<String, List<String>> rows = rowsAsJson();
    Map<String, List<byte[]>> bytes = byteColumns();

    // Assert: the questions and their answers are there, sealed
    assertThat(rows.get("conversation_exchanges")).hasSizeGreaterThanOrEqualTo(2);
    assertThat(bytes.get("conversation_exchanges.question")).hasSizeGreaterThanOrEqualTo(2);
    assertThat(bytes.get("conversation_exchanges.answer")).hasSizeGreaterThanOrEqualTo(2);
    assertNoneHolds(MARKERS, rows, bytes);
  }

  @Test
  void givenKeysOutsideTheContract_whenOpenedAndAppended_thenIgnoredAndNotKept() {
    // Arrange: an answer's text under a key the append does not name is no answer
    String token = token(KEEPS, "v1");
    String reply = "Your notice period is three months. QWPV-2208";
    String trace = "trace-of-the-test-" + suffix;

    // Act
    HttpResponse<String> opened =
        pod.open(
            token,
            eric,
            openJson(KEEPS, CONVERSATION).put("question", QUESTION).put("hint", trace).toString());
    HttpResponse<String> appended =
        pod.append(
            token,
            appendJson(JSON.readTree(opened.body()).path("ticket").asString(), AT, QUESTION)
                .putNull("trace_id")
                .put("reply", reply)
                .put("hint", trace)
                .toString());

    // Assert: the exchange is stored, without a trace id, and nothing of the rest is kept
    assertThat(opened.statusCode()).as(opened.body()).isEqualTo(200);
    assertThat(appended.statusCode()).as(appended.body()).isEqualTo(201);
    assertThat(
            db.sql(
                    "SELECT count(*) FROM conversation_exchanges e JOIN conversations c"
                        + " ON c.id = e.conversation WHERE c.space = ?"
                        + " AND e.answer IS NULL AND e.trace_id IS NULL")
                .param(space)
                .query(Long.class)
                .single())
        .isEqualTo(1);
    assertNoneHolds(List.of("QWPV-2208", "three months", trace), rowsAsJson(), byteColumns());
  }

  @Test
  void givenAnAirlockThatKeepsNone_whenExchangesAreTried_thenTheTablesStayEmpty() {
    // Arrange: a ticket the open would never issue for it, signed all the same
    String token = token(KEEPS_NONE, "v1");
    String ticket =
        ConversationPod.ticket(
            space,
            airlock(KEEPS_NONE),
            "v1",
            subject(eric),
            CONVERSATION,
            Instant.now().plusSeconds(600));

    // Act
    HttpResponse<String> opened = pod.open(token, eric, body(KEEPS_NONE, "v1"));
    HttpResponse<String> appended = pod.append(token, appendBody(ticket, AT, QUESTION));

    // Assert
    assertThat(opened.statusCode()).isEqualTo(409);
    assertThat(appended.statusCode()).isEqualTo(409);
    assertThat(
            db.sql("SELECT count(*) FROM conversations WHERE space = ? AND airlock = ?")
                .params(space, airlock(KEEPS_NONE))
                .query(Long.class)
                .single())
        .isZero();
    assertThat(
            db.sql(
                    "SELECT count(*) FROM conversation_exchanges e JOIN conversations c"
                        + " ON c.id = e.conversation WHERE c.space = ? AND c.airlock = ?")
                .params(space, airlock(KEEPS_NONE))
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void givenAStoredQuestionThatDoesNotOpen_whenOpened_thenSkippedAndCounted() {
    // Arrange: one byte of the second question's ciphertext flipped at rest
    store(eric, CONVERSATION, "first", AT);
    store(eric, CONVERSATION, "second", AT.plusSeconds(1));
    store(eric, CONVERSATION, "third", AT.plusSeconds(2));
    db.sql(
            "UPDATE conversation_exchanges e SET question = set_byte(e.question, 20,"
                + " get_byte(e.question, 20) # 1) FROM conversations c"
                + " WHERE c.id = e.conversation AND c.space = ? AND e.position = 2")
        .param(space)
        .update();
    double before = unreadable();

    // Act
    JsonNode opened = opened(eric, CONVERSATION);

    // Assert
    ArrayNode others = JSON.createArrayNode();
    others.add(question("first", AT)).add(question("third", AT.plusSeconds(2)));
    assertThat(opened.path("questions")).isEqualTo(others);
    assertThat(unreadable()).isEqualTo(before + 1);
  }

  // The port

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/v1/conversations/open",
        "/v1/conversations/exchanges",
        // what the handlers' mapping decodes to them
        "/v1/conversations/%6Fpen",
        "/v1/conversations/%65xchanges"
      })
  void givenTheApiPort_whenTheConversationEndpointsAreAsked_then404(String path) {
    // Arrange: a body the ingest port would take
    String ticket = pod.ticket(token(KEEPS, "v1"), eric, body(KEEPS, "v1"));
    String body = path.endsWith("pen") ? body(KEEPS, "v1") : appendBody(ticket, AT, QUESTION);

    // Act
    HttpResponse<String> response = pod.api("POST", admin, path, body);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
    assertThat(exchanges()).isZero();
  }

  @Test
  void givenAnAnswer_whenRead_thenNoStore() {
    // Arrange
    String token = token(KEEPS, "v1");

    // Act
    HttpResponse<String> opened = pod.open(token, eric, body(KEEPS, "v1"));
    HttpResponse<String> appended =
        pod.append(
            token,
            appendBody(JSON.readTree(opened.body()).path("ticket").asString(), AT, QUESTION));

    // Assert
    assertThat(opened.statusCode()).isEqualTo(200);
    assertThat(appended.statusCode()).isEqualTo(201);
    assertThat(opened.headers().allValues("Cache-Control")).containsExactly("no-store");
    assertThat(appended.headers().allValues("Cache-Control")).containsExactly("no-store");
  }

  // Helpers

  private static Arguments failing(String name, int status, String detail, Call call) {
    return arguments(named(name, call), status, detail);
  }

  private static Arguments failing(String name, int status, String detail, Append call) {
    return arguments(named(name, call), status, detail);
  }

  /** The test's own airlock of that kind; any other name, one that does not exist. */
  private String airlock(String kind) {
    return kind + "-" + suffix;
  }

  /** The ingest token of the version of the test's own airlock of that kind. */
  private String token(String kind, String version) {
    return ConversationPod.ingestToken(space, airlock(kind), version);
  }

  /** The open's body for the conversation every test of this class stores in. */
  private String body(String kind, String version) {
    return openBody(space, airlock(kind), version, CONVERSATION);
  }

  /** The open's body of v1 of the airlock that keeps, for another conversation or none. */
  private String body(String conversation) {
    return openBody(space, airlock(KEEPS), "v1", conversation);
  }

  private ObjectNode openJson(String kind, String conversation) {
    return (ObjectNode) JSON.readTree(openBody(space, airlock(kind), "v1", conversation));
  }

  /** In v1 of the airlock that keeps. */
  private void store(String person, String conversation, String question, Instant at) {
    pod.store(token(KEEPS, "v1"), person, body(conversation), at, question);
  }

  /** The same, with its answer document. */
  private void store(
      String person, String conversation, String question, String answer, Instant at) {
    pod.store(token(KEEPS, "v1"), person, body(conversation), at, question, answer);
  }

  /** The answer column of the test's one conversation at that position: null when none is kept. */
  private byte[] answerAt(long position) {
    return db.sql(
            "SELECT e.answer FROM conversation_exchanges e JOIN conversations c"
                + " ON c.id = e.conversation WHERE c.space = ? AND e.position = ?")
        .params(space, position)
        // an Optional for each row: a NULL is a row all the same
        .query((rs, n) -> Optional.ofNullable(rs.getBytes(1)))
        .single()
        .orElse(null);
  }

  /** The open of v1 of the airlock that keeps, which must succeed. */
  private JsonNode opened(String person, String conversation) {
    HttpResponse<String> opened = pod.open(token(KEEPS, "v1"), person, body(conversation));
    assertThat(opened.statusCode()).as(opened.body()).isEqualTo(200);
    return JSON.readTree(opened.body());
  }

  private static ObjectNode question(String text, Instant at) {
    return JSON.createObjectNode().put("text", text).put("at", at.toString());
  }

  private static ArrayNode questions(String text, Instant at) {
    return JSON.createArrayNode().add(question(text, at));
  }

  /** The same length, one character another. */
  private static String changed(String ticket) {
    int middle = ticket.indexOf('.') / 2;
    char other = ticket.charAt(middle) == 'A' ? 'B' : 'A';
    return ticket.substring(0, middle) + other + ticket.substring(middle + 1);
  }

  private static String detail(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("detail").asString();
  }

  private static void assertNoText(HttpResponse<String> response) {
    assertThat(response.body()).doesNotContain(MARKERS);
  }

  private List<String> purposes(String subject) {
    return db.sql("SELECT purpose FROM person_keys WHERE subject = ? ORDER BY purpose")
        .param(subject)
        .query(String.class)
        .list();
  }

  private long conversations() {
    return db.sql("SELECT count(*) FROM conversations WHERE space = ?")
        .param(space)
        .query(Long.class)
        .single();
  }

  private long exchanges() {
    return db.sql(
            "SELECT count(*) FROM conversation_exchanges e JOIN conversations c"
                + " ON c.id = e.conversation WHERE c.space = ?")
        .param(space)
        .query(Long.class)
        .single();
  }

  private double unreadable() {
    return meters.get("aisolate.conversations.unreadable").counter().count();
  }

  /** The tables of conversations and keys, each row as PostgreSQL writes it as JSON. */
  private Map<String, List<String>> rowsAsJson() {
    Map<String, List<String>> rows = new LinkedHashMap<>();
    for (String table : CONVERSATION_TABLES) {
      rows.put(
          table,
          db.sql("SELECT row_to_json(t)::text FROM " + table + " t").query(String.class).list());
    }
    return rows;
  }

  /** Their bytea columns, as bytes: JSON would show them in hex. */
  private Map<String, List<byte[]>> byteColumns() {
    Map<String, List<byte[]>> bytes = new LinkedHashMap<>();
    for (String table : CONVERSATION_TABLES) {
      for (String column :
          db.sql(
                  "SELECT column_name FROM information_schema.columns"
                      + " WHERE table_name = ? AND data_type = 'bytea'")
              .param(table)
              .query(String.class)
              .list()) {
        bytes.put(
            table + "." + column,
            db.sql("SELECT " + column + " FROM " + table + " WHERE " + column + " IS NOT NULL")
                .query((rs, n) -> rs.getBytes(1))
                .list());
      }
    }
    return bytes;
  }

  private static void assertNoneHolds(
      List<String> texts, Map<String, List<String>> rows, Map<String, List<byte[]>> bytes) {
    rows.forEach((table, json) ->
        assertThat(json).as(table).noneMatch(row -> texts.stream().anyMatch(row::contains)));
    bytes.forEach((column, values) ->
        assertThat(values)
            .as(column)
            .noneMatch(value -> texts.stream().anyMatch(text -> holds(value, text))));
  }

  private static boolean holds(byte[] value, String marker) {
    byte[] needle = marker.getBytes(StandardCharsets.UTF_8);
    outer:
    for (int i = 0; i + needle.length <= value.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (value[i + j] != needle[j]) {
          continue outer;
        }
      }
      return true;
    }
    return false;
  }

  /** This class's database, as the container's superuser, outside the backend's pool. */
  private static Connection ownDatabase() throws SQLException {
    var postgres = Containers.aisolate();
    return DriverManager.getConnection(
        "jdbc:postgresql://"
            + postgres.getHost()
            + ":"
            + postgres.getMappedPort(5432)
            + "/conversation_ingest",
        "aisolate",
        "aisolate");
  }

  /** Until that many of the backend's statements wait on a lock in this class's database. */
  private void awaitWaitingOnALock(int statements) throws InterruptedException {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(PATIENCE_SECONDS));
    while (db.sql(
                "SELECT count(*) FROM pg_stat_activity"
                    + " WHERE datname = current_database() AND wait_event_type = 'Lock'")
            .query(Long.class)
            .single()
        < statements) {
      assertThat(Instant.now()).as("the appends waiting on the row").isBefore(deadline);
      Thread.sleep(20);
    }
  }
}
