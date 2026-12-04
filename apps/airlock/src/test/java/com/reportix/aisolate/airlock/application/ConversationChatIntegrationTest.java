package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.ChatEvent;
import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.airlock.infrastructure.conversation.BackendConversations;
import com.reportix.aisolate.airlock.infrastructure.conversation.ConversationsFactory;
import com.reportix.aisolate.airlock.infrastructure.plugins.ExchangeManagerFactory;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.ConversationBackendStub;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.plugins.testing.HandlerJars;
import com.reportix.aisolate.plugins.testing.PluginJars;
import com.reportix.aisolate.sdk.Conversation;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A person's conversation as the served pod keeps it at the backend: opened after admission with
 * the person's token, each answered exchange appended without it, and what the developer's memory
 * handler is handed. The backend is {@link ConversationBackendStub}, which keeps each person's
 * conversations apart by the {@code sub} of the token it is handed.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {AirlockTestConfig.class, ConversationChatIntegrationTest.Release.class})
@Import(ConversationChatIntegrationTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
class ConversationChatIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String KEEPER = "keeper";
  private static final String FORGETTER = "forgetter";

  /** keeper's draft, whose one tester is eric. */
  private static final String DRAFT = "trial";

  private static final String INGEST_TOKEN = "ingest-token-of-memory-lab";

  /** Tells the model the conversation's id and every earlier question, as a context message. */
  private static final PluginJars.Plugin RECALL =
      new PluginJars.Plugin(
          "com.example.lab.ConversationRecall",
          """
          package com.example.lab;
          import com.reportix.aisolate.sdk.*;
          public class ConversationRecall implements ConversationMemory {
            public void recall(Exchange exchange, AIsolateManager aisolate) {
              Conversation conversation = exchange.conversation();
              StringBuilder said =
                  new StringBuilder("Conversation " + conversation.id() + ", asked before:");
              for (PastQuestion question : conversation.questions()) {
                said.append(" [").append(question.text()).append("]");
              }
              exchange.addContext(said.toString());
            }
          }
          """);

  private static final byte[] JAR = HandlerJars.jarOf(RECALL);

  static final ConversationBackendStub BACKEND = ConversationBackendStub.start(INGEST_TOKEN);

  /** The release as the controller mounts it, and the version's ingest token. */
  static final Path RELEASE = writeRelease();

  static final class Release
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(
              "aisolate.config.dir=" + RELEASE.resolve("documents"),
              "aisolate.plugins.dir=" + RELEASE.resolve("plugins"),
              "aisolate.plugins.digests=" + sha256(JAR),
              "aisolate.audit.token-file=" + RELEASE.resolve("ingest-token"),
              "aisolate.conversations.url=" + BACKEND.url())
          .applyTo(context);
    }
  }

  @TestConfiguration
  static class Stubs {
    @Bean
    @Primary
    ScriptedChatModel scriptedChatModel() {
      return new ScriptedChatModel();
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired ScriptedChatModel model;

  private final String eric = Tokens.forUser("eric", "password");

  @BeforeEach
  void reset() {
    model.reset();
    BACKEND.reset();
  }

  @AfterAll
  static void stopBackend() {
    BACKEND.close();
  }

  @Test
  void givenAConversation_whenTheSecondQuestionIsAsked_thenTheModelIsToldTheFirst() {
    // Arrange: the first exchange streams, the second is collected
    model.answer("Three months.").answer("Six months.");
    frames(chat(port, KEEPER, eric, "What is my notice period?", "conversation-0001"));

    // Act
    HttpResponse<String> second =
        chat(port, KEEPER, eric, "application/json", "And for a manager?", "conversation-0001");

    // Assert
    assertThat(second.statusCode()).as("body: %s", second.body()).isEqualTo(200);
    assertThat(model.prompts().get(0).getContents())
        .contains("Conversation conversation-0001, asked before:")
        .doesNotContain("asked before: [");
    assertThat(model.prompts().get(1).getContents())
        .contains("Conversation conversation-0001, asked before: [What is my notice period?]");
  }

  @Test
  void givenAnotherConversation_whenAsked_thenNothingOfTheFirst() {
    // Arrange
    model.answer("Three months.").answer("Twenty days.").answer("Twenty days.");
    frames(chat(port, KEEPER, eric, "What is my notice period?", "conversation-0002"));

    // Act: another id, then none named
    frames(chat(port, KEEPER, eric, "How many days of leave?", "conversation-0003"));
    frames(chat(port, KEEPER, eric, "How many days of leave?", null));

    // Assert
    assertThat(model.prompts().get(1).getContents())
        .contains("Conversation conversation-0003, asked before:")
        .doesNotContain("What is my notice period?");
    assertThat(model.prompts().get(2).getContents())
        .contains("Conversation default, asked before:")
        .doesNotContain("What is my notice period?");
  }

  @Test
  void givenAnotherPerson_whenTheyAskUnderTheSameId_thenNothingOfTheFirst() {
    // Arrange
    model.answer("Three months.").answer("Three months.");
    frames(chat(port, KEEPER, eric, "What is my notice period?", "conversation-0004"));
    String leo = Tokens.forUser("leo", "password");

    // Act
    frames(chat(port, KEEPER, leo, "And mine?", "conversation-0004"));

    // Assert: the id is the client's, the person is the token's
    assertThat(model.prompts().get(1).getContents())
        .contains("Conversation conversation-0004, asked before:")
        .doesNotContain("What is my notice period?");
  }

  @Test
  void givenThePodStartedAgain_whenTheConversationGoesOn_thenTheFirstQuestionIsStillThere() {
    // Arrange
    model.answer("Three months.");
    frames(chat(port, KEEPER, eric, "What is my notice period?", "conversation-0005"));

    // Act: a second pod of the same version, on the same backend
    try (ConfigurableApplicationContext again =
        new SpringApplicationBuilder(AirlockApplication.class, Stubs.class)
            .initializers(new AirlockTestConfig(), new Release())
            .properties("server.port=0", "management.server.port=0")
            .run()) {
      ScriptedChatModel restarted = again.getBean(ScriptedChatModel.class).answer("Six months.");
      int restartedPort =
          again.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
      frames(chat(restartedPort, KEEPER, eric, "And for a manager?", "conversation-0005"));

      // Assert
      assertThat(restarted.prompts().getFirst().getContents())
          .contains("Conversation conversation-0005, asked before: [What is my notice period?]");
    }
  }

  @Test
  void givenAPersonTheAirlockDoesNotAdmit_whenTheyAsk_thenTheBackendHearsNothing() {
    // Arrange: an intern, whom neither the space nor the airlock lists
    String ivy = Tokens.forUser("ivy", "password");

    // Act
    HttpResponse<String> streamed =
        chat(port, KEEPER, ivy, "What is my notice period?", "conversation-0009");
    HttpResponse<String> collected =
        chat(
            port,
            KEEPER,
            ivy,
            "application/json",
            "What is my notice period?",
            "conversation-0009");

    // Assert: refused before any conversation is opened, so the person's token went nowhere
    assertThat(streamed.statusCode()).isEqualTo(403);
    assertThat(collected.statusCode()).isEqualTo(403);
    assertThat(BACKEND.requests()).isEmpty();
    assertThat(model.prompts()).isEmpty();
  }

  @Test
  void givenADraftThatKeepsConversations_whenAPersonWhoIsNoTesterAsks_thenTheBackendHearsNothing() {
    // Arrange: leo holds the airlock's role, and the draft's testers list eric alone
    String leo = Tokens.forUser("leo", "password");

    // Act
    HttpResponse<String> streamed =
        chat(
            port,
            KEEPER,
            DRAFT,
            leo,
            "text/event-stream",
            "What is my notice period?",
            "conversation-0041");
    HttpResponse<String> collected =
        chat(
            port,
            KEEPER,
            DRAFT,
            leo,
            "application/json",
            "What is my notice period?",
            "conversation-0041");

    // Assert: refused at admission, before any open, so nothing is appended and the person's token
    // went nowhere; the refusal's line names the conversation all the same
    assertThat(streamed.statusCode()).isEqualTo(403);
    assertThat(collected.statusCode()).isEqualTo(403);
    assertThat(BACKEND.requests()).isEmpty();
    assertThat(model.prompts()).isEmpty();
    assertThat(audit.events())
        .extracting(
            line -> line.path("event").asString(),
            line -> line.path("reason").asString(),
            line -> line.path("conversation").asString())
        .containsExactly(
            tuple("refusal", "tester", "conversation-0041"),
            tuple("refusal", "tester", "conversation-0041"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"text/event-stream", "application/json"})
  void givenADraftThatKeepsConversations_whenItsTesterAsks_thenOpenedAndAppendedLikeAnyone(
      String accept) {
    // Arrange: eric is the draft's tester, and asked it once before
    model.answer("Three months.").answer("Six months.");
    frames(
        chat(
            port,
            KEEPER,
            DRAFT,
            eric,
            "text/event-stream",
            "What is my notice period?",
            "conversation-0042"));

    // Act
    HttpResponse<String> response =
        chat(port, KEEPER, DRAFT, eric, accept, "And for a manager?", "conversation-0042");

    // Assert: each exchange opened with the version it asked and appended after its line, and the
    // second recalls the first
    assertThat(response.statusCode()).as("body: %s", response.body()).isEqualTo(200);
    assertThat(BACKEND.requests())
        .extracting(ConversationBackendStub.Request::path)
        .containsExactly(
            "/v1/conversations/open",
            "/v1/conversations/exchanges",
            "/v1/conversations/open",
            "/v1/conversations/exchanges");
    JsonNode opened = JSON.readTree(BACKEND.requests().get(2).body());
    assertThat(
            List.of(
                opened.path("airlock").asString(),
                opened.path("version").asString(),
                opened.path("conversation").asString()))
        .containsExactly(KEEPER, DRAFT, "conversation-0042");
    assertThat(JSON.readTree(BACKEND.requests().get(3).body()).path("question").asString())
        .isEqualTo("And for a manager?");
    assertThat(model.prompts().get(1).getContents())
        .contains("Conversation conversation-0042, asked before: [What is my notice period?]");
  }

  /** What the scripted model answers: characters beyond ASCII, and a surrogate standing alone. */
  static Stream<Arguments> answersBeyondAscii() {
    return Stream.of(
        arguments(named("beyond ASCII", "Drei Monate – für Führungskräfte sechs 📅.")),
        // Written by a String writer, it stays a character that UTF-8 cannot hold; written as
        // Spring MVC writes the body, it is an escape
        arguments(named("a lone surrogate", "Drei Monate \uD800 für Führungskräfte.")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answersBeyondAscii")
  void givenACallerAskingForJson_whenAnswered_thenTheStoredAnswerIsItsBodyByteForByte(String said) {
    // Arrange
    model.answer(said);

    // Act
    HttpResponse<byte[]> response =
        chat(
            port,
            KEEPER,
            "v1",
            eric,
            "application/json",
            "And for managers?",
            "conversation-0051",
            HttpResponse.BodyHandlers.ofByteArray());

    // Assert: the backend holds the very bytes the caller was sent
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(BACKEND.stored())
        .singleElement()
        .satisfies(stored -> {
          assertThat(stored.question()).isEqualTo("And for managers?");
          assertThat(stored.answer().getBytes(StandardCharsets.UTF_8)).isEqualTo(response.body());
        });
    // The append's own body holds the answer's characters as themselves, never as escapes: the
    // backend's bound on it assumes a JSON string at most doubles the document. The question is
    // ASCII, so only the answer can hold them
    assertThat(BACKEND.requests().getLast().body()).contains("für Führungskräfte");
  }

  @Test
  void givenAStreamingCaller_whenAnswered_thenTheStoredAnswerIsTheDocumentAJsonCallerGets() {
    // Arrange: the same answer, however asked
    model
        .answer("Drei Monate – für Führungskräfte sechs.")
        .answer("Drei Monate – für Führungskräfte sechs.");

    // Act: the same question, streamed, then as JSON
    frames(chat(port, KEEPER, eric, "What is my notice period?", "conversation-0052"));
    HttpResponse<String> collected =
        chat(
            port,
            KEEPER,
            eric,
            "application/json",
            "What is my notice period?",
            "conversation-0053");

    // Assert: each document names its own exchange's trace, and is otherwise the other's, byte for
    // byte
    assertThat(collected.statusCode()).as("body: %s", collected.body()).isEqualTo(200);
    List<ConversationBackendStub.Stored> stored = BACKEND.stored();
    assertThat(stored).hasSize(2);
    String streamedTrace = stored.get(0).traceId();
    String collectedTrace = stored.get(1).traceId();
    assertThat(streamedTrace).matches("[0-9a-f]{32}").isNotEqualTo(collectedTrace);
    assertThat(JSON.readTree(stored.get(0).answer()).path("trace_id").asString())
        .isEqualTo(streamedTrace);
    assertThat(stored.get(1).answer()).isEqualTo(collected.body());
    assertThat(stored.get(0).answer().replace(streamedTrace, collectedTrace))
        .isEqualTo(stored.get(1).answer());
  }

  /**
   * The same pod with an audit ingest, as the controller renders it beside the backend: it seals
   * its lines, so admission asks for the asker's audit key before anything else is done for them.
   */
  @Nested
  @ContextConfiguration(initializers = WithAnIngest.Ingest.class)
  class WithAnIngest {

    static final AuditBackendStub INGEST = AuditBackendStub.start();

    static final class Ingest
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {
      @Override
      public void initialize(ConfigurableApplicationContext context) {
        TestPropertyValues.of(
                "aisolate.audit.url=" + INGEST.ingestUrl(),
                "aisolate.audit.buffer-dir=" + RELEASE.resolve("buffer"))
            .applyTo(context);
      }
    }

    // This context's own, not the enclosing class's
    @LocalServerPort int sealingPort;
    @Autowired ScriptedChatModel sealingModel;

    @BeforeEach
    void resetTheIngest() {
      sealingModel.reset();
      INGEST.reset();
    }

    @AfterAll
    static void stopTheIngest() {
      INGEST.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/event-stream", "application/json"})
    void givenTheAskersAuditKeyUnavailable_whenTheyAsk_then503AndNoConversationIsOpened(
        String accept) {
      // Arrange: failing closed, the default, and the backend makes no audit key now
      INGEST.answerKeys(503, "");

      // Act
      HttpResponse<String> response =
          chat(sealingPort, KEEPER, eric, accept, "What is my notice period?", "conversation-0031");

      // Assert: refused at admission, before the open, so the person's token went nowhere
      assertThat(response.statusCode()).as("body: %s", response.body()).isEqualTo(503);
      assertThat(JSON.readTree(response.body()).path("detail").asString())
          .isEqualTo("audit unavailable");
      assertThat(INGEST.keyRequests()).hasSize(1);
      assertThat(BACKEND.requests()).isEmpty();
      assertThat(sealingModel.prompts()).isEmpty();
    }
  }

  /**
   * The same pod with an audit ingest that does not fail closed: an asker whose audit key cannot be
   * had is answered and their line dropped. The exchange is remembered all the same: they were
   * answered, so their next question recalls this one, and memory does not depend on the trail.
   */
  @Nested
  @ContextConfiguration(initializers = WithAnIngestThatDoesNotFailClosed.Ingest.class)
  class WithAnIngestThatDoesNotFailClosed {

    static final AuditBackendStub INGEST = AuditBackendStub.start();
    static final Path BUFFER = RELEASE.resolve("buffer-not-failing-closed");

    static final class Ingest
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {
      @Override
      public void initialize(ConfigurableApplicationContext context) {
        TestPropertyValues.of(
                "aisolate.audit.url=" + INGEST.ingestUrl(),
                "aisolate.audit.buffer-dir=" + BUFFER,
                "aisolate.audit.fail-closed=false")
            .applyTo(context);
      }
    }

    // This context's own, not the enclosing class's
    @LocalServerPort int openPort;
    @Autowired ScriptedChatModel openModel;

    @BeforeEach
    void resetTheIngest() {
      openModel.reset();
      INGEST.reset();
    }

    @AfterAll
    static void stopTheIngest() {
      INGEST.close();
    }

    @Test
    void givenTheAskersAuditKeyUnavailable_whenTheyAsk_thenAnsweredNoLineAndTheExchangeRemembered()
        throws Exception {
      // Arrange
      INGEST.answerKeys(503, "");
      openModel.answer("Three months.");
      Instant before = Instant.now().truncatedTo(ChronoUnit.MILLIS);

      // Act
      HttpResponse<String> response =
          chat(
              openPort,
              KEEPER,
              eric,
              "application/json",
              "What is my notice period?",
              "conversation-0032");

      // Assert: the answer stands and its line is dropped, sealed nowhere and clear nowhere
      assertThat(response.statusCode()).as("body: %s", response.body()).isEqualTo(200);
      JsonNode answer = JSON.readTree(response.body());
      assertThat(answer.path("answer").asString()).isEqualTo("Three months.");
      assertThat(audit.lines()).isEmpty();
      try (Stream<Path> buffered = Files.list(BUFFER)) {
        assertThat(buffered).isEmpty();
      }
      // The append carries what the line would have: the exchange's start and its trace
      List<ConversationBackendStub.Request> requests = BACKEND.requests();
      assertThat(requests)
          .extracting(ConversationBackendStub.Request::path)
          .containsExactly("/v1/conversations/open", "/v1/conversations/exchanges");
      JsonNode appended = JSON.readTree(requests.get(1).body());
      assertThat(appended.path("question").asString()).isEqualTo("What is my notice period?");
      assertThat(appended.path("trace_id").asString())
          .matches("[0-9a-f]{32}")
          .isEqualTo(answer.path("trace_id").asString());
      assertThat(Instant.parse(appended.path("at").asString())).isBetween(before, Instant.now());
    }
  }

  /**
   * The same pod handed a conversation that breaks its contract: its view throws, with a message
   * that quotes what it held. A bug of AIsolate's own, which the pod logs by its class alone.
   */
  @Nested
  @Import(WithAConversationThatBreaksItsContract.Broken.class)
  class WithAConversationThatBreaksItsContract {

    @TestConfiguration
    static class Broken {
      @Bean
      @Primary
      ConversationsFactory brokenConversations() {
        return new ConversationsFactory(
            "", null, new SimpleMeterRegistry(), BackendConversations.Waits.DEFAULT) {
          @Override
          public OpenConversation openFor(AirlockDefinition airlock, Jwt jwt, String requested) {
            return new OpenConversation() {
              @Override
              public String requested() {
                return requested;
              }

              @Override
              public Conversation view() {
                throw new IllegalStateException("could not read what " + requested + " asked");
              }

              @Override
              public void record(Instant at, String traceId, String question, String answer) {}
            };
          }
        };
      }
    }

    // This context's own, not the enclosing class's
    @LocalServerPort int brokenPort;
    @Autowired ScriptedChatModel brokenModel;

    /** The pod's own, which a test can make fail. */
    @MockitoSpyBean ExchangeManagerFactory brokenManagers;

    @ParameterizedTest
    @ValueSource(strings = {"text/event-stream", "application/json"})
    void givenWhatTheExchangeNeedsCannotBeBuilt_whenAsked_thenAnErrorStatusAndNoEmptyAnswer(
        String accept) {
      // Arrange: a bug before the agent loop, which writes the exchange's frames and its line
      doThrow(new IllegalStateException("no manager")).when(brokenManagers).createFor(any(), any());

      // Act
      HttpResponse<String> response =
          chat(brokenPort, KEEPER, eric, accept, "What is my notice period?", "conversation-0035");

      // Assert: the failure reaches the container as a failure, never a 200 with nothing in it
      assertThat(response.statusCode()).isEqualTo(500);
      assertThat(brokenModel.prompts()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/event-stream", "application/json"})
    void givenAConversationWhoseViewThrows_whenAsked_thenAnErrorAndTheLogNamesItsClassAlone(
        String accept, CapturedOutput output) throws Exception {
      // Act
      HttpResponse<String> response =
          chat(brokenPort, KEEPER, eric, accept, "What is my notice period?", "conversation-0033");

      // Assert: the person is told what any failure tells, and the model is never asked
      if (accept.equals("application/json")) {
        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(JSON.readTree(response.body()).path("detail").asString())
            .isEqualTo(ChatEvent.Error.COULD_NOT_COMPLETE.message());
      } else {
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(frames(response))
            .singleElement()
            .satisfies(frame -> assertThat(frame).contains("\"type\":\"error\""));
      }
      assertThat(brokenModel.prompts()).isEmpty();
      // One line of its own, its class and no message, and nothing of it from the container
      assertThat(output.getAll().lines().filter(line -> line.contains("exchange failed for")))
          .singleElement()
          .satisfies(line ->
              assertThat(line)
                  .endsWith("exchange failed for memory-lab/keeper: IllegalStateException"));
      assertThat(output.getAll()).doesNotContain("could not read what", "conversation-0033 asked");
    }
  }

  /**
   * The same pod against a backend whose answer never ends: its headers at once, then its body a
   * byte a tenth of a second, each byte within any read's timeout. Only a wait that bounds the
   * open's attempt whole, body and all, ends it sooner; the open's wait is half a second here.
   */
  @Nested
  @Import(WithABackendWhoseAnswerNeverEnds.HalfASecondToOpen.class)
  class WithABackendWhoseAnswerNeverEnds {

    static final TricklingBackend TRICKLING = TricklingBackend.start();

    @TestConfiguration
    static class HalfASecondToOpen {
      @Bean
      @Primary
      ConversationsFactory halfASecondToOpen() {
        return new ConversationsFactory(
            TRICKLING.url(),
            RELEASE.resolve("ingest-token").toString(),
            new SimpleMeterRegistry(),
            new BackendConversations.Waits(
                Duration.ofSeconds(2),
                Duration.ofMillis(500),
                Duration.ofSeconds(3),
                BackendConversations.Waits.DEFAULT.pauses(),
                BackendConversations.Waits.DEFAULT.history()));
      }
    }

    // This context's own, not the enclosing class's
    @LocalServerPort int tricklingPort;
    @Autowired ScriptedChatModel tricklingModel;

    @BeforeEach
    void resetTheModel() {
      tricklingModel.reset();
    }

    @AfterAll
    static void stopTheBackend() {
      TRICKLING.close();
    }

    @Test
    void givenABackendWhoseAnswerNeverEnds_whenAsked_thenTheAnswerOnceTheOpensWaitIsOver(
        CapturedOutput output) {
      // Arrange
      tricklingModel.answer("Three months.");

      // Act
      long started = System.nanoTime();
      List<String> streamed =
          frames(
              chat(tricklingPort, KEEPER, eric, "What is my notice period?", "conversation-0034"));
      Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

      // Assert: the wait bounds the open whole, so the backend holds no exchange
      assertThat(elapsed).isLessThan(Duration.ofMillis(2500));
      assertThat(streamed.getLast()).contains("\"type\":\"done\"");
      assertThat(tricklingModel.prompts().getFirst().getContents())
          .contains("Conversation conversation-0034, asked before:")
          .doesNotContain("asked before: [");
      assertThat(output.getOut().lines().filter(line -> line.contains("conversation not opened")))
          .singleElement()
          .satisfies(line ->
              assertThat(line)
                  .endsWith("conversation not opened for memory-lab/keeper: HttpTimeoutException"));
    }
  }

  /**
   * Answers each request at once and sends its body a byte a tenth of a second, for five seconds:
   * each byte comes within any read's timeout.
   */
  static final class TricklingBackend implements AutoCloseable {

    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer server;

    private TricklingBackend(HttpServer server) {
      this.server = server;
      server.createContext("/", TricklingBackend::trickle);
      server.setExecutor(threads);
      server.start();
    }

    static TricklingBackend start() {
      try {
        return new TricklingBackend(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0));
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    String url() {
      return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/conversations";
    }

    private static void trickle(HttpExchange exchange) throws IOException {
      try (exchange) {
        exchange.getRequestBody().readAllBytes();
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, 50);
        OutputStream body = exchange.getResponseBody();
        for (int i = 0; i < 50; i++) {
          Thread.sleep(Duration.ofMillis(100));
          body.write(' ');
          body.flush();
        }
      } catch (InterruptedException over) {
        Thread.currentThread().interrupt();
      } catch (IOException gone) {
        // the pod gave up and closed the connection
      }
    }

    @Override
    public void close() {
      server.stop(0);
      threads.shutdownNow();
    }
  }

  @Test
  void givenAnAirlockThatKeepsNone_whenAsked_thenTheBackendIsNotCalled() {
    // Arrange
    model.answer("Three months.").answer("Six months.");

    // Act
    frames(chat(port, FORGETTER, eric, "What is my notice period?", "conversation-0006"));
    frames(chat(port, FORGETTER, eric, "And for a manager?", "conversation-0006"));

    // Assert: the handler is handed the id the request named, and never a question
    assertThat(BACKEND.requests()).isEmpty();
    assertThat(model.prompts().get(1).getContents())
        .contains("Conversation conversation-0006, asked before:")
        .doesNotContain("asked before: [");
  }

  @Test
  void givenTheBackendIsDown_whenAsked_thenTheAnswerAllTheSame(CapturedOutput output) {
    // Arrange
    model.answer("Three months.").answer("Three months.");
    BACKEND.stop();

    // Act
    List<String> streamed =
        frames(chat(port, KEEPER, eric, "What is my notice period?", "conversation-0007"));
    HttpResponse<String> collected =
        chat(
            port,
            KEEPER,
            eric,
            "application/json",
            "What is my notice period?",
            "conversation-0007");

    // Assert: memory is not fail-closed; the operator reads why
    assertThat(streamed.getLast()).contains("\"type\":\"done\"");
    assertThat(collected.statusCode()).as("body: %s", collected.body()).isEqualTo(200);
    assertThat(JSON.readTree(collected.body()).path("answer").asString())
        .isEqualTo("Three months.");
    assertThat(model.prompts())
        .allSatisfy(prompt ->
            assertThat(prompt.getContents())
                .contains("Conversation conversation-0007, asked before:")
                .doesNotContain("asked before: ["));
    assertThat(output.getOut().lines().filter(line -> line.contains("conversation not opened")))
        .hasSize(2)
        .allSatisfy(line ->
            assertThat(line)
                .endsWith("conversation not opened for memory-lab/keeper: ConnectException"));
  }

  @Test
  void givenAnExchange_whenItRan_thenThePersonsTokenWentToTheOpenAlone(CapturedOutput output) {
    // Arrange
    model.answer("Three months.");

    // Act
    frames(chat(port, KEEPER, eric, "What is my notice period?", "conversation-0008"));

    // Assert: the open carried both tokens, the append the ingest token alone
    List<ConversationBackendStub.Request> requests = BACKEND.requests();
    assertThat(requests)
        .extracting(ConversationBackendStub.Request::path)
        .containsExactly("/v1/conversations/open", "/v1/conversations/exchanges");
    assertThat(requests.getFirst().headers())
        .containsEntry("aisolate-user-token", eric)
        .containsEntry("authorization", "Bearer " + INGEST_TOKEN);
    assertThat(requests.getLast().headers())
        .containsEntry("authorization", "Bearer " + INGEST_TOKEN)
        .doesNotContainKey("aisolate-user-token");
    assertThat(requests.getLast().body()).doesNotContain(eric);
    // The audit trail carries the question and the conversation by design; the pod's log neither.
    String log = output.getOut();
    for (String line : audit.lines()) {
      log = log.replace(line, "");
    }
    assertThat(log)
        .contains("conversation_opened airlock=memory-lab/keeper questions=0")
        .doesNotContain(eric)
        .doesNotContain(INGEST_TOKEN)
        .doesNotContain("conversation-0008")
        .doesNotContain("What is my notice period?");
  }

  private static String sha256(byte[] bytes) {
    try {
      return "sha256:"
          + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Path writeRelease() {
    try {
      Path root =
          Files.createTempDirectory(Files.createDirectories(Path.of("build")), "memory-lab-");
      Path documents = Files.createDirectories(root.resolve("documents"));
      Path plugins = Files.createDirectories(root.resolve("plugins"));
      Files.write(plugins.resolve("memory-lab.jar"), JAR);
      Files.writeString(root.resolve("ingest-token"), INGEST_TOKEN + "\n");
      Files.writeString(
          documents.resolve("space.yaml"),
          """
          apiVersion: aisolate.dev/v1
          kind: Space
          metadata: {name: memory-lab}
          spec:
            displayName: Memory lab
            access: {roles: [employee]}
            llms: [{id: scripted, provider: ollama, url: http://host.minikube.internal:11434, model: scripted}]
          """);
      Files.writeString(
          documents.resolve("airlocks.yaml"),
          String.join(
              "---\n",
              airlock(KEEPER, "Keeper", "conversations: {keep: true}"),
              airlock(FORGETTER, "Forgetter", ""),
              draft(KEEPER, DRAFT, "eric@example.com")));
      return root;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** One airlock and its v1, which recalls the conversation before the model. */
  private static String airlock(String name, String displayName, String conversations) {
    return """
    apiVersion: aisolate.dev/v1
    kind: Airlock
    metadata: {name: %s}
    spec:
      space: memory-lab
      displayName: %s
      access: {roles: [employee], callers: [acme-chat]}
      %s
    ---
    apiVersion: aisolate.dev/v1
    kind: AirlockVersion
    metadata: {name: %s-v1}
    spec:
      airlock: %s
      version: v1
      preLLM:
        conversationMemory:
          handlers: [ConversationRecall]
      llm: scripted
      prompt: You are the memory lab's assistant.
      tools: []
      jar: {digest: "%s", tools: []}
    """
        .formatted(name, displayName, conversations, name, name, sha256(JAR));
  }

  /** A draft of the airlock that recalls as its v1 does and answers its testers alone. */
  private static String draft(String name, String version, String tester) {
    return """
    apiVersion: aisolate.dev/v1
    kind: AirlockVersion
    metadata: {name: %s-%s}
    spec:
      airlock: %s
      version: %s
      preLLM:
        conversationMemory:
          handlers: [ConversationRecall]
      llm: scripted
      prompt: You are the memory lab's assistant.
      tools: []
      jar: {digest: "%s", tools: []}
      draft: {testers: [%s]}
    """
        .formatted(name, version, name, version, sha256(JAR), tester);
  }

  private static HttpResponse<String> chat(
      int port, String airlock, String bearer, String message, String conversation) {
    return chat(port, airlock, bearer, "text/event-stream", message, conversation);
  }

  private static HttpResponse<String> chat(
      int port, String airlock, String bearer, String accept, String message, String conversation) {
    return chat(port, airlock, "v1", bearer, accept, message, conversation);
  }

  private static HttpResponse<String> chat(
      int port,
      String airlock,
      String version,
      String bearer,
      String accept,
      String message,
      String conversation) {
    return chat(
        port,
        airlock,
        version,
        bearer,
        accept,
        message,
        conversation,
        HttpResponse.BodyHandlers.ofString());
  }

  private static <T> HttpResponse<T> chat(
      int port,
      String airlock,
      String version,
      String bearer,
      String accept,
      String message,
      String conversation,
      HttpResponse.BodyHandler<T> answer) {
    String body =
        JSON.writeValueAsString(
            conversation == null
                ? Map.of("message", message)
                : Map.of("message", message, "conversation", conversation));
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:"
                        + port
                        + "/v1/spaces/memory-lab/airlocks/"
                        + airlock
                        + "/versions/"
                        + version
                        + "/chat"))
            .header("Content-Type", "application/json")
            .header("Accept", accept)
            .POST(HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build(), answer);
  }

  /** The {@code data:} lines of an SSE body, in order. */
  private static List<String> frames(HttpResponse<String> response) {
    assertThat(response.statusCode()).as("body: %s", response.body()).isEqualTo(200);
    return Arrays.stream(response.body().split("\n"))
        .filter(line -> line.startsWith("data:"))
        .map(line -> line.substring(5).strip())
        .toList();
  }
}
