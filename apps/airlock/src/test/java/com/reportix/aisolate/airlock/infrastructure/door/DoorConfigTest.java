package com.reportix.aisolate.airlock.infrastructure.door;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.airlock.domain.door.DoorCaller;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationLoader;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Which of a version's tools its door serves: those its MCP server lists, named as MCP allows; what
 * a listing that fails tells; and the request the SDK is handed, built from the door's reading.
 */
@ExtendWith(OutputCaptureExtension.class)
class DoorConfigTest {

  /** What a failure's message may quote: the person's token. */
  private static final String TOKEN_IN_THE_FAILURE = "eyJhbGciOiJSUzI1NiJ9.a-persons-token";

  /** Leaves a null out, as the SDK's mapper writes a request. */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .changeDefaultPropertyInclusion(
              include -> include.withValueInclusion(JsonInclude.Include.NON_NULL))
          .build();

  @Test
  void givenAVersionToolWhoseNameIsOutsideTheGrammar_whenTheDoorAddsItsTools_thenItIsLeftOut(
      CapturedOutput log) {
    // Arrange: the version and its MCP server both list it, so the grammar alone keeps it out; a
    // call naming it is refused as no request, so a door that listed it would offer what it
    // refuses.
    // Its name holds a newline and what would read as an audit line after it
    String outside = "read records\n{\"event\":\"refusal\"}";
    FakeToolClient toolServer =
        new FakeToolClient()
            .tool(outside, args -> FakeToolClient.evidence(1))
            .tool("read_records", args -> FakeToolClient.evidence(1, "own-record"));
    AirlockDefinition airlock =
        TestAirlocks.acmeHr(
            "7b2280eab4b5", "granite", List.of(outside, "read_records"), TestAirlocks.NO_HANDLERS);
    DoorConfig.Door door = new DoorConfig.Door(airlock, toolServer, null);

    // Act
    door.addTools();

    // Assert: the other tool is served; the one left out is named in the pod's log, escaped, so
    // no line of the log starts with what its name carried
    assertThat(door.serves("read_records")).isTrue();
    assertThat(door.serves(outside)).isFalse();
    assertThat(log.getAll())
        .contains(
            "hr-acme/acme-hr/v1: tool \"read records\\n{\\\"event\\\":\\\"refusal\\\"}\" is no MCP"
                + " tool name, so its door leaves it out");
    assertThat(log.getAll().lines()).noneMatch(line -> line.startsWith("{\"event\""));
  }

  @Test
  void givenAVersionThatBorrows_whenItsDoorListsItsTools_thenTheBorrowedOneIsAbsentAndNotServed(
      CapturedOutput log) {
    // Arrange: a tool of its own code, and one hr-contracts lends it; its MCP server lists the
    // borrowed one too, as written and under the name a model is offered it, as code that
    // published both would, so the version's own tools alone decide what the door serves
    Configuration configuration =
        ConfigurationLoader.parse(
            Map.of(
                "documents.yaml",
                """
                apiVersion: aisolate.dev/v1
                kind: Space
                metadata: {name: planning}
                spec:
                  access: {roles: [employee]}
                  llms: [{id: granite, provider: ollama, url: http://localhost:11434, model: m}]
                ---
                apiVersion: aisolate.dev/v1
                kind: Airlock
                metadata: {name: workforce-cost}
                spec:
                  space: planning
                  access: {callers: ["*"], toolCallers: [agents]}
                ---
                apiVersion: aisolate.dev/v1
                kind: AirlockVersion
                metadata: {name: workforce-cost-v1}
                spec:
                  airlock: workforce-cost
                  version: v1
                  llm: granite
                  prompt: p
                  tools: [read_records, hr-contracts/read_headcount]
                  jar: {digest: "sha256:9f2c", tools: [read_records]}
                """));
    AirlockDefinition airlock =
        AirlockDefinition.from(
            configuration, configuration.airlockVersions().get("workforce-cost-v1"));
    FakeToolClient toolServer =
        new FakeToolClient()
            .tool("read_records", args -> FakeToolClient.evidence(1, "own-record"))
            .tool("hr-contracts/read_headcount", args -> FakeToolClient.evidence(1))
            .tool("hr-contracts__read_headcount", args -> FakeToolClient.evidence(1));
    DoorConfig.Door door = new DoorConfig.Door(airlock, toolServer, null);

    // Act
    door.addTools();

    // Assert: no lending onward; the door never took the borrowed name for one of its version's
    // tools, so it has nothing to leave out of its listing, and says nothing of it
    assertThat(door.serves("read_records")).isTrue();
    assertThat(door.serves("hr-contracts/read_headcount")).isFalse();
    assertThat(door.serves("hr-contracts__read_headcount")).isFalse();
    assertThat(log.getAll()).doesNotContain("read_headcount");
  }

