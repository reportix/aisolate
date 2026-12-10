package com.reportix.aisolate.controller.release;

import static com.reportix.aisolate.controller.support.TestResources.FIXTURES;
import static com.reportix.aisolate.controller.support.TestResources.airlock;
import static com.reportix.aisolate.controller.support.TestResources.airlockIn;
import static com.reportix.aisolate.controller.support.TestResources.chatVersion;
import static com.reportix.aisolate.controller.support.TestResources.gateway;
import static com.reportix.aisolate.controller.support.TestResources.space;
import static com.reportix.aisolate.controller.support.TestResources.version;
import static com.reportix.aisolate.controller.support.TestResources.withDraft;
import static com.reportix.aisolate.controller.support.TestResources.withJar;
import static com.reportix.aisolate.controller.support.TestResources.withLending;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockDocument.Borrower;
import com.reportix.aisolate.config.AirlockDocument.Lending;
import com.reportix.aisolate.config.AirlockDocument.ToolServer;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.AirlockVersionDocument.Connector;
import com.reportix.aisolate.config.AirlockVersionDocument.Draft;
import com.reportix.aisolate.config.AirlockVersionDocument.Jar;
import com.reportix.aisolate.config.AirlockVersionDocument.Spec;
import com.reportix.aisolate.config.BedrockModels.CrossRegion;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Metadata;
import com.reportix.aisolate.config.SpaceDocument;
import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.AirlockVersion;
import com.reportix.aisolate.controller.api.v1.Space;
import com.reportix.aisolate.controller.release.Lendings.Live;
import com.reportix.aisolate.controller.release.Lendings.Resolved;
import com.reportix.aisolate.controller.render.ControllerProperties;
import com.reportix.aisolate.controller.support.TestSettings;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Which lendings hold now: what every secret, network rule and file of a lending derives from, so
 * each case asserts both what is lent and what the lending Airlock is told.
 */
class LendingsTest {

  private static final ControllerProperties.Egress EGRESS = TestSettings.SETTINGS.egress();
  private static final String OTLP = TestSettings.SETTINGS.otlpEndpoint();
  private static final boolean BACKEND = TestSettings.SETTINGS.auditEnabled();
  private static final CrossRegion CROSS_REGION =
      TestSettings.SETTINGS.llms().bedrock().crossRegion();
  private static final GlobalDocument GLOBAL = FIXTURES.global();
  private static final String HR = "hr";
  private static final String PLANNING = "planning";
  private static final String FINANCE = "finance";
  private static final String LENDER = "hr-contracts";
  private static final String BORROWER = "workforce-cost";
  private static final String BUDGET = "budget";
  private static final String V2 = "hr-contracts-v2";
  private static final String EU = "hr-contracts-eu";
  private static final String EU_V2 = "hr-contracts-eu-v2";
  private static final String MINUTES = "hr-contracts-minutes";

  /**
   * hr-contracts' tool server, behind the egress proxy so the release lets a connector naming it
   * through.
   */
  private static final ToolServer TOOL_SERVER =
      new ToolServer(
          "minutes", "https://" + TestSettings.PROXIED_HOST + "/mcp", "minutes", null, "minutes");

  private static final String NOT_IN_PLANNING =
      "Airlock hr-contracts: spec.lending.to[0]: no airlock workforce-cost in space planning: it"
          + " lends to nobody";
  private static final Resolved NOTHING = new Resolved(List.of(), List.of());

  @Test
  void givenALendingThatHolds_whenResolved_thenOneLiveWithBothSpacesTheVersionAndTheTools() {
    // Arrange: the tools in an order of the block's own, not v2's
    List<Airlock> airlocks =
        List.of(
            lender(lending("v2", entry(PLANNING, BORROWER, "read_vacancies", "read_headcount"))),
            airlock(BORROWER, airlockIn(PLANNING)));
    Release release = release(airlocks, versions());

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: what every later step derives from, so no caller may change it underneath them
    assertThat(resolved.live())
        .containsExactly(
            new Live(
                HR,
                LENDER,
                "v2",
                Borrowed.AIRLOCK,
                PLANNING,
                BORROWER,
                List.of("read_vacancies", "read_headcount")));
    assertThat(resolved.notes()).isEmpty();
    assertThat(resolved.live()).isUnmodifiable();
    assertThat(resolved.live().getFirst().tools()).isUnmodifiable();
    assertThat(resolved.notes()).isUnmodifiable();
  }

