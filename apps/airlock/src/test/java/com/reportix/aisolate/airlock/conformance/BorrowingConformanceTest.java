package com.reportix.aisolate.airlock.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.HandlerCatalog;
import com.reportix.aisolate.airlock.domain.connector.ConnectorResults;
import com.reportix.aisolate.airlock.infrastructure.lending.HttpLenders;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.CappedLenders;
import com.reportix.aisolate.airlock.support.CaseCatalog;
import com.reportix.aisolate.airlock.support.ConformanceAsserts;
import com.reportix.aisolate.airlock.support.ConformanceIssuer;
import com.reportix.aisolate.airlock.support.FakeHandlerCatalog;
import com.reportix.aisolate.airlock.support.LendingEntryStub;
import com.reportix.aisolate.airlock.support.McpServerStub;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.sdk.Passage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code conformance/cases/lending/borrowing.json}: what a version's airlock does with the tools
 * other airlocks lend it, as a person asking its chat meets it. Each case starts a pod of its own,
 * as the controller renders one: the case's version, a stub of its MCP server, its borrowed.json in
 * a lending directory of its own, the pod's own lending client, whose HTTP client has a stub of the
 * lending entries as its proxy, so each request leaves as it leaves a pod, and the scripted model.
 * The person asks the chat endpoint, and the runner compares what the model was offered and told,
 * what each lending entry received, the stream and the audit line with what the case pins. Shared
 * with the Python airlock, but for what this runner alone holds: that each connector's answer the
 * file gives is the one its tool server's result comes to, and that nothing the case names absent
 * is in what the pod printed.
 */
@ExtendWith(OutputCaptureExtension.class)
class BorrowingConformanceTest {

  private static final JsonMapper JSON = ConformanceAsserts.JSON;

  private static final JsonNode FILE = read("lending", "borrowing.json");

  /**
   * {@code ConnectorResults}' own reader settings, and its client's: decimals as written, so {@code
   * 78000.00} stays {@code 78000.00} and a connector's text compares byte for byte.
   */
  private static final JsonMapper AS_WRITTEN =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  /** The sentence that asks the model to answer from the evidence, as both airlocks send it. */
  private static final String ANSWER_NOW =
      read("prompts", "airlock.json").path("ANSWER_NOW").asString();

  /** The issuer's keys, served once for every pod this class starts. */
  private static final ConformanceIssuer ISSUER = ConformanceIssuer.start();

  private static final McpServerStub TOOL_SERVER =
      McpServerStub.start(FILE.path("tool_server").path("tools"), JSON);

  /** The runner's own client of the pods it starts. */
  private static final HttpClient PERSON = HttpClient.newHttpClient();

  /**
   * The headers an HTTP client adds to any request it sends, its own framing, which no case names:
   * the JDK's client sends the first three, an httpx client all five.
   */
  private static final Set<String> FRAMING =
      Set.of("host", "content-length", "user-agent", "connection", "accept-encoding");

  private static final Pattern TRACEPARENT =
      Pattern.compile("00-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}");

  /** What the pod about to start is made of: set before it starts, read by its beans as it does. */
  private static final AtomicReference<Starting> STARTING = new AtomicReference<>();

  /**
   * @param lendingClient the pod's lending client's HTTP client, whose proxy is the stub
   * @param mostPerCall the longest the runner lets a borrowed call take; null: as long as the
   *     exchange gives it
   * @param passage what the version's context-preparation handler adds; missing: no handler
   */
  private record Starting(
      AirlockDefinition version,
      HttpClient lendingClient,
      Path lendingDir,
      Duration mostPerCall,
      JsonNode passage) {}

  /** The pod's model, version, lending client and handlers; its MCP server is the stub. */
  @TestConfiguration
  static class Stubs {
    @Bean
    @Primary
    ScriptedChatModel scriptedChatModel() {
      return new ScriptedChatModel();
    }

    @Bean
    @Primary
    AirlockCatalog servedCase() {
      AirlockDefinition version = STARTING.get().version();
      CaseCatalog served = new CaseCatalog(version.revision());
      served.serve(version);
      return served;
    }