  @Test
  void givenLentTools_whenADoorIsBuiltForThem_thenItServesThoseTheVersionListsInTheLendingsOrder() {
    // Arrange: the server lists in an order of its own; of the lent tools, count_records is one the
    // server does not list and read_all_records one the version does not
    FakeToolClient toolServer =
        new FakeToolClient()
            .tool("read_all_records", args -> FakeToolClient.evidence(2))
            .tool("read_records", args -> FakeToolClient.evidence(1, "own-record"))
            .tool("aggregate_records", args -> FakeToolClient.evidence(1));
    AirlockDefinition airlock =
        TestAirlocks.acmeHr(
            "7b2280eab4b5",
            "granite",
            List.of("read_records", "aggregate_records", "count_records"),
            TestAirlocks.NO_HANDLERS);
    DoorConfig.Doors doors = new DoorConfig.Doors(toolServer, null);
    List<String> lent =
        List.of("count_records", "read_all_records", "aggregate_records", "read_records");

    // Act
    DoorConfig.Door door = doors.lent(airlock, lent);
    door.addTools();
    String listed = door.answer(caller(airlock), DoorRequest.parse(LIST));

    // Assert: those the version lists and its server lists, as lent; a door for one request,
    // never kept, so the next request's sees the lending as it is then
    assertThat(names(listed)).containsExactly("aggregate_records", "read_records");
    assertThat(door.serves("aggregate_records")).isTrue();
    assertThat(door.serves("read_records")).isTrue();
    assertThat(door.serves("count_records")).isFalse();
    assertThat(door.serves("read_all_records")).isFalse();
    assertThat(doors.lent(airlock, lent)).isNotSameAs(door);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("noLentTool")
  void givenNoLentTool_whenItsDoorAddsTools_thenTheMcpServerIsNotAsked(List<String> lent) {
    // Arrange
    FakeToolClient toolServer =
        new FakeToolClient().tool("read_records", args -> FakeToolClient.evidence(1));
    AirlockDefinition airlock =
        TestAirlocks.acmeHr(
            "7b2280eab4b5", "granite", List.of("read_records"), TestAirlocks.NO_HANDLERS);
    DoorConfig.Door door = new DoorConfig.Doors(toolServer, null).lent(airlock, lent);

    // Act
    String unlisted = door.addTools();
    String listed = door.answer(caller(airlock), DoorRequest.parse(LIST));

    // Assert: a person the lending does not admit lists nothing, and costs the server nothing
    assertThat(unlisted).isNull();
    assertThat(names(listed)).isEmpty();
    assertThat(door.serves("read_records")).isFalse();
    assertThat(toolServer.listings()).isZero();
  }

  @Test
  void givenALentToolTheMcpServerDoesNotList_whenTwoRequestsAddTheirDoorsTools_thenOneWarning(
      CapturedOutput log) {
    // Arrange: count_records is lent and the version lists it; its server does not
    FakeToolClient toolServer =
        new FakeToolClient().tool("read_records", args -> FakeToolClient.evidence(1));
    AirlockDefinition airlock =
        TestAirlocks.acmeHr(
            "7b2280eab4b5",
            "granite",
            List.of("read_records", "count_records"),
            TestAirlocks.NO_HANDLERS);
    DoorConfig.Doors doors = new DoorConfig.Doors(toolServer, null);
    List<String> lent = List.of("read_records", "count_records");

    // Act: the entry builds a door for each request
    doors.lent(airlock, lent).addTools();
    doors.lent(airlock, lent).addTools();

    // Assert: the operator is told once per pod, not once per request
    String warning =
        "hr-acme/acme-hr/v1: its MCP server does not list tool count_records, so its door leaves"
            + " it out";
    assertThat(log.getAll().lines().filter(line -> line.contains(warning))).hasSize(1);
  }

  @Test
  void givenAVersionWithNoTools_whenItsDoorAddsTools_thenItListsNothingAndTheMcpServerIsNotAsked() {
    // Arrange: a server that cannot be reached, which a listing would answer with -32603
    FakeToolClient toolServer = new FakeToolClient().unreachable();
    AirlockDefinition airlock =
        TestAirlocks.acmeHr("7b2280eab4b5", "granite", List.of(), TestAirlocks.NO_HANDLERS);
    DoorConfig.Door door = new DoorConfig.Doors(toolServer, null).of(airlock);

    // Act
    String unlisted = door.addTools();
    String listed = door.answer(caller(airlock), DoorRequest.parse(LIST));

    // Assert: nothing to add, so nothing asked, and an empty list rather than an error
    assertThat(unlisted).isNull();
    assertThat(names(listed)).isEmpty();
    assertThat(toolServer.listings()).isZero();
  }

  static Stream<Arguments> noLentTool() {
    return Stream.of(
        arguments(named("none lent", List.of())),
        arguments(named("only tools the version does not list", List.of("read_all_records"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("listingFailures")
  void givenAListingThatFails_whenTheDoorAddsItsTools_thenTheClientsSentenceOrUnreachableAlone(
      RuntimeException failure, String sentence, CapturedOutput log) {
    // Arrange: the MCP client's own two sentences, and a failure that is not the client's, whose
    // message quotes the request it was building
    McpToolClient toolServer = listingThatThrows(failure);
    AirlockDefinition airlock =
        TestAirlocks.acmeHr(
            "7b2280eab4b5", "granite", List.of("read_records"), TestAirlocks.NO_HANDLERS);
    DoorConfig.Door door = new DoorConfig.Door(airlock, toolServer, null);

    // Act
    String unlisted = door.addTools();

    // Assert: a fixed sentence, as the Python door says it; nothing served, so the next request
    // lists again; the log names the failure's type alone
    assertThat(unlisted).isEqualTo(sentence);
    assertThat(door.serves("read_records")).isFalse();
    assertThat(log.getAll())
        .contains(
            "the door of hr-acme/acme-hr/v1 could not list its tools: "
                + failure.getClass().getSimpleName())
        .doesNotContain(TOKEN_IN_THE_FAILURE);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requests")
  void givenARequestAsTheDoorReadIt_whenWiredForTheSdk_thenItCarriesWhatTheDoorReadAlone(
      String body, String wired) {
    // Arrange: fields the door does not read, of types the SDK could not convert
    DoorRequest request = DoorRequest.parse(body);

    // Act
    McpSchema.JSONRPCRequest sent = DoorConfig.Door.wire(request);

    // Assert: the id, the method and what the door read, never the rest of the body
    JsonNode tree = JSON.valueToTree(sent);
    assertThat(tree).isEqualTo(JSON.readTree(wired));
  }

  static Stream<Arguments> listingFailures() {
    return Stream.of(
        arguments(
            named(
                "the client could not reach the server",
                new ToolCallFailedException(ToolCallFailedException.SERVER_UNREACHABLE)),
            ToolCallFailedException.SERVER_UNREACHABLE),
        arguments(
            named(
                "the server rejected the request",
                new ToolCallFailedException(ToolCallFailedException.SERVER_REJECTED)),
            ToolCallFailedException.SERVER_REJECTED),
        arguments(
            named(
                "a failure that is not the client's",
                new IllegalStateException(
                    "POST /mcp Authorization: Bearer " + TOKEN_IN_THE_FAILURE + " failed")),
            ToolCallFailedException.SERVER_UNREACHABLE));
  }

  static Stream<Arguments> requests() {
    return Stream.of(
        arguments(
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"read_records\",\"arguments\":{\"entity\":\"hr\"},\"_meta\":\"x\"}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"id\":3,"
                + "\"params\":{\"name\":\"read_records\"}}"),
        arguments(
            "{\"jsonrpc\":\"2.0\",\"id\":\"q-1\",\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":\"x\",\"clientInfo\":7}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"id\":\"q-1\",\"params\":"
                + "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"\",\"version\":\"\"}}}"),
        arguments(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"initialize\",\"id\":1,\"params\":"
                + "{\"protocolVersion\":\"\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"\",\"version\":\"\"}}}"),
        arguments(
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{\"cursor\":7}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"tools/list\",\"id\":2}"));
  }

  private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";

  /** Who lists: a list reads nothing of its caller, and leaves no line. */
  private static DoorCaller caller(AirlockDefinition airlock) {
    return new DoorCaller(new Admitted(airlock, null), null, Instant.now(), null, null);
  }

  /** The names a tools/list answer gives, in its order. */
  private static List<String> names(String answer) {
    List<String> names = new ArrayList<>();
    JSON.readTree(answer)
        .path("result")
        .path("tools")
        .forEach(tool -> names.add(tool.path("name").asString()));
    return names;
  }

  /** A tool server whose every listing fails as given. */
  private static McpToolClient listingThatThrows(RuntimeException failure) {
    return new McpToolClient() {
      @Override
      public List<ToolSpec> listTools(AirlockDefinition airlock) {
        throw failure;
      }

      @Override
      public String callTool(
          String toolName, Map<String, Object> arguments, AirlockDefinition airlock) {
        throw new UnsupportedOperationException();
      }

      @Override
      public Relayed relay(
          String toolName, Map<String, Object> arguments, AirlockDefinition airlock) {
        throw new UnsupportedOperationException();
      }

      @Override
      public Relayed relayLent(
          String toolName,
          Map<String, Object> arguments,
          AirlockDefinition airlock,
          String borrower) {
        throw new UnsupportedOperationException();
      }
    };
  }
}