  @Test
  void givenAConnectorAsTheLendingVersion_whenResolved_thenLiveUnderKindConnectorWithItsTools() {
    // Arrange: hr-contracts' connector minutes lends both its tools, in an order of the block's own
    List<Airlock> airlocks =
        List.of(
            lenderWithToolServer(
                lending("minutes", entry(PLANNING, BORROWER, "search_minutes", "read_minutes"))),
            airlock(BORROWER, airlockIn(PLANNING)));
    Release release = release(airlocks, withConnector());

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: it lends as a chat version does, under the kind its borrower is told
    assertThat(release.serves("AirlockVersion", MINUTES)).isTrue();
    assertThat(resolved.live())
        .containsExactly(
            new Live(
                HR,
                LENDER,
                "minutes",
                Borrowed.CONNECTOR,
                PLANNING,
                BORROWER,
                List.of("search_minutes", "read_minutes")));
    assertThat(resolved.notes()).isEmpty();
  }

  @Test
  void givenAChatLendingVersion_whenResolved_thenKindAirlock() {
    // Arrange: hr-contracts also holds the connector minutes, and lends its chat version v2
    List<Airlock> airlocks =
        List.of(
            lenderWithToolServer(lending("v2", entry(PLANNING, BORROWER, "read_headcount"))),
            airlock(BORROWER, airlockIn(PLANNING)));
    Release release = release(airlocks, withConnector());

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: the kind is the lending version's, never its airlock's
    assertThat(release.serves("AirlockVersion", MINUTES)).isTrue();
    assertThat(resolved.live())
        .containsExactly(
            new Live(
                HR, LENDER, "v2", Borrowed.AIRLOCK, PLANNING, BORROWER, List.of("read_headcount")));
    assertThat(resolved.notes()).isEmpty();
  }

  @Test
  void givenAToolTheConnectorDoesNotList_whenResolved_thenTheOthersAreLentAndTheNote() {
    // Arrange: read_headcount is a tool of v2, a chat version of the same airlock, and not of the
    // connector lent
    List<Airlock> airlocks =
        List.of(
            lenderWithToolServer(
                lending("minutes", entry(PLANNING, BORROWER, "search_minutes", "read_headcount"))),
            airlock(BORROWER, airlockIn(PLANNING)));
    Release release = release(airlocks, withConnector());

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: a tool is matched against the connector's own list, as any lending version's
    assertThat(resolved.live())
        .containsExactly(
            new Live(
                HR,
                LENDER,
                "minutes",
                Borrowed.CONNECTOR,
                PLANNING,
                BORROWER,
                List.of("search_minutes")));
    assertThat(resolved.notes())
        .containsExactly(
            "Airlock hr-contracts: spec.lending.to[0].tools read_headcount is not a tool of version"
                + " minutes");
  }