    /** The pod's own client of the lending entries, which the case's call timeout caps. */
    @Bean
    @Primary
    CappedLenders caseLenders(JsonMapper jsonMapper) {
      Starting starting = STARTING.get();
      return new CappedLenders(
          new HttpLenders(starting.lendingClient(), jsonMapper, starting.lendingDir().toString()),
          starting.mostPerCall());
    }

    @Bean
    @Primary
    HandlerCatalog caseHandlers() {
      FakeHandlerCatalog handlers = new FakeHandlerCatalog();
      JsonNode passage = STARTING.get().passage();
      if (!passage.isMissingNode()) {
        handlers.contextPreparation(
            "Handbook",
            1,
            (exchange, aisolate) ->
                exchange.addEvidence(
                    passage.path("source").asString(),
                    List.of(
                        new Passage(
                            passage.path("title").asString(),
                            passage.path("section").asString(),
                            passage.path("body").asString()))));
      }
      return handlers;
    }
  }

  /** Attached once the pod has started, which sets logging up afresh. */
  private final AuditCapture audit = new AuditCapture();

  /** The pod's lending directory, as the controller mounts it. */
  @TempDir Path lending;

  static Stream<Arguments> cases() {
    return FILE.path("cases").valueStream().map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenACase_whenThePersonAsks_thenThePodBorrowsOffersAndRecordsAsPinned(
      JsonNode c, CapturedOutput output) throws IOException {
    // Arrange
    String id = c.path("id").asString();
    JsonNode expect = c.path("expect");
    lend(c.has("borrowed") ? c.path("borrowed") : FILE.path("borrowed"));
    TOOL_SERVER.serve(
        McpServerStub.answers(FILE, c),
        0,
        Duration.ofMillis(c.path("tool_server_lists_after_ms").asLong(0)));
    LendingEntryStub entries = entries(c);
    HttpClient lendingClient =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .proxy(entries.proxy())
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    STARTING.set(
        new Starting(
            version(c),
            lendingClient,
            lending,
            c.has("call_timeout_ms") ? Duration.ofMillis(c.path("call_timeout_ms").asLong()) : null,
            c.path("passage")));
    try (ConfigurableApplicationContext pod = start(c)) {
      int port = pod.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
      ScriptedChatModel model = pod.getBean(ScriptedChatModel.class);
      AtomicLong firstAsked = new AtomicLong();
      int replies = script(model, c.path("model"), firstAsked);
      String bearer =
          ISSUER.bearer(
              c.has("claims") ? c.path("claims") : FILE.path("person"), FILE.path("token"));
      audit.attach();
      try {
        // Act
        List<Asked> asked = new ArrayList<>();
        for (int exchange = 0; exchange < c.path("exchanges").asInt(1); exchange++) {
          if (exchange > 0 && c.has("borrowed_between")) {
            lend(c.path("borrowed_between"));
          }
          int promptsBefore = model.prompts().size();
          long sent = System.nanoTime();
          HttpResponse<String> response =
              c.has("door")
                  ? post(
                      port, door(), "application/json, text/event-stream", c.path("door"), bearer)
                  : post(port, chat(), "text/event-stream", question(c), bearer);
          asked.add(new Asked(response, promptsBefore, model.prompts().size(), sent));
        }

        // Assert: the model was asked once per scripted reply, and never more
        assertThat(model.prompts()).as(id + ": the model's replies, each asked").hasSize(replies);
        List<String> lines = audit.lines();
        if (expect.has("line") && expect.path("line").isNull()) {
          assertThat(lines).as(id + ": no line").isEmpty();
        } else if (expect.has("line")) {
          assertThat(lines).as(id + ": one line per exchange").hasSize(asked.size());
        }
        Asked last = asked.getLast();
        JsonNode lastLine = lines.isEmpty() ? null : JSON.readTree(lines.getLast());
        if (expect.has("first")) {
          assertExchange(
              id + " first exchange",
              expect.path("first"),
              asked.getFirst(),
              JSON.readTree(lines.getFirst()),
              model,
              firstAsked);
        }
        assertExchange(id, expect, last, lastLine, model, firstAsked);
        if (expect.has("requests")) {
          assertRequests(
              id,
              entries,
              expect.path("requests"),
              bearer,
              lastLine == null ? "" : traceId(lastLine));
        }
        if (expect.has("borrowed_reads")) {
          assertThat(pod.getBean(CappedLenders.class).reads())
              .as(id + ": borrowed.json read")
              .isEqualTo(expect.path("borrowed_reads").asInt());
        }
        if (expect.has("document")) {
          // The same question once more, its answer as one document: nothing of the first exchange
          // is kept, so the second is answered alike
          queue(model, c.path("model"));
          int promptsBefore = model.prompts().size();
          HttpResponse<String> answered =
              post(port, chat(), "application/json", question(c), bearer);
          assertThat(model.prompts().size() - promptsBefore)
              .as(id + ": the model's replies, each asked again")
              .isEqualTo(replies);
          assertDocument(id, answered, expect.path("document"));
        }
        assertAbsent(id, expect.path("absent"), asked, lines, output);
      } finally {
        audit.detach();
      }
    } finally {
      // The stub first: it releases every request it holds silent, which the client then need not
      // wait for
      entries.close();
      lendingClient.shutdownNow();
    }
  }

  static Stream<Arguments> connectorAnswers() {
    // Every answer of a lender in the file or a case that holds server_result: the shared one, and
    // each case's. Read as the connector reads, so its decimals are the ones it wrote
    JsonNode file = AS_WRITTEN.readTree(path("lending", "borrowing.json").toFile());
    List<Arguments> answers = new ArrayList<>();
    addConnectorAnswers("lenders", file.path("lenders"), answers);
    file.path("cases")
        .forEach(c -> addConnectorAnswers(c.path("id").asString(), c.path("lenders"), answers));
    return answers.stream();
  }

  /** Each call's answer that holds server_result, named by where it is and the call it answers. */
  private static void addConnectorAnswers(String where, JsonNode lenders, List<Arguments> answers) {
    lenders
        .properties()
        .forEach(lender ->
            lender
                .getValue()
                .path("calls")
                .properties()
                .forEach(call -> {
                  if (call.getValue().has("server_result")) {
                    String named = where + ": " + lender.getKey() + "/" + call.getKey();
                    // The tool as its connector names it, and the tool server by the connector's
                    // name, which this file gives both: the result's entity and data_source
                    answers.add(
                        arguments(
                            named(named, named), call.getKey(), lender.getKey(), call.getValue()));
                  }
                }));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("connectorAnswers")
  void givenAConnectorsAnswerInTheCases_whenItsServersResultIsConverted_thenItIsThatAnswer(
      String where, String tool, String toolServer, JsonNode answer) {
    // Arrange: the server's result, its numbers as written, as the connector's client reads it
    JsonNode server = numbersAsWritten(answer.path("server_result"));

    // Act
    ConnectorResults.Converted converted = ConnectorResults.convert(tool, toolServer, server);

    // Assert: the text and the structured content the case answers are the connector's own
    String text =
        switch (converted) {
          case ConnectorResults.Rows rows -> rows.text();
          case ConnectorResults.Passages passages -> passages.text();
          case ConnectorResults.Failed failed ->
              throw new AssertionError(where + " is no connector's answer");
        };
    assertThat(text)
        .as(where + ": the text")
        .isEqualTo(answer.path("result").path("content").get(0).path("text").asString());
    assertThat(numbersAsWritten(answer.path("result").path("structuredContent")))
        .as(where + ": the structured content")
        .isEqualTo(AS_WRITTEN.readTree(text));
  }

  /** A tree as {@link #AS_WRITTEN} reads it: a tree read otherwise is read again. */
  private static JsonNode numbersAsWritten(JsonNode tree) {
    return AS_WRITTEN.readTree(AS_WRITTEN.writeValueAsString(tree));
  }

  /**
   * Each text the case names absent is in no event of any exchange, no line and nothing the pod
   * printed: a lender's text the pod refused goes nowhere. Each is looked for as sent, so a text
   * that JSON escapes would be found nowhere whatever the pod did.
   */
  private static void assertAbsent(
      String step, JsonNode absent, List<Asked> asked, List<String> lines, CapturedOutput output) {
    if (absent.isMissingNode()) {
      return;
    }
    // A case that names its texts otherwise checks nothing: refused, not skipped
    assertThat(absent.isArray() && !absent.isEmpty())
        .as("%s: absent is an array of texts, %s", step, absent)
        .isTrue();
    // The output holds what the pod printed, its lines among them, so an absence there is one
    assertThat(lines).as("%s: a line, which the pod prints", step).isNotEmpty();
    lines.forEach(
        line -> assertThat(output.getAll()).as("%s: the line printed", step).contains(line));
    for (JsonNode text : absent) {
      assertThat(text.isString()).as("%s: absent holds texts, %s", step, text).isTrue();
      String marker = text.asString();
      // The events and the lines are JSON: a text JSON escapes would be in neither as written
      assertThat(JSON.writeValueAsString(marker))
          .as("%s: %s is written as it is in JSON", step, marker)
          .isEqualTo('"' + marker + '"');
      assertThat(asked)
          .as("%s: %s in an event", step, marker)
          .noneMatch(exchange -> exchange.response().body().contains(marker));
      assertThat(lines)
          .as("%s: %s on a line", step, marker)
          .noneMatch(line -> line.contains(marker));
      assertThat(output.getAll()).as("%s: %s printed", step, marker).doesNotContain(marker);
    }
  }

  /** One question asked, or one request at the door: its answer and the model's prompts it took. */
  private record Asked(HttpResponse<String> response, int promptsFrom, int promptsTo, long sent) {}

  /** What one exchange pins: the answer, the stream, the model's prompts and the line. */
  private static void assertExchange(
      String step,
      JsonNode expect,
      Asked asked,
      JsonNode line,
      ScriptedChatModel model,
      AtomicLong firstAsked) {
    HttpResponse<String> response = asked.response();
    assertThat(response.statusCode())
        .as("%s: status, %s", step, response.body())
        .isEqualTo(expect.path("status").asInt(200));
    List<Prompt> prompts = model.prompts().subList(asked.promptsFrom(), asked.promptsTo());
    List<JsonNode> events = events(response);
    assertEventKeys(step, events);
    if (expect.has("events")) {
      assertEvents(step, events, expect.path("events"));
    }
    if (expect.has("answer")) {
      assertThat(events)
          .as(step + ": the done event")
          .filteredOn(event -> "done".equals(event.path("type").asString()))
          .singleElement()
          .satisfies(done ->
              assertThat(done.path("answer").asString())
                  .as(step + ": answer")
                  .isEqualTo(expect.path("answer").asString()));
    }
    if (expect.has("offered")) {
      assertThat(offered(prompts.getFirst()))
          .as(step + ": offered")
          .extracting(ToolDefinition::name)
          .containsExactlyElementsOf(CaseCatalog.strings(expect.path("offered")));
    }
    if (expect.has("described")) {
      assertDescribed(step, offered(prompts.getFirst()), expect.path("described"));
    }
    if (expect.has("told")) {
      assertTold(step, told(prompts), expect.path("told"));
    }
    if (expect.path("asked_to_answer").asBoolean()) {
      Prompt lastPrompt = prompts.getLast();
      assertThat(offered(lastPrompt)).as(step + ": no tool to call").isEmpty();
      assertThat(lastPrompt.getUserMessage().getText())
          .as(step + ": asked to answer from the evidence")
          .startsWith(ANSWER_NOW);
    }
    if (expect.has("opened_within_ms")) {
      assertThat(firstAsked.get()).as(step + ": the model asked").isPositive();
      assertThat(Duration.ofNanos(firstAsked.get() - asked.sent()))
          .as(step + ": from the question to the model")
          .isLessThan(Duration.ofMillis(expect.path("opened_within_ms").asLong()));
    }
    if (expect.has("door_tools")) {
      List<String> names = new ArrayList<>();
      JSON.readTree(response.body())
          .path("result")
          .path("tools")
          .forEach(tool -> names.add(tool.path("name").asString()));
      assertThat(names)
          .as(step + ": the door's tools")
          .containsExactlyElementsOf(CaseCatalog.strings(expect.path("door_tools")));
    }
    if (expect.has("line") && !expect.path("line").isNull()) {
      assertLine(step, line, expect.path("line"));
    }
  }

  /**
   * The answer document, every member compared as a value in wire order but {@code trace_id}, which
   * it must hold.
   */
  private static void assertDocument(
      String step, HttpResponse<String> answered, JsonNode expected) {
    assertThat(answered.statusCode())
        .as("%s: the document's status, %s", step, answered.body())
        .isEqualTo(200);
    ObjectNode document = (ObjectNode) JSON.readTree(answered.body());
    assertThat(document.has("trace_id")).as(step + ": the document's trace_id").isTrue();
    document.remove("trace_id");
    ConformanceAsserts.assertSame(step + ": the document", document, expected, true);
  }

  /** Each event holds the keys a browser is sent for its type, and no other. */
  private static void assertEventKeys(String step, List<JsonNode> events) {
    for (JsonNode event : events) {
      String type = event.path("type").asString();
      assertThat(event.propertyNames())
          .as("%s: the keys of a %s event, %s", step, type, event)
          .containsExactlyInAnyOrderElementsOf(
              CaseCatalog.strings(FILE.path("event_keys").path(type)));
    }
  }

  /** The stream's events in order, each by its type and the fields the case gives, as values. */
  private static void assertEvents(String step, List<JsonNode> events, JsonNode expected) {
    assertThat(events.stream().map(event -> event.path("type").asString()))
        .as(step + ": the events, %s", events)
        .containsExactlyElementsOf(
            expected.valueStream().map(event -> event.path("type").asString()).toList());
    for (int at = 0; at < expected.size(); at++) {
      JsonNode event = events.get(at);
      String where = step + ": event " + at;
      expected
          .get(at)
          .properties()
          .forEach(field ->
              ConformanceAsserts.assertSame(
                  where + " " + field.getKey(),
                  event.get(field.getKey()),
                  field.getValue(),
                  false));
    }
  }

  /** What the model was offered under a name: its description and, when given, its schema. */
  private static void assertDescribed(
      String step, List<ToolDefinition> offered, JsonNode described) {
    described
        .properties()
        .forEach(tool -> {
          ToolDefinition definition =
              offered.stream()
                  .filter(candidate -> candidate.name().equals(tool.getKey()))
                  .findFirst()
                  .orElseThrow(() -> new AssertionError(step + ": not offered: " + tool.getKey()));
          assertThat(definition.description())
              .as(step + ": description of " + tool.getKey())
              .isEqualTo(tool.getValue().path("description").asString());
          if (tool.getValue().has("inputSchema")) {
            ConformanceAsserts.assertSame(
                step + ": schema of " + tool.getKey(),
                JSON.readTree(definition.inputSchema()),
                tool.getValue().path("inputSchema"),
                false);
          }
        });
  }

  /** Each call's result as the model read it: exact, by its start, or not compared (null). */
  private static void assertTold(String step, List<String> told, JsonNode expected) {
    assertThat(told).as(step + ": the results the model read").hasSize(expected.size());
    for (int at = 0; at < expected.size(); at++) {
      JsonNode wanted = expected.get(at);
      String result = told.get(at);
      if (wanted.isString()) {
        assertThat(result).as(step + ": result " + at).isEqualTo(wanted.asString());
      } else if (wanted.has("starts_with")) {
        assertThat(result)
            .as(step + ": result " + at)
            .startsWith(wanted.path("starts_with").asString());
      }
    }
  }

  /**
   * The line's fields the case gives, as values in wire order; {@code unavailable}, which a line
   * holds only when something was, is absent when the case gives none.
   */
  private static void assertLine(String step, JsonNode line, JsonNode expected) {
    assertThat(line).as(step + ": the line").isNotNull();
    expected
        .properties()
        .forEach(field ->
            ConformanceAsserts.assertSame(
                step + ": line " + field.getKey(),
                line.get(field.getKey()),
                field.getValue(),
                true));
    if (!expected.has("unavailable")) {
      assertThat(line.has("unavailable"))
          .as(step + ": the line names nothing unavailable")
          .isFalse();
    }
  }

  /**
   * Every request each lending entry received, in order, as the case gives it; none at an airlock
   * it does not name, and none anywhere else. A {@code <traceparent>} is of the exchange's trace,
   * the line's: the lists all sent under one span, each call under one of its own.
   */
  private static void assertRequests(
      String step, LendingEntryStub entries, JsonNode expected, String bearer, String traceId) {
    assertThat(entries.received())
        .as(step + ": a request to a host no lending is at")
        .allSatisfy(request -> assertThat(request.lendingAirlock()).isNotNull());
    List<String> listed = new ArrayList<>();
    List<String> called = new ArrayList<>();
    for (String airlock : FILE.path("lenders").propertyNames()) {
      List<LendingEntryStub.Received> received = entries.received(airlock);
      JsonNode wanted = expected.path(airlock);
      String where = step + ": " + airlock;
      assertThat(received.stream().map(LendingEntryStub.Received::method))
          .as(where + " received")
          .containsExactlyElementsOf(
              wanted.valueStream().map(request -> request.path("method").asString()).toList());
      for (int at = 0; at < wanted.size(); at++) {
        JsonNode request = wanted.get(at);
        LendingEntryStub.Received actual = received.get(at);
        String which = where + " request " + at;
        if (request.has("url")) {
          assertThat(actual.uri().toString())
              .as(which + ": url")
              .isEqualTo(request.path("url").asString());
        }
        if (request.has("body")) {
          assertThat(actual.body()).as(which + ": body").isEqualTo(request.path("body").asString());
        }
        if (request.has("headers")) {
          String traceparent =
              assertHeaders(which, actual, request.path("headers"), bearer, secretOf(airlock));
          if (traceparent != null) {
            assertThat(traceIdOf(which, traceparent)).as(which + ": its trace").isEqualTo(traceId);
            ("tools/list".equals(actual.method()) ? listed : called).add(traceparent);
          }
        }
      }
    }
    assertThat(listed.stream().distinct()).as(step + ": the lists' one span").hasSizeLessThan(2);
    assertThat(called)
        .as(step + ": each call's own span")
        .noneMatch(traceparent -> listed.contains(traceparent));
  }

  /**
   * The headers the case gives, each with its one value, and no other but the HTTP client's
   * framing.
   *
   * @return the {@code <traceparent>} sent; null when the case pins none
   */
  private static String assertHeaders(
      String step,
      LendingEntryStub.Received actual,
      JsonNode headers,
      String bearer,
      String secret) {
    String traceparent = null;
    for (Map.Entry<String, JsonNode> header : headers.properties()) {
      List<String> values = actual.headers().getOrDefault(header.getKey(), List.of());
      String wanted = header.getValue().asString();
      if ("<traceparent>".equals(wanted)) {
        assertThat(values).as(step + ": " + header.getKey()).hasSize(1);
        traceparent = values.getFirst();
        continue;
      }
      assertThat(values)
          .as(step + ": " + header.getKey())
          .containsExactly(wanted.replace("<token>", bearer).replace("<secret>", secret));
    }
    List<String> named = new ArrayList<>(FRAMING);
    headers.propertyNames().forEach(name -> named.add(name.toLowerCase(Locale.ROOT)));
    assertThat(actual.headers().keySet().stream().map(name -> name.toLowerCase(Locale.ROOT)))
        .as(step + ": no other header")
        .allMatch(named::contains);
    return traceparent;
  }

  private static String traceIdOf(String step, String traceparent) {
    Matcher matcher = TRACEPARENT.matcher(traceparent);
    assertThat(matcher.matches()).as(step + ": a W3C traceparent, " + traceparent).isTrue();
    return matcher.group(1);
  }

  private static String traceId(JsonNode line) {
    return line.path("trace_id").asString();
  }

  /** The lending's secret, as the file's borrowed.json holds it. */
  private static String secretOf(String airlock) {
    for (JsonNode lending : JSON.readTree(FILE.path("borrowed").asString()).path("from")) {
      if (lending.path("airlock").asString().equals(airlock)) {
        return lending.path("secret").asString();
      }
    }
    throw new IllegalArgumentException("no lending of " + airlock);
  }

  /** The tools a prompt offers the model, in order; none for a prompt sent without tools. */
  private static List<ToolDefinition> offered(Prompt prompt) {
    return prompt.getOptions() instanceof ToolCallingChatOptions options
            && options.getToolCallbacks() != null
        ? options.getToolCallbacks().stream().map(ToolCallback::getToolDefinition).toList()
        : List.of();
  }

  /** Each tool result the model was given, in order, once each though later prompts repeat it. */
  private static List<String> told(List<Prompt> prompts) {
    Map<String, String> results = new LinkedHashMap<>();
    for (Prompt prompt : prompts) {
      for (Message message : prompt.getInstructions()) {
        if (message instanceof ToolResponseMessage tools) {
          tools
              .getResponses()
              .forEach(response -> results.putIfAbsent(response.id(), response.responseData()));
        }
      }
    }
    return List.copyOf(results.values());
  }

  /** The events of a stream, in order; none for an answer that is no stream. */
  private static List<JsonNode> events(HttpResponse<String> response) {
    if (!response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream")) {
      return List.of();
    }
    return response
        .body()
        .lines()
        .filter(line -> line.startsWith("data:"))
        .map(line -> JSON.readTree(line.substring("data:".length())))
        .toList();
  }

  /**
   * The model's replies in order, each after the time the case gives it; the first call's instant
   * noted.
   *
   * @return how many replies there are
   */
  private static int script(ScriptedChatModel model, JsonNode replies, AtomicLong firstAsked) {
    List<Long> delays = new ArrayList<>();
    replies.forEach(reply -> delays.add(reply.path("after_ms").asLong(0)));
    queue(model, replies);
    model.onCall(() -> {
      firstAsked.compareAndSet(0, System.nanoTime());
      int at = model.prompts().size() - 1;
      if (at < delays.size()) {
        sleep(delays.get(at));
      }
    });
    return delays.size();
  }

  /** The model's replies, queued after any it has yet to give. */
  private static void queue(ScriptedChatModel model, JsonNode replies) {
    for (JsonNode reply : replies) {
      if (reply.has("tool_call")) {
        JsonNode call = reply.path("tool_call");
        model.toolCall(
            call.path("name").asString(), JSON.writeValueAsString(call.path("arguments")));
      } else {
        model.answer(reply.path("answer").asString());
      }
    }
  }

  /**
   * A stub of each lending entry the file's borrowed.json names, at its address: its list and each
   * of its tools answered as the file's {@code lenders} say, the case's laid over them.
   */
  private static LendingEntryStub entries(JsonNode c) {
    LendingEntryStub entries = LendingEntryStub.start();
    for (JsonNode lending : JSON.readTree(FILE.path("borrowed").asString()).path("from")) {
      String airlock = lending.path("airlock").asString();
      entries.lender(lending.path("space").asString(), airlock, lending.path("version").asString());
      JsonNode shared = FILE.path("lenders").path(airlock);
      JsonNode laid = c.path("lenders").path(airlock);
      entries.list(airlock, answer(laid.has("list") ? laid.path("list") : shared.path("list")));
      Map<String, JsonNode> calls = new LinkedHashMap<>();
      shared.path("calls").properties().forEach(call -> calls.put(call.getKey(), call.getValue()));
      laid.path("calls").properties().forEach(call -> calls.put(call.getKey(), call.getValue()));
      calls.forEach((tool, answer) -> entries.call(airlock, tool, answer(answer)));
    }
    return entries;
  }

  /** A lending airlock's answer as the file writes it. */
  private static LendingEntryStub.Answer answer(JsonNode answer) {
    if (answer.has("result")) {
      return LendingEntryStub.Answer.result(JSON.writeValueAsString(answer.path("result")));
    }
    if (answer.has("error")) {
      return LendingEntryStub.Answer.error(
          answer.path("error").path("code").asInt(),
          answer.path("error").path("message").asString());
    }
    if (answer.path("silent").asBoolean()) {
      return LendingEntryStub.Answer.silence();
    }
    if (answer.has("body")) {
      return LendingEntryStub.Answer.body(
          answer.path("status").asInt(),
          answer.path("content_type").asString(),
          answer.path("body").asString());
    }
    return LendingEntryStub.Answer.status(answer.path("status").asInt());
  }

  /**
   * The file's version, with the case's testers (a draft) or tools in the place of its own: the
   * names that hold a slash borrowed, the others its own, as {@code AirlockDefinition.from} maps
   * them.
   */
  private static AirlockDefinition version(JsonNode c) {
    JsonNode version = FILE.path("version");
    List<String> tools =
        CaseCatalog.strings(c.has("tools") ? c.path("tools") : version.path("tools"));
    return new AirlockDefinition(
        version.path("airlock").asString(),
        version.path("version").asString(),
        "",
        version.path("revision").asString(),
        version.path("space").asString(),
        version.path("airlock").asString(),
        new AirlockDocument.Access(
            CaseCatalog.strings(version.path("roles")),
            CaseCatalog.strings(version.path("callers")),
            List.of(),
            CaseCatalog.strings(version.path("toolCallers"))),
        // The provider of the catalog's main LLM, which the scripted model answers for
        "ollama",
        tools.stream().filter(name -> !BorrowedTool.isBorrowed(name)).toList(),
        tools.stream().map(BorrowedTool::parse).filter(Objects::nonNull).toList(),
        List.of(),
        "",
        TestAirlocks.NO_HANDLERS,
        false,
        c.has("testers") ? CaseCatalog.strings(c.path("testers")) : null,
        null);
  }

  /** A pod of the case's settings, on ports of its own. */
  private ConfigurableApplicationContext start(JsonNode c) {
    JsonNode token = FILE.path("token");
    List<String> settings =
        new ArrayList<>(
            List.of(
                "spring.security.oauth2.resourceserver.jwt.issuer-uri="
                    + token.path("issuer").asString(),
                "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=" + ISSUER.jwksUrl(),
                "spring.security.oauth2.resourceserver.jwt.audiences="
                    + token.path("audience").asString(),
                // Documents the start reads; the case's version replaces them (Stubs)
                "aisolate.config.dir="
                    + Path.of("src/test/resources/documents-security").toAbsolutePath(),
                "aisolate.tool-server.url=" + TOOL_SERVER.url(),
                "aisolate.lending.dir=" + lending,
                "aisolate.lending.port=0"));
    if (c.has("max_duration_ms")) {
      settings.add("aisolate.exchange.max-duration=" + c.path("max_duration_ms").asLong() + "ms");
    }
    settings.addAll(AirlockTestConfig.LLMS);
    return new SpringApplicationBuilder(AirlockApplication.class, Stubs.class)
        .initializers(context -> TestPropertyValues.of(settings).applyTo(context))
        .properties("server.port=0", "management.server.port=0")
        .run();
  }

  /** The text as the directory's borrowed.json, or none for null, as the kubelet mounts it. */
  private void lend(JsonNode text) throws IOException {
    Path file = lending.resolve(Borrowed.FILE);
    if (text.isNull()) {
      Files.deleteIfExists(file);
    } else {
      Files.writeString(file, text.asString());
    }
  }

  private static JsonNode question(JsonNode c) {
    Map<String, String> question =
        Map.of(
            "message",
            c.has("question") ? c.path("question").asString() : FILE.path("question").asString());
    return JSON.valueToTree(question);
  }

  private static HttpResponse<String> post(
      int port, String path, String accept, JsonNode body, String bearer) {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .header("Accept", accept)
            .header("Authorization", "Bearer " + bearer)
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    body.isString() ? body.asString() : JSON.writeValueAsString(body)))
            .build();
    try {
      return PERSON.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static String chat() {
    return versionPath() + "/chat";
  }

  private static String door() {
    return versionPath() + "/mcp";
  }

  private static String versionPath() {
    JsonNode version = FILE.path("version");
    return "/v1/spaces/"
        + version.path("space").asString()
        + "/airlocks/"
        + version.path("airlock").asString()
        + "/versions/"
        + version.path("version").asString();
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static JsonNode read(String directory, String file) {
    return JSON.readTree(path(directory, file).toFile());
  }

  private static Path path(String directory, String file) {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return Path.of(cases, directory, file);
  }
}
