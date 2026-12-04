package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.ChatEvent;
import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.airlock.infrastructure.conversation.BackendConversations;
import com.reportix.aisolate.airlock.infrastructure.conversation.ConversationsFactory;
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
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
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
              public void record(Instant at, String traceId, String question) {}
            };
          }
        };
      }
    }

    // This context's own, not the enclosing class's
    @LocalServerPort int brokenPort;
    @Autowired ScriptedChatModel brokenModel;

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
              airlock(FORGETTER, "Forgetter", "")));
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

  private static HttpResponse<String> chat(
      int port, String airlock, String bearer, String message, String conversation) {
    return chat(port, airlock, bearer, "text/event-stream", message, conversation);
  }

  private static HttpResponse<String> chat(
      int port, String airlock, String bearer, String accept, String message, String conversation) {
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
                        + "/versions/v1/chat"))
            .header("Content-Type", "application/json")
            .header("Accept", accept)
            .POST(HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build());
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