  static Stream<Arguments> borrowersNotInTheSpaceNamed() {
    return Stream.of(
        // The design's case: workforce-cost exists, in finance: an id freed and taken by another
        // team is not the airlock the block was written for
        arguments(
            named(
                "the airlock exists in another space",
                List.of(airlock(BORROWER, airlockIn(FINANCE))))),
        arguments(named("no such airlock", List.of())));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("borrowersNotInTheSpaceNamed")
  void givenTheBorrowingAirlockNotInTheSpaceNamed_whenResolved_thenNothingAndTheNote(
      List<Airlock> borrowers) {
    // Arrange: the entry names workforce-cost in planning
    List<Airlock> airlocks =
        Stream.concat(
                Stream.of(lender(lending("v2", entry(PLANNING, BORROWER, "read_headcount")))),
                borrowers.stream())
            .toList();
    Release release = release(airlocks, versions());

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: the same sentence, whether the id is free or another space's
    assertThat(resolved.live()).isEmpty();
    assertThat(resolved.notes()).containsExactly(NOT_IN_PLANNING);
  }

  static Stream<Arguments> versionsThatCannotLend() {
    Spec v2 = chatVersion(LENDER, "v2", List.of("read_headcount", "read_vacancies"));
    // hr-contracts-eu's v2 is named as hr-contracts' eu-v2 would be, and lists the tool lent
    Airlock eu = airlock(EU, airlockIn(HR));
    AirlockVersion euV2 = version(EU_V2, chatVersion(EU, "v2", List.of("read_headcount")));
    return Stream.of(
        arguments(named("no such version", "v3"), List.of(), versions(), false),
        arguments(
            named("a draft", "v2"),
            List.of(),
            replacing(V2, withDraft(v2, new Draft(List.of("tester@example.com")))),
            true),
        arguments(
            named("a gateway", "v2"),
            List.of(),
            replacing(V2, gateway(LENDER, "v2", List.of("granite"))),
            true),
        arguments(
            named("a version the release holds back", "v2"),
            List.of(),
            replacing(V2, withJar(v2, new Jar("not-a-digest", v2.jar().tools(), null))),
            false),
        arguments(
            named("another airlock's version whose name reads the same", "eu-v2"),
            List.of(eu),
            Stream.concat(versions().stream(), Stream.of(euV2)).toList(),
            true),
        // hr-contracts defines no tool server here, so the loader holds the connector back
        arguments(
            named("a connector the release holds back", "minutes"),
            List.of(),
            Stream.concat(
                    versions().stream(),
                    Stream.of(version(MINUTES, connector(List.of("read_headcount")))))
                .toList(),
            false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("versionsThatCannotLend")
  void givenALendingVersionThatCannotLend_whenResolved_thenNothingAndTheNote(
      String label, List<Airlock> others, List<AirlockVersion> versions, boolean nameServed) {
    // Arrange
    List<Airlock> airlocks =
        Stream.concat(
                Stream.of(
                    lender(lending(label, entry(PLANNING, BORROWER, "read_headcount"))),
                    airlock(BORROWER, airlockIn(PLANNING))),
                others.stream())
            .toList();
    Release release = release(airlocks, versions);

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: a draft, a gateway and another airlock's version serve, so only the rule keeps them
    // from lending; one held back or missing is a resource that does not serve
    assertThat(release.serves("AirlockVersion", LENDER + "-" + label)).isEqualTo(nameServed);
    assertThat(resolved.live()).isEmpty();
    assertThat(resolved.notes()).containsExactly(lendsNothing(label));
  }

  static Stream<Arguments> lackedTools() {
    return Stream.of(
        arguments(
            named("one lacked", List.of("read_headcount", "read_payroll")),
            List.of(
                new Live(
                    HR,
                    LENDER,
                    "v2",
                    Borrowed.AIRLOCK,
                    PLANNING,
                    BORROWER,
                    List.of("read_headcount"))),
            List.of(
                "Airlock hr-contracts: spec.lending.to[0].tools read_payroll is not a tool of"
                    + " version v2")),
        arguments(
            named("every one lacked", List.of("read_payroll", "read_salaries")),
            List.of(),
            List.of(
                "Airlock hr-contracts: spec.lending.to[0].tools read_payroll is not a tool of"
                    + " version v2",
                "Airlock hr-contracts: spec.lending.to[0].tools read_salaries is not a tool of"
                    + " version v2")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lackedTools")
  void givenAToolTheLendingVersionLacks_whenResolved_thenTheOthersAreLentAndTheNote(
      List<String> tools, List<Live> live, List<String> notes) {
    // Arrange: read_payroll is v1's, which is not the version lent
    List<Airlock> airlocks =
        List.of(
            lender(lending("v2", new Borrower(PLANNING, BORROWER, tools))),
            airlock(BORROWER, airlockIn(PLANNING)));
    Release release = release(airlocks, versions());

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: an entry left with no tool lends nothing
    assertThat(resolved.live()).isEqualTo(live);
    assertThat(resolved.notes()).isEqualTo(notes);
  }

  static Stream<Arguments> releasesOfABlockNamingABorrowedTool() {
    Lending borrowed =
        lending("v2", entry(PLANNING, BORROWER, "read_headcount", "budget/read_budget"));
    List<AirlockVersion> versions =
        replacing(
            V2,
            chatVersion(
                LENDER, "v2", List.of("read_headcount", "read_vacancies", "budget/read_budget")));
    List<Airlock> loads =
        List.of(
            lender(lending("v2", entry(PLANNING, BORROWER, "read_headcount"))),
            airlock(BORROWER, airlockIn(PLANNING)));
    return Stream.of(
        arguments(
            named(
                "the loader's, which refuses the block",
                release(
                    List.of(lender(borrowed), airlock(BORROWER, airlockIn(PLANNING))), versions)),
            NOTHING),
        arguments(
            named("one built by hand, past the loader", byHand(release(loads, versions), borrowed)),
            new Resolved(
                List.of(
                    new Live(
                        HR,
                        LENDER,
                        "v2",
                        Borrowed.AIRLOCK,
                        PLANNING,
                        BORROWER,
                        List.of("read_headcount"))),
                List.of(
                    "Airlock hr-contracts: spec.lending.to[0].tools budget/read_budget is not a"
                        + " tool of version v2"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("releasesOfABlockNamingABorrowedTool")
  void givenALentToolTheVersionListsAsBorrowed_whenResolved_thenItIsNotLent(
      Release release, Resolved expected) {
    // Arrange: v2 borrows budget/read_budget, and the block lends it onward
    List<Airlock> airlocks =
        List.of(
            lender(
                lending("v2", entry(PLANNING, BORROWER, "read_headcount", "budget/read_budget"))),
            airlock(BORROWER, airlockIn(PLANNING)));

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: a tool is matched against what v2's own code serves, never what it borrows
    assertThat(resolved.live()).isEqualTo(expected.live());
    assertThat(resolved.notes()).isEqualTo(expected.notes());
  }

  @Test
  void givenTheLendersSpaceInvalid_whenResolved_thenNothingAndNoNote() {
    // Arrange: a blank role refuses the whole space
    List<Airlock> airlocks =
        List.of(
            lender(lending("v2", entry(PLANNING, BORROWER, "read_headcount"))),
            airlock(BORROWER, airlockIn(PLANNING)));
    List<Space> spaces =
        List.of(
            space(
                HR,
                new SpaceDocument.Spec(
                    null, null, new SpaceDocument.Access(List.of(" ")), null, null)),
            space(PLANNING));
    Release release = release(spaces, airlocks, versions());

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: the space's own problem tells it; a lending of a space that does not serve is none
    assertThat(release.valid()).isFalse();
    assertThat(resolved.live()).isEmpty();
    assertThat(resolved.notes()).isEmpty();
  }

  static Stream<Arguments> lendersThatLendNothing() {
    return Stream.of(
        arguments(named("no block", (Lending) null), HR),
        arguments(named("a block with no entry", new Lending("v2", List.of())), HR),
        arguments(
            named(
                "the release of another space",
                lending("v2", entry(PLANNING, BORROWER, "read_headcount"))),
            PLANNING));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lendersThatLendNothing")
  void givenALenderWithNoEntryOrOutsideTheRelease_whenResolved_thenNothingAndNoNote(
      Lending lending, String space) {
    // Arrange
    List<Airlock> airlocks = List.of(lender(lending), airlock(BORROWER, airlockIn(PLANNING)));
    Release release =
        Release.of(
            space, GLOBAL, spaces(), airlocks, versions(), EGRESS, CROSS_REGION, OTLP, BACKEND);

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert
    assertThat(release.valid()).isTrue();
    assertThat(resolved.live()).isEmpty();
    assertThat(resolved.notes()).isEmpty();
  }

  @Test
  void givenTwoEntries_whenOneDoesNotHold_thenTheOtherIsLive() {
    // Arrange: budget is finance's, and v2 lacks read_payroll: the first entry fails both ways, and
    // is told both, so the lending team fixes it in one go
    List<Airlock> airlocks =
        List.of(
            lender(
                lending(
                    "v2",
                    entry(PLANNING, BUDGET, "read_headcount", "read_payroll"),
                    entry(PLANNING, BORROWER, "read_headcount"))),
            airlock(BORROWER, airlockIn(PLANNING)),
            airlock(BUDGET, airlockIn(FINANCE)));
    Release release = release(airlocks, versions());

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert
    assertThat(resolved.live())
        .containsExactly(
            new Live(
                HR, LENDER, "v2", Borrowed.AIRLOCK, PLANNING, BORROWER, List.of("read_headcount")));
    assertThat(resolved.notes())
        .containsExactly(
            "Airlock hr-contracts: spec.lending.to[0]: no airlock budget in space planning: it"
                + " lends to nobody",
            "Airlock hr-contracts: spec.lending.to[0].tools read_payroll is not a tool of version"
                + " v2");
  }

  @Test
  void givenEntriesOutOfOrder_whenResolved_thenLiveIsSortedByBorrowerAndNotesFollowTheBlock() {
    // Arrange: workforce-cost written before budget
    List<Airlock> airlocks =
        List.of(
            lender(
                lending(
                    "v2",
                    entry(PLANNING, BORROWER, "read_payroll", "read_headcount"),
                    entry(FINANCE, BUDGET, "read_headcount", "read_salaries"))),
            airlock(BORROWER, airlockIn(PLANNING)),
            airlock(BUDGET, airlockIn(FINANCE)));
    Release release = release(airlocks, versions());

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: the order a reconciliation applies in, whatever the block's; each note where the
    // developer wrote it
    assertThat(resolved.live())
        .containsExactly(
            new Live(
                HR, LENDER, "v2", Borrowed.AIRLOCK, FINANCE, BUDGET, List.of("read_headcount")),
            new Live(
                HR, LENDER, "v2", Borrowed.AIRLOCK, PLANNING, BORROWER, List.of("read_headcount")));
    assertThat(resolved.notes())
        .containsExactly(
            "Airlock hr-contracts: spec.lending.to[0].tools read_payroll is not a tool of version"
                + " v2",
            "Airlock hr-contracts: spec.lending.to[1].tools read_salaries is not a tool of version"
                + " v2");
  }

  @Test
  void givenALendingToItselfInAReleaseBuiltByHand_whenResolved_thenItLendsToNobodyAndTheNote() {
    // Arrange: the loader refuses a lending to itself, so only a release built past it holds one
    Lending itself = lending("v2", entry(HR, LENDER, "read_headcount"));
    List<Airlock> loads =
        List.of(
            lender(lending("v2", entry(PLANNING, BORROWER, "read_headcount"))),
            airlock(BORROWER, airlockIn(PLANNING)));
    Release release = byHand(release(loads, versions()), itself);
    List<Airlock> airlocks = List.of(lender(itself), airlock(BORROWER, airlockIn(PLANNING)));

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert: the lender is no borrower of its own, so the entry finds no airlock
    assertThat(resolved.live()).isEmpty();
    assertThat(resolved.notes())
        .containsExactly(
            "Airlock hr-contracts: spec.lending.to[0]: no airlock hr-contracts in space hr: it"
                + " lends to nobody");
  }

  static Stream<Arguments> specsNotMatchingTheirName() {
    return Stream.of(
        arguments(
            named(
                "hr-contracts-eu's, labelled eu-v2",
                chatVersion(EU, "eu-v2", List.of("read_headcount")))),
        arguments(named("hr-contracts' v2", chatVersion(LENDER, "v2", List.of("read_headcount")))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("specsNotMatchingTheirName")
  void givenASpecNotMatchingItsNameInAReleaseBuiltByHand_whenResolved_thenNothingAndTheNote(
      Spec spec) {
    // Arrange: the loader holds hr-contracts-eu-v2 to be hr-contracts-eu's v2, which the airlock
    // check and the label check each refuse alone; past the loader, each refuses what the other
    // lets through
    List<Airlock> airlocks =
        List.of(
            lender(lending("eu-v2", entry(PLANNING, BORROWER, "read_headcount"))),
            airlock(BORROWER, airlockIn(PLANNING)),
            airlock(EU, airlockIn(HR)));
    List<AirlockVersion> versions =
        Stream.concat(
                versions().stream(),
                Stream.of(version(EU_V2, chatVersion(EU, "v2", List.of("read_headcount")))))
            .toList();
    Release release = byHand(release(airlocks, versions), EU_V2, spec);

    // Act
    Resolved resolved = Lendings.resolve(LENDER, airlocks, release);

    // Assert
    assertThat(resolved.live()).isEmpty();
    assertThat(resolved.notes()).containsExactly(lendsNothing("eu-v2"));
  }

  @Test
  void givenIdsThatJoinAlikeWithAHyphen_whenTheirSecretsAreNamed_thenTheNamesDiffer() {
    // Arrange: a-b lending to c, and a lending to b-c
    Live first =
        new Live(HR, "a-b", "v1", Borrowed.AIRLOCK, PLANNING, "c", List.of("read_headcount"));
    Live second =
        new Live(HR, "a", "v1", Borrowed.AIRLOCK, PLANNING, "b-c", List.of("read_headcount"));

    // Act
    String firstName = first.secretName();
    String secondName = second.secretName();

    // Assert: an id holds no dot, so each name reads one way
    assertThat(firstName).isEqualTo("lending.a-b.c");
    assertThat(secondName).isEqualTo("lending.a.b-c");
  }

  /** hr, planning with workforce-cost, and finance, where another team may take an id. */
  private static List<Space> spaces() {
    return List.of(space(HR), space(PLANNING), space(FINANCE));
  }

  /**
   * hr-contracts' v1 still lists read_payroll, which v2 replaced with read_vacancies;
   * workforce-cost borrows read_headcount.
   */
  private static List<AirlockVersion> versions() {
    return List.of(
        version(
            "hr-contracts-v1",
            chatVersion(LENDER, "v1", List.of("read_headcount", "read_payroll"))),
        version(V2, chatVersion(LENDER, "v2", List.of("read_headcount", "read_vacancies"))),
        version(
            "workforce-cost-v1",
            chatVersion(BORROWER, "v1", List.of("estimate_cost", "hr-contracts/read_headcount"))));
  }

  /** {@link #versions()} and hr-contracts' connector minutes, which lists two tools of its own. */
  private static List<AirlockVersion> withConnector() {
    return Stream.concat(
            versions().stream(),
            Stream.of(version(MINUTES, connector(List.of("search_minutes", "read_minutes")))))
        .toList();
  }

  /**
   * hr-contracts' connector labelled minutes, listing {@code tools} of the tool server minutes:
   * none of a chat version's fields, which the loader refuses beside the block.
   */
  private static Spec connector(List<String> tools) {
    return new Spec(
        LENDER,
        "minutes",
        null,
        null,
        null,
        null,
        tools,
        null,
        List.of(),
        null,
        null,
        null,
        new Connector(TOOL_SERVER.id()));
  }

  private static List<AirlockVersion> replacing(String name, Spec spec) {
    return versions().stream()
        .map(v -> v.getMetadata().getName().equals(name) ? version(name, spec) : v)
        .toList();
  }

  private static Airlock lender(Lending lending) {
    return airlock(LENDER, withLending(airlockIn(HR), lending));
  }

  /** {@link #lender} defining the tool server its connector names. */
  private static Airlock lenderWithToolServer(Lending lending) {
    AirlockDocument.Spec spec = withLending(airlockIn(HR), lending);
    return airlock(
        LENDER,
        new AirlockDocument.Spec(
            spec.space(),
            spec.displayName(),
            spec.description(),
            spec.access(),
            spec.llms(),
            spec.dataSources(),
            spec.conversations(),
            spec.lending(),
            List.of(TOOL_SERVER)));
  }

  /** The note of a lending version that cannot lend, whatever the reason. */
  private static String lendsNothing(String label) {
    return "Airlock hr-contracts: spec.lending.version "
        + label
        + " is no chat version or connector of it that is served and no draft: it lends nothing";
  }

  private static Lending lending(String version, Borrower... to) {
    return new Lending(version, List.of(to));
  }

  private static Borrower entry(String space, String airlock, String... tools) {
    return new Borrower(space, airlock, List.of(tools));
  }

  /** The release of hr, the lender's space. */
  private static Release release(List<Airlock> airlocks, List<AirlockVersion> versions) {
    return release(spaces(), airlocks, versions);
  }

  private static Release release(
      List<Space> spaces, List<Airlock> airlocks, List<AirlockVersion> versions) {
    return Release.of(HR, GLOBAL, spaces, airlocks, versions, EGRESS, CROSS_REGION, OTLP, BACKEND);
  }

  /**
   * {@code loaded} with hr-contracts' block replaced by one no loader would serve: what this class
   * answers if a block ever gets past it.
   */
  private static Release byHand(Release loaded, Lending lending) {
    Configuration served = loaded.configuration();
    Map<String, AirlockDocument> airlocks = new LinkedHashMap<>(served.airlocks());
    AirlockDocument lender = airlocks.get(LENDER);
    airlocks.put(
        LENDER, new AirlockDocument(lender.metadata(), withLending(lender.spec(), lending)));
    return new Release(
        new Configuration(
            served.revision(),
            served.global(),
            served.spaces(),
            airlocks,
            served.airlockVersions()),
        loaded.problems());
  }

  /**
   * {@code loaded} with the version {@code name}'s spec replaced by one the loader refuses there.
   */
  private static Release byHand(Release loaded, String name, Spec spec) {
    Configuration served = loaded.configuration();
    Map<String, AirlockVersionDocument> versions = new LinkedHashMap<>(served.airlockVersions());
    versions.put(name, new AirlockVersionDocument(new Metadata(name), spec));
    return new Release(
        new Configuration(
            served.revision(), served.global(), served.spaces(), served.airlocks(), versions),
        loaded.problems());
  }
}
