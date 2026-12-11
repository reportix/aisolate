package com.reportix.aisolate.airlock.domain.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.connector.OfferedTools.Offer;
import com.reportix.aisolate.airlock.domain.connector.OfferedTools.Offered;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.ListedTool;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tools a connector offers a borrower (design section 5.5): those lent to it that its version
 * lists and its server lists for the person, marked read-only and of the protocol's shape, in the
 * lending's order, as the server gave them. A tool left out is counted by its reason and warned
 * about once per pod, and only a tool the version lists and the lending lends is either.
 */
@ExtendWith(OutputCaptureExtension.class)
class OfferedToolsTest {

  /** The server's JSON as the pod reads it ({@code HttpToolServer}): decimals as written. */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final String SCHEMA =
      "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}},"
          + "\"required\":[\"query\"]}";

  private static final String MARKED = "{\"readOnlyHint\":true}";

  /** Text only the server wrote, which no log line may hold. */
  private static final String SERVERS_TEXT = "Only the server's words";

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private final OfferedTools offered = new OfferedTools(meters);

  @Test
  void
      givenLentListedAndMarkedTools_whenOffered_thenInTheLendingsOrderWithTheServersDescriptionAndSchema() {
    // Arrange: the version lists three, the lending lends two in an order of its own (one named
    // twice), the server lists those two in another
    AirlockDefinition connector = connector("search_minutes", "read_minutes", "list_meetings");
    ListedTool search = listed("search_minutes", "\"Searches the minutes.\"", SCHEMA, MARKED);
    ListedTool read =
        listed(
            "read_minutes",
            "\"Reads one meeting's minutes.\"",
            "{\"type\":\"object\",\"properties\":{\"meeting\":{\"type\":\"integer\"}},"
                + "\"required\":[\"meeting\"]}",
            "{\"readOnlyHint\":true,\"title\":\"Read\"}");

    // Act
    Offer offer =
        offered.offer(
            connector,
            List.of("read_minutes", "search_minutes", "read_minutes"),
            List.of(search, read));

    // Assert
    assertThat(offer.tools())
        .extracting(Offered::name)
        .containsExactly("read_minutes", "search_minutes");
    Offered first = offer.tools().get(0);
    assertThat(first.description()).isEqualTo("Reads one meeting's minutes.");
    assertThat(first.inputSchema()).isEqualTo(read.inputSchema());
    assertThat(first.descriptionHash())
        .isEqualTo(DescriptionHash.of("read_minutes", read.description(), read.inputSchema()));
    Offered second = offer.tools().get(1);
    assertThat(second.description()).isEqualTo("Searches the minutes.");
    assertThat(second.inputSchema()).isEqualTo(search.inputSchema());
    assertThat(second.descriptionHash())
        .isEqualTo(
            DescriptionHash.of("search_minutes", search.description(), search.inputSchema()));
    assertThat(offer.find("search_minutes")).contains(second);
    assertThat(offer.find("list_meetings")).isEmpty();
    assertThat(meters.find(OfferedTools.LEFT_OUT).counters()).isEmpty();
  }

