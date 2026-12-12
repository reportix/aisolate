package com.reportix.aisolate.backend.domain.lending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.lending.LendingState.Lent;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.BorrowedTool;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the backend works out as lent, from its own rows: an entry lends when its airlock's block
 * names it and the block's version can lend, and it lends the entry's tools that version lists. The
 * lenders are saved through the repository, so each block is read back as the definition stores it;
 * the versions are written by SQL, each of the kind a case names.
 */
@SpringBootTest(classes = BackendApplication.class)
// A database of its own: what is lent is read across the install, and another class's lending
// would reach these answers.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_lending_state")
class LendingStateIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final List<String> BOTH = List.of("read_contract_terms", "read_payroll");

  private static final List<String> PAYROLL = List.of("read_payroll");

  private static final Creator DEVELOPER = new Creator("jasmine", "Jasmine");

  @Autowired LendingState lending;
  @Autowired AirlockRepository airlocks;
  @Autowired AirlockVersionRepository versions;
  @Autowired JdbcClient db;

  /** What the version the block names is. */
  enum Kind {
    DEVELOPERS,
    GATEWAY,
    CONNECTOR,
    DRAFT,
    AWAITING_APPROVAL,
    PUBLISHED,
    STOPPED,
    INVALID
  }

  static Stream<Arguments> lendingVersions() {
    List<Map.Entry<String, List<String>>> bothEntries =
        List.of(Map.entry("workforce-cost", BOTH), Map.entry("budget", PAYROLL));
    List<Map.Entry<String, List<String>>> none = List.of();
    return Stream.of(
        arguments(
            named("a developer's chat version with code", Kind.DEVELOPERS),
            "v2",
            BOTH,
            bothEntries),
        arguments(named("the block naming no such version", Kind.DEVELOPERS), "v9", BOTH, none),
        // Listing the tools, so that only being a gateway keeps it from lending.
        arguments(named("a gateway", Kind.GATEWAY), "v2", BOTH, none),
        arguments(named("a built draft", Kind.DRAFT), "v2", BOTH, none),
        arguments(
            named("a built version awaiting approval", Kind.AWAITING_APPROVAL), "v2", BOTH, none),
        arguments(named("a published built version", Kind.PUBLISHED), "v2", BOTH, bothEntries),
        arguments(named("a stopped built version", Kind.STOPPED), "v2", BOTH, none),
        arguments(named("an Invalid built version", Kind.INVALID), "v2", BOTH, none),
        // read_payroll is the version's no more: the first entry keeps the other tool, the second
        // is left with none and lends nothing.
        arguments(
            named("an entry tool the version does not list", Kind.DEVELOPERS),
            "v2",
            List.of("read_contract_terms"),
            List.of(Map.entry("workforce-cost", List.of("read_contract_terms")))));
  }

  @ParameterizedTest
  @MethodSource("lendingVersions")
  void givenALendingAndAVersion_whenWhatIsLentIsAsked_thenOnlyAVersionThatCanLendLends(
      Kind kind, String named, List<String> listed, List<Map.Entry<String, List<String>>> lends) {
    // Arrange: every case's block is the same, two entries; only the version it names differs
    String s = suffix();
    String lender = "hr-contracts-" + s;
    lender(
        "hr-" + s,
        lender,
        new LendingFormDTO(
            named,
            List.of(
                new LendingFormDTO.Borrower("planning-" + s, "workforce-cost-" + s, BOTH),
                new LendingFormDTO.Borrower("planning-" + s, "budget-" + s, PAYROLL))));
    lendingVersion(lender, kind, listed);

    // Act
    List<Lent> lent = lending.lent().stream().filter(l -> l.lender().equals(lender)).toList();
    Map<String, List<String>> lentToWorkforceCost =
        lending.lentTo("planning-" + s, "workforce-cost-" + s);

    // Assert: the entries in the block's order, each with the tools it still lends
    assertThat(lent)
        .containsExactlyElementsOf(
            lends.stream()
                .map(e ->
                    new Lent(
                        "hr-" + s,
                        lender,
                        named,
                        "planning-" + s,
                        e.getKey() + "-" + s,
                        e.getValue(),
                        Borrowed.AIRLOCK))
                .toList());
    Map<String, List<String>> expected = new LinkedHashMap<>();
    lends.stream()
        .filter(e -> e.getKey().equals("workforce-cost"))
        .forEach(e -> expected.put(lender, e.getValue()));
    assertThat(lentToWorkforceCost).isEqualTo(expected);
  }

  static Stream<Arguments> givenEachKindOfLendingVersion_whenLent_thenItsKind() {
    return Stream.of(
        arguments(named("a chat version", Kind.DEVELOPERS), List.of(Borrowed.AIRLOCK), true, true),
        // It lends as a chat version does, and borrows nothing
        arguments(named("a connector", Kind.CONNECTOR), List.of(Borrowed.CONNECTOR), true, false),
        arguments(named("a gateway", Kind.GATEWAY), List.of(), false, false),
        // It borrows for its testers, and lends to nobody
        arguments(named("a built draft", Kind.DRAFT), List.of(), false, true));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenEachKindOfLendingVersion_whenLent_thenItsKind(
      Kind kind, List<String> kinds, boolean canLend, boolean runsChat) {
    // Arrange: the block names v2, which lists both tools, and lends them to workforce-cost
    String s = suffix();
    String lender = "hr-contracts-" + s;
    lender(
        "hr-" + s,
        lender,
        new LendingFormDTO(
            "v2",
            List.of(new LendingFormDTO.Borrower("planning-" + s, "workforce-cost-" + s, BOTH))));
    lendingVersion(lender, kind, BOTH);
    Function<String, Row> byName = name -> versions.find(lender, name).orElse(null);
    Row v2 = byName.apply("v2");

    // Act
    List<Lent> lent = lending.lent().stream().filter(l -> l.lender().equals(lender)).toList();
    Set<String> connectors = lending.connectorsLendingTo("planning-" + s, "workforce-cost-" + s);

    // Assert: the kind as borrowed.json names it, the tools whatever the kind; the lender among
    // the connectors lending to workforce-cost when its lending version is one
    assertThat(lent).extracting(Lent::kind).isEqualTo(kinds);
    assertThat(connectors)
        .isEqualTo(kinds.contains(Borrowed.CONNECTOR) ? Set.of(lender) : Set.of());
    assertThat(lent).allSatisfy(each -> assertThat(each.tools()).isEqualTo(BOTH));
    assertThat(LendingState.canLend(v2, byName)).isEqualTo(canLend);
    assertThat(LendingState.runsChat(v2, byName).isPresent()).isEqualTo(runsChat);
  }

  @Test
  void givenAnEntryNamingAnotherSpace_whenLentToIsAsked_thenNothingForTheSameIdHere() {
    // Arrange: the lending names workforce-cost in planning; an airlock of that id lives in sales,
    // as when an id is freed and taken by another team
    String s = suffix();
    String lender = "hr-contracts-" + s;
    lender(
        "hr-" + s,
        lender,
        new LendingFormDTO(
            "v1",
            List.of(
                new LendingFormDTO.Borrower(
                    "planning-" + s, "workforce-cost-" + s, List.of("read_contract_terms")))));
    developersVersion(lender, "v1", BOTH, false, false);
    lender("sales-" + s, "workforce-cost-" + s, null);

    // Act
    Map<String, List<String>> inSales = lending.lentTo("sales-" + s, "workforce-cost-" + s);
    Map<String, List<String>> inPlanning = lending.lentTo("planning-" + s, "workforce-cost-" + s);

    // Assert: the entry lends, to the space it names alone
    assertThat(inSales).isEmpty();
    assertThat(inPlanning).containsExactly(entry(lender, List.of("read_contract_terms")));
  }

  @Test
  void givenAnAirlockNamingItself_whenLentToIsAsked_thenNothing() {
    // Arrange: the save refuses such an entry; one that got past it lends to nobody. The second
    // entry shows the block lends otherwise.
    String s = suffix();
    String lender = "hr-contracts-" + s;
    lender(
        "hr-" + s,
        lender,
        new LendingFormDTO(
            "v1",
            List.of(
                new LendingFormDTO.Borrower("hr-" + s, lender, List.of("read_contract_terms")),
                new LendingFormDTO.Borrower(
                    "planning-" + s, "workforce-cost-" + s, List.of("read_contract_terms")))));
    developersVersion(lender, "v1", BOTH, false, false);

    // Act
    Map<String, List<String>> toItself = lending.lentTo("hr-" + s, lender);
    List<Lent> lent = lending.lent().stream().filter(l -> l.lender().equals(lender)).toList();

    // Assert
    assertThat(toItself).isEmpty();
    assertThat(lent).extracting(Lent::borrower).containsExactly("workforce-cost-" + s);
  }

  @Test
  void givenTwoLenders_whenLentToIsAsked_thenEachWithItsTools() {
    // Arrange: hr-contracts lends to another borrower besides, which stays out of the answer
    String s = suffix();
    String contracts = "hr-contracts-" + s;
    String budget = "budget-" + s;
    lender(
        "hr-" + s,
        contracts,
        new LendingFormDTO(
            "v1",
            List.of(
                new LendingFormDTO.Borrower(
                    "planning-" + s, "workforce-cost-" + s, List.of("read_contract_terms")),
                new LendingFormDTO.Borrower(
                    "planning-" + s, "sales-forecast-" + s, List.of("read_payroll")))));
    developersVersion(contracts, "v1", BOTH, false, false);
    lender(
        "finance-" + s,
        budget,
        new LendingFormDTO(
            "v1",
            List.of(
                new LendingFormDTO.Borrower(
                    "planning-" + s,
                    "workforce-cost-" + s,
                    List.of("read_budget", "read_forecast")))));
    developersVersion(budget, "v1", List.of("read_budget", "read_forecast"), false, false);

    // Act
    Map<String, List<String>> lent = lending.lentTo("planning-" + s, "workforce-cost-" + s);

    // Assert: by lending airlock, each with the tools its own entry lends
    assertThat(lent)
        .containsExactly(
            entry(budget, List.of("read_budget", "read_forecast")),
            entry(contracts, List.of("read_contract_terms")));
  }

  @Test
  void givenALendingVersionThatBorrows_whenWhatIsLentIsAsked_thenItsOwnToolAlone() {
    // Arrange: v1 lists its own read_contract_terms and a tool it borrows from budget, and the
    // entry names both. The save refuses such an entry; one that got past it lends no borrowed
    // tool, which would lend it onward.
    String s = suffix();
    String lender = "hr-contracts-" + s;
    String borrowed = "budget-" + s + "/read_budget";
    lender(
        "hr-" + s,
        lender,
        new LendingFormDTO(
            "v1",
            List.of(
                new LendingFormDTO.Borrower(
                    "planning-" + s,
                    "workforce-cost-" + s,
                    List.of("read_contract_terms", borrowed)))));
    developersVersion(lender, "v1", List.of("read_contract_terms", borrowed), false, false);

    // Act
    List<Lent> lent = lending.lent().stream().filter(l -> l.lender().equals(lender)).toList();
    Map<String, List<String>> lentTo = lending.lentTo("planning-" + s, "workforce-cost-" + s);

    // Assert
    assertThat(lent)
        .containsExactly(
            new Lent(
                "hr-" + s,
                lender,
                "v1",
                "planning-" + s,
                "workforce-cost-" + s,
                List.of("read_contract_terms"),
                Borrowed.AIRLOCK));
    assertThat(lentTo).containsExactly(entry(lender, List.of("read_contract_terms")));
  }

  /** Ids of this test alone: the class's database holds every test's airlocks. */
  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  /** An airlock of that space, saved as a developer's save leaves it, with its block or none. */
  private void lender(String space, String id, LendingFormDTO block) {
    db.sql("INSERT INTO spaces (id, name) VALUES (?, ?) ON CONFLICT (id) DO NOTHING")
        .params(space, space)
        .update();
    airlocks.insert(
        space,
        new AirlockFormDTO(
            id, null, null, null, List.of("*"), null, null, null, null, null, block, null),
        DEVELOPER);
  }

  /**
   * The version v2 of the kind, beside the developer's v1 a built version follows: v1 opened, with
   * code that publishes both tools.
   */
  private void lendingVersion(String airlock, Kind kind, List<String> tools) {
    developersVersion(airlock, "v1", BOTH, false, true);
    switch (kind) {
      case DEVELOPERS -> developersVersion(airlock, "v2", tools, false, false);
      case GATEWAY -> developersVersion(airlock, "v2", tools, true, false);
      case CONNECTOR -> connector(airlock, tools);
      case DRAFT -> builtVersion(airlock, tools, "draft", null);
      case AWAITING_APPROVAL -> builtVersion(airlock, tools, "awaiting_approval", null);
      case PUBLISHED -> builtVersion(airlock, tools, "published", null);
      case STOPPED -> builtVersion(airlock, tools, "stopped", null);
      case INVALID -> builtVersion(airlock, tools, "published", "the tool read_payroll is gone");
    }
  }

  /**
   * A developer's version with code that publishes the tools it lists as its own, or a gateway's. A
   * borrowed tool it lists is the lending airlock's, never its code's.
   */
  private void developersVersion(
      String airlock, String version, List<String> tools, boolean gateway, boolean opened) {
    String published =
        JSON.writeValueAsString(
            tools.stream()
                .filter(tool -> !BorrowedTool.isBorrowed(tool))
                .map(tool -> Map.of("name", tool))
                .toList());
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition, jar_digest, jar_size,"
                + " jar_tools, jar_handlers, jar_rules, jar_language, opened) VALUES (?, ?,"
                + " ?::jsonb, ?, 1, ?::jsonb, '[]'::jsonb, '[]'::jsonb, 'java', ?)")
        .params(
            airlock,
            version,
            definition(tools, gateway),
            "sha256:" + airlock + "-" + version,
            published,
            opened)
        .update();
  }

  /**
   * A connector v2 offering those tools, as the AIsolate UI saves it, with no code. It names the
   * tool server archive, which its airlock, as {@link #lender} inserts it, does not define: {@code
   * LendingState} never reads an airlock's tool servers.
   */
  private void connector(String airlock, List<String> tools) {
    ObjectNode definition = JSON.createObjectNode();
    definition.putObject("connector").put("tool_server", "archive");
    tools.forEach(definition.putArray("tools")::add);
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition) VALUES (?, 'v2',"
                + " ?::jsonb)")
        .params(airlock, JSON.writeValueAsString(definition))
        .update();
  }

  /** A version built from v1, its tools a builder's choice among v1's; testers while a draft. */
  private void builtVersion(String airlock, List<String> tools, String state, String invalid) {
    boolean draft = state.equals("draft") || state.equals("awaiting_approval");
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                + " state, testers, invalid_reason, running_since) VALUES (?, 'v2', ?::jsonb, 'v1',"
                + " 'builder@example.com', ?, ?::jsonb, ?, now())")
        .params(
            airlock,
            definition(tools, false),
            state,
            draft ? "[\"builder@example.com\"]" : null,
            invalid)
        .update();
  }

  /**
   * A chat version's definition with those tools, or a gateway's, which lists them all the same.
   */
  private static String definition(List<String> tools, boolean gateway) {
    ObjectNode definition = JSON.createObjectNode().put("llm", "granite");
    tools.forEach(definition.putArray("tools")::add);
    if (gateway) {
      definition.putObject("gateway").putArray("models").add("granite");
    }
    return JSON.writeValueAsString(definition);
  }
}