  static Stream<Arguments> marksThatAreNotTrue() {
    return Stream.of(
        arguments(named("no annotations", null)),
        arguments(named("no readOnlyHint", "{\"destructiveHint\":false}")),
        arguments(named("false", "{\"readOnlyHint\":false}")),
        arguments(named("the text \"true\"", "{\"readOnlyHint\":\"true\"}")),
        arguments(named("1", "{\"readOnlyHint\":1}")),
        arguments(named("null", "{\"readOnlyHint\":null}")),
        arguments(named("annotations that are no object", "[{\"readOnlyHint\":true}]")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("marksThatAreNotTrue")
  void givenAMarkThatIsNotTrue_whenOffered_thenLeftOutUnmarked(String annotations) {
    // Arrange
    AirlockDefinition connector = connector("search_minutes");
    ListedTool search = listed("search_minutes", "\"Searches the minutes.\"", SCHEMA, annotations);

    // Act
    Offer offer = offered.offer(connector, List.of("search_minutes"), List.of(search));

    // Assert
    assertThat(offer.tools()).isEmpty();
    assertThat(offer.find("search_minutes")).isEmpty();
    assertThat(leftOut("search_minutes", "unmarked")).isEqualTo(1);
    assertThat(meters.find(OfferedTools.LEFT_OUT).counters()).hasSize(1);
  }

  /** A tool the version lists and the lending lends, and how the server listed it. */
  record Listing(String name, String description, String inputSchema) {}

  static Stream<Arguments> toolsOfNoProtocol() {
    return Stream.of(
        arguments(
            named(
                "a name outside MCP's grammar",
                new Listing("search minutes", "\"Searches the minutes.\"", SCHEMA))),
        arguments(
            named(
                "a name past 128 characters",
                new Listing("s".repeat(129), "\"Searches the minutes.\"", SCHEMA))),
        arguments(named("no inputSchema", new Listing("search_minutes", "\"Searches.\"", null))),
        arguments(
            named(
                "an inputSchema that is no object",
                new Listing("search_minutes", "\"Searches.\"", "\"object\""))),
        arguments(
            named(
                "an inputSchema without type",
                new Listing("search_minutes", "\"Searches.\"", "{\"properties\":{}}"))),
        arguments(
            named(
                "an inputSchema whose type is array",
                new Listing("search_minutes", "\"Searches.\"", "{\"type\":\"array\"}"))),
        arguments(
            named(
                "an inputSchema whose type is a list holding object",
                new Listing("search_minutes", "\"Searches.\"", "{\"type\":[\"object\"]}"))),
        arguments(
            named(
                "properties that are no object",
                new Listing(
                    "search_minutes",
                    "\"Searches.\"",
                    "{\"type\":\"object\",\"properties\":[\"query\"]}"))),
        arguments(
            named(
                "a property that is no object",
                new Listing(
                    "search_minutes",
                    "\"Searches.\"",
                    "{\"type\":\"object\",\"properties\":{\"query\":\"string\"}}"))),
        arguments(
            named(
                "required that is no list",
                new Listing(
                    "search_minutes",
                    "\"Searches.\"",
                    "{\"type\":\"object\",\"required\":\"query\"}"))),
        arguments(
            named(
                "required that holds no text",
                new Listing(
                    "search_minutes", "\"Searches.\"", "{\"type\":\"object\",\"required\":[1]}"))),
        arguments(
            named(
                "a number longer than Jackson reads, written in full",
                new Listing(
                    "search_minutes",
                    "\"Searches.\"",
                    "{\"type\":\"object\",\"properties\":{\"year\":{\"type\":\"integer\","
                        + "\"maximum\":1e1000}}}"))),
        arguments(
            named("a description that is a number", new Listing("search_minutes", "12", SCHEMA))),
        arguments(
            named(
                "a description that is an object",
                new Listing("search_minutes", "{\"text\":\"Searches.\"}", SCHEMA))),
        arguments(
            named("a description that is null", new Listing("search_minutes", "null", SCHEMA))),
        arguments(
            named(
                "a description of 4,001 characters",
                new Listing("search_minutes", "\"" + "a".repeat(4001) + "\"", SCHEMA))),
        arguments(
            named(
                "a description of 4,001 characters outside the basic plane",
                new Listing("search_minutes", "\"" + "📜".repeat(4001) + "\"", SCHEMA))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("toolsOfNoProtocol")
  void givenAToolThatIsNoToolOfTheProtocol_whenOffered_thenLeftOutInvalid(Listing listing) {
    // Arrange
    AirlockDefinition connector = connector(listing.name());
    ListedTool tool = listed(listing.name(), listing.description(), listing.inputSchema(), MARKED);

    // Act
    Offer offer = offered.offer(connector, List.of(listing.name()), List.of(tool));

    // Assert
    assertThat(offer.tools()).isEmpty();
    assertThat(leftOut(listing.name(), "invalid")).isEqualTo(1);
    assertThat(meters.find(OfferedTools.LEFT_OUT).counters()).hasSize(1);
  }

  static Stream<Arguments> descriptionsOfFourThousandCharacters() {
    return Stream.of(
        arguments(named("in the basic plane", "a".repeat(4000))),
        // Characters, not UTF-16 units: these are 8,000 units
        arguments(named("outside the basic plane", "📜".repeat(4000))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("descriptionsOfFourThousandCharacters")
  void givenADescriptionOfExactlyFourThousandCharacters_whenOffered_thenOffered(
      String description) {
    // Arrange
    AirlockDefinition connector = connector("search_minutes");
    ListedTool search =
        listed("search_minutes", JSON.writeValueAsString(description), SCHEMA, MARKED);

    // Act
    Offer offer = offered.offer(connector, List.of("search_minutes"), List.of(search));

    // Assert
    assertThat(offer.tools())
        .singleElement()
        .extracting(Offered::description)
        .isEqualTo(description);
    assertThat(OfferedTools.MAX_DESCRIPTION).isEqualTo(4000);
    assertThat(meters.find(OfferedTools.LEFT_OUT).counters()).isEmpty();
  }

  @Test
  void givenNoDescription_whenOffered_thenOfferedWithAnEmptyOne() {
    // Arrange
    AirlockDefinition connector = connector("search_minutes");
    ListedTool search = listed("search_minutes", null, SCHEMA, MARKED);

    // Act
    Offer offer = offered.offer(connector, List.of("search_minutes"), List.of(search));

    // Assert: offered with "", its hash of no description
    assertThat(offer.tools())
        .singleElement()
        .satisfies(tool -> {
          assertThat(tool.description()).isEmpty();
          assertThat(tool.descriptionHash())
              .isEqualTo(DescriptionHash.of("search_minutes", null, search.inputSchema()));
        });
  }

  @Test
  void givenALentToolTheServerDoesNotList_whenOffered_thenLeftOutUnlisted() {
    // Arrange: the server lists search_minutes alone, and a tool whose name is no text
    AirlockDefinition connector = connector("search_minutes", "read_minutes");
    ListedTool search = listed("search_minutes", "\"Searches the minutes.\"", SCHEMA, MARKED);
    ListedTool nameless = new ListedTool(null, null, JSON.readTree(SCHEMA), JSON.readTree(MARKED));

    // Act
    Offer offer =
        offered.offer(
            connector, List.of("search_minutes", "read_minutes"), List.of(search, nameless));

    // Assert
    assertThat(offer.tools()).extracting(Offered::name).containsExactly("search_minutes");
    assertThat(offer.find("read_minutes")).isEmpty();
    assertThat(leftOut("read_minutes", "unlisted")).isEqualTo(1);
    assertThat(meters.find(OfferedTools.LEFT_OUT).counters()).hasSize(1);
  }

  @Test
  void
      givenAToolTheServerListsThatIsNotLentOrNotTheVersions_whenOffered_thenNeitherOfferedNorCounted(
          CapturedOutput output) {
    // Arrange: read_minutes is the version's but not lent; delete_minutes is lent but not the
    // version's; drop_minutes is neither, and unmarked
    AirlockDefinition connector = connector("search_minutes", "read_minutes");
    List<ListedTool> listed =
        List.of(
            listed("search_minutes", "\"Searches the minutes.\"", SCHEMA, MARKED),
            listed("read_minutes", "\"Reads the minutes.\"", SCHEMA, MARKED),
            listed("delete_minutes", "\"Deletes the minutes.\"", SCHEMA, MARKED),
            listed("drop_minutes", "\"Drops the minutes.\"", SCHEMA, null));

    // Act
    Offer offer = offered.offer(connector, List.of("search_minutes", "delete_minutes"), listed);

    // Assert: no label of a tool outside the closed set, and no line naming one
    assertThat(offer.tools()).extracting(Offered::name).containsExactly("search_minutes");
    assertThat(offer.find("read_minutes")).isEmpty();
    assertThat(offer.find("delete_minutes")).isEmpty();
    assertThat(meters.find(OfferedTools.LEFT_OUT).counters()).isEmpty();
    assertThat(output.getAll())
        .doesNotContain("read_minutes")
        .doesNotContain("delete_minutes")
        .doesNotContain("drop_minutes");
  }

  @Test
  void givenANameListedMoreThanOnce_whenOffered_thenLeftOutInvalidWhateverItsMarks(
      CapturedOutput output) {
    // Arrange: search_minutes listed twice, both marked; read_minutes first unmarked, then marked;
    // list_meetings once
    AirlockDefinition connector = connector("search_minutes", "read_minutes", "list_meetings");
    List<ListedTool> listed =
        List.of(
            listed("search_minutes", "\"The first.\"", SCHEMA, MARKED),
            listed("read_minutes", "\"Reads the minutes.\"", SCHEMA, null),
            listed("list_meetings", "\"Lists the meetings.\"", SCHEMA, MARKED),
            listed("search_minutes", "\"The second.\"", SCHEMA, MARKED),
            listed("read_minutes", "\"Reads the minutes.\"", SCHEMA, MARKED));

    // Act
    Offer offer =
        offered.offer(
            connector, List.of("search_minutes", "read_minutes", "list_meetings"), listed);

    // Assert: which listing the server means cannot be told, so neither is offered
    assertThat(offer.tools()).extracting(Offered::name).containsExactly("list_meetings");
    assertThat(offer.find("search_minutes")).isEmpty();
    assertThat(leftOut("search_minutes", "invalid")).isEqualTo(1);
    assertThat(leftOut("read_minutes", "invalid")).isEqualTo(1);
    assertThat(meters.find(OfferedTools.LEFT_OUT).counters()).hasSize(2);
    assertThat(lines(output.getAll(), "outside MCP's shape")).hasSize(2);
  }

  @Test
  void givenAToolLeftOutInvalid_whenWarned_thenTheWarningNamesEveryConditionOfTheShape(
      CapturedOutput output) {
    // Arrange: the conditions Connectors lists, so an admin reading the line knows them all
    AirlockDefinition connector = connector("search_minutes");
    ListedTool tool = listed("search_minutes", "\"Searches.\"", "{\"type\":\"array\"}", MARKED);

    // Act
    offered.offer(connector, List.of("search_minutes"), List.of(tool));

    // Assert
    assertThat(lines(output.getAll(), "outside MCP's shape"))
        .singleElement()
        .asString()
        .contains("a tool name listed once")
        .contains("an input schema of type object")
        .contains("properties an object of objects")
        .contains("required a list of text")
        .contains("a description of at most 4000 characters")
        .contains("numbers that can be written back as they came");
  }

  @Test
  void givenLeftOutTools_whenOfferedTwice_thenCountedEachTimeAndWarnedOncePerToolAndReason(
      CapturedOutput output) {
    // Arrange: search_minutes unmarked twice, read_minutes invalid twice, list_meetings unlisted
    // then unmarked; each description and schema holds the server's own text
    AirlockDefinition connector = connector("search_minutes", "read_minutes", "list_meetings");
    List<String> lent = List.of("search_minutes", "read_minutes", "list_meetings");
    String schema =
        "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\",\"description\":\""
            + SERVERS_TEXT
            + "\"}}}";
    ListedTool search = listed("search_minutes", "\"" + SERVERS_TEXT + "\"", schema, null);
    ListedTool read = listed("read_minutes", "\"" + SERVERS_TEXT + "\"", null, MARKED);
    ListedTool meetings = listed("list_meetings", "\"" + SERVERS_TEXT + "\"", schema, null);

    // Act
    Offer first = offered.offer(connector, lent, List.of(search, read));
    Offer second = offered.offer(connector, lent, List.of(search, read, meetings));

    // Assert: counted at each list
    assertThat(first.tools()).isEmpty();
    assertThat(second.tools()).isEmpty();
    assertThat(leftOut("search_minutes", "unmarked")).isEqualTo(2);
    assertThat(leftOut("read_minutes", "invalid")).isEqualTo(2);
    assertThat(leftOut("list_meetings", "unlisted")).isEqualTo(1);
    assertThat(leftOut("list_meetings", "unmarked")).isEqualTo(1);
    assertThat(meters.find(OfferedTools.LEFT_OUT).counters()).hasSize(4);
    // Warned once per tool and reason, and never with the server's text
    String log = output.getAll();
    assertThat(lines(log, "\"search_minutes\"")).hasSize(1);
    assertThat(lines(log, "\"read_minutes\"")).hasSize(1);
    assertThat(lines(log, "\"list_meetings\"")).hasSize(2);
    assertThat(lines(log, "does not list tool")).hasSize(1);
    assertThat(lines(log, "does not mark tool")).hasSize(2);
    assertThat(lines(log, "outside MCP's shape")).hasSize(1);
    assertThat(log).doesNotContain(SERVERS_TEXT);
  }

  @Test
  void givenALeftOutToolWhoseNameHoldsANewline_whenWarned_thenOnOneLine(CapturedOutput output) {
    // Arrange: a name of the version's own, outside MCP's grammar
    String name = "search\nminutes";
    AirlockDefinition connector = connector(name);
    ListedTool tool = listed(name, "\"Searches.\"", SCHEMA, MARKED);

    // Act
    offered.offer(connector, List.of(name), List.of(tool));

    // Assert: escaped as a JSON string, so it cannot start a line of its own
    assertThat(output.getAll()).contains("\"search\\nminutes\"").doesNotContain(name);
    assertThat(leftOut(name, "invalid")).isEqualTo(1);
  }

  @Test
  void givenAnOffer_whenPrinted_thenByItsToolsNamesAlone() {
    // Arrange
    AirlockDefinition connector = connector("search_minutes");
    ListedTool search = listed("search_minutes", "\"" + SERVERS_TEXT + "\"", SCHEMA, MARKED);
    Offer offer = offered.offer(connector, List.of("search_minutes"), List.of(search));

    // Act
    String printed = offer.toString();

    // Assert: neither the server's description nor its schema
    assertThat(printed)
        .contains("search_minutes")
        .doesNotContain(SERVERS_TEXT)
        .doesNotContain("query");
  }

  /** records/archive/v1, a connector of the tool server archive, listing these tools. */
  private static AirlockDefinition connector(String... tools) {
    return new AirlockDefinition(
        "archive",
        "v1",
        "",
        "3f1c0a9e2b7d",
        "records",
        "Archive",
        new AirlockDocument.Access(List.of("employee"), List.of()),
        null,
        List.of(tools),
        List.of(),
        List.of(),
        null,
        new AirlockDefinition.HandlerSelection(null, null, null, null),
        false,
        null,
        null,
        new AirlockVersionDocument.Connector("archive"));
  }

  /**
   * A tool as the server listed it, each part as the JSON given, null for one it left out: the
   * parts as {@code HttpToolServer} reads them.
   */
  private static ListedTool listed(
      String name, String description, String inputSchema, String annotations) {
    return new ListedTool(name, node(description), node(inputSchema), node(annotations));
  }

  private static JsonNode node(String json) {
    return json == null ? null : JSON.readTree(json);
  }

  private double leftOut(String tool, String reason) {
    Counter counter =
        meters
            .find(OfferedTools.LEFT_OUT)
            .tags("airlock", "archive", "version", "v1", "tool", tool, "reason", reason)
            .counter();
    return counter == null ? 0 : counter.count();
  }

  private static List<String> lines(String log, String holding) {
    return log.lines().filter(line -> line.contains(holding)).toList();
  }
}
