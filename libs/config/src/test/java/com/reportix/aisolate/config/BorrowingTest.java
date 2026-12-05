package com.reportix.aisolate.config;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.config.Borrowing.Checked;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class BorrowingTest {

  /**
   * The one sentence of every face of "not lent": a developer must not tell from it whether the
   * other airlock exists, has the tool or lends it to someone else.
   */
  private static final String NOT_LENT =
      "spec.tools hr-contracts/read_headcount is not lent to this airlock";

  /** With {@code hr-contracts__} in front, the model's name is 64 characters, the longest taken. */
  private static final String TOOL_64 = "read_" + "x".repeat(45);

  private static final String TOOL_65 = TOOL_64 + "x";

  /**
   * As long as {@link #TOOL_64} in characters, one UTF-16 unit longer: its last character is
   * outside the Basic Multilingual Plane, a surrogate pair to {@code String.length()}.
   */
  private static final String TOOL_64_SUPPLEMENTARY =
      "read_" + "x".repeat(44) + Character.toString(0x1F4C8);

  static Stream<Arguments> versions() {
    return Stream.of(
        arguments(
            named(
                "a tool lent and listed", List.of("estimate_cost", "hr-contracts/read_headcount")),
            Map.of("hr-contracts", List.of("read_headcount")),
            8,
            inOrder(entry("hr-contracts", List.of("read_headcount"))),
            List.of()),
        // lent in the other order, airlocks and tools: the version's order is the one kept
        arguments(
            named(
                "two airlocks",
                List.of(
                    "estimate_cost",
                    "hr-contracts/read_headcount",
                    "budget/read_budget",
                    "hr-contracts/read_contracts")),
            inOrder(
                entry("budget", List.of("read_budget")),
                entry("hr-contracts", List.of("read_contracts", "read_headcount"))),
            8,
            inOrder(
                entry("hr-contracts", List.of("read_headcount", "read_contracts")),
                entry("budget", List.of("read_budget"))),
            List.of()),
        arguments(
            named("not lent: the airlock lends nothing", List.of("hr-contracts/read_headcount")),
            Map.of("budget", List.of("read_budget")),
            8,
            inOrder(),
            List.of(NOT_LENT)),
        arguments(
            named(
                "not lent: the airlock lends another tool", List.of("hr-contracts/read_headcount")),
            Map.of("hr-contracts", List.of("read_contracts")),
            8,
            inOrder(),
            List.of(NOT_LENT)),
        arguments(
            named(
                "not lent: another airlock lends the tool", List.of("hr-contracts/read_headcount")),
            Map.of("budget", List.of("read_headcount")),
            8,
            inOrder(),
            List.of(NOT_LENT)),
        arguments(
            named(
                "a model's name of 64 characters and one of 65",
                List.of("hr-contracts/" + TOOL_64, "hr-contracts/" + TOOL_65)),
            Map.of("hr-contracts", List.of(TOOL_64, TOOL_65)),
            8,
            inOrder(entry("hr-contracts", List.of(TOOL_64))),
            List.of(
                "spec.tools hr-contracts/"
                    + TOOL_65
                    + ": the model would see it as hr-contracts__"
                    + TOOL_65
                    + ", longer than 64 characters")),
        // 64 characters and 65 UTF-16 units: the length counts characters, so the name is told
        // for the character the models refuse, never as too long
        arguments(
            named(
                "a model's name of 64 characters, one outside the Basic Multilingual Plane",
                List.of("hr-contracts/" + TOOL_64_SUPPLEMENTARY)),
            Map.of("hr-contracts", List.of(TOOL_64_SUPPLEMENTARY)),
            8,
            inOrder(),
            List.of(
                "spec.tools hr-contracts/"
                    + TOOL_64_SUPPLEMENTARY
                    + ": the model would see it as hr-contracts__"
                    + TOOL_64_SUPPLEMENTARY
                    + ", which holds a character outside A-Z a-z 0-9 _ -")),
        // a dot is in MCP's grammar of a tool's name and outside the models'
        arguments(
            named("a dot in the tool's name", List.of("hr-contracts/read.headcount")),
            Map.of("hr-contracts", List.of("read.headcount")),
            8,
            inOrder(),
            List.of(
                "spec.tools hr-contracts/read.headcount: the model would see it as"
                    + " hr-contracts__read.headcount, which holds a character outside A-Z a-z 0-9 _"
                    + " -")),
        // the own tool listed after the borrowed one: an own tool is never refused here
        arguments(
            named(
                "an own tool of the model's name",
                List.of("hr-contracts/read_headcount", "hr-contracts__read_headcount")),
            Map.of("hr-contracts", List.of("read_headcount")),
            8,
            inOrder(),
            List.of(
                "spec.tools hr-contracts/read_headcount: the model would see it as"
                    + " hr-contracts__read_headcount, the name of another tool of this version")),
        // lender-2 lends nothing and still counts; lender-9 is past the limit, lent or not
        arguments(
            named(
                "nine airlocks, eight at most",
                List.of(
                    "lender-1/read_rows",
                    "lender-2/read_rows",
                    "lender-3/read_rows",
                    "lender-4/read_rows",
                    "lender-5/read_rows",
                    "lender-6/read_rows",
                    "lender-7/read_rows",
                    "lender-8/read_rows",
                    "lender-9/read_rows",
                    "lender-9/write_note",
                    "lender-3/read_notes")),
            Map.of(
                "lender-1", List.of("read_rows"),
                "lender-3", List.of("read_rows", "read_notes"),
                "lender-4", List.of("read_rows"),
                "lender-5", List.of("read_rows"),
                "lender-6", List.of("read_rows"),
                "lender-7", List.of("read_rows"),
                "lender-8", List.of("read_rows"),
                "lender-9", List.of("read_rows")),
            8,
            inOrder(
                entry("lender-1", List.of("read_rows")),
                entry("lender-3", List.of("read_rows", "read_notes")),
                entry("lender-4", List.of("read_rows")),
                entry("lender-5", List.of("read_rows")),
                entry("lender-6", List.of("read_rows")),
                entry("lender-7", List.of("read_rows")),
                entry("lender-8", List.of("read_rows"))),
            List.of(
                "spec.tools lender-2/read_rows is not lent to this airlock",
                "spec.tools lender-9/read_rows: this version borrows from more than 8 airlocks"
                    + " (platform.lending.maxAirlocks)",
                "spec.tools lender-9/write_note: this version borrows from more than 8 airlocks"
                    + " (platform.lending.maxAirlocks)")),
        arguments(
            named(
                "two airlocks, one at most",
                List.of("hr-contracts/read_headcount", "budget/read_budget")),
            Map.of("hr-contracts", List.of("read_headcount"), "budget", List.of("read_budget")),
            1,
            inOrder(entry("hr-contracts", List.of("read_headcount"))),
            List.of(
                "spec.tools budget/read_budget: this version borrows from more than 1 airlocks"
                    + " (platform.lending.maxAirlocks)")),
        arguments(
            named("no borrowed tool", List.of("estimate_cost")),
            Map.of("hr-contracts", List.of("read_headcount")),
            8,
            inOrder(),
            List.of()),
        arguments(
            named("no tool at all", List.of()),
            Map.of("hr-contracts", List.of("read_headcount")),
            8,
            inOrder(),
            List.of()),
        // the malformed name is the loader's, and takes no airlock's place under the limit
        arguments(
            named("a malformed name", List.of("hr-contracts/", "budget/read_budget")),
            Map.of("budget", List.of("read_budget")),
            1,
            inOrder(entry("budget", List.of("read_budget"))),
            List.of()),
        // a name listed twice is the loader's to refuse: here it is judged once
        arguments(
            named(
                "names listed twice",
                List.of(
                    "hr-contracts/read_headcount",
                    "budget/read_budget",
                    "hr-contracts/read_headcount",
                    "budget/read_budget")),
            Map.of("hr-contracts", List.of("read_headcount")),
            8,
            inOrder(entry("hr-contracts", List.of("read_headcount"))),
            List.of("spec.tools budget/read_budget is not lent to this airlock")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("versions")
  void givenAVersionsToolsAndWhatIsLent_whenChecked_thenTheAdmittedOnesAndOneSentenceForEachOther(
      List<String> tools,
      Map<String, ? extends Collection<String>> lent,
      int maxAirlocks,
      Map<String, List<String>> admitted,
      List<String> problems) {
    // Arrange: the row's tools, lendings and limit

    // Act
    Checked checked = Borrowing.check(tools, lent, maxAirlocks);

    // Assert
    assertThat(checked.admitted()).containsExactlyEntriesOf(admitted);
    assertThat(checked.problems()).containsExactlyElementsOf(problems);
  }

  /** A map that keeps its entries' order, for the order of the admitted airlocks to be checked. */
  @SafeVarargs
  private static Map<String, List<String>> inOrder(Map.Entry<String, List<String>>... entries) {
    Map<String, List<String>> map = new LinkedHashMap<>();
    for (Map.Entry<String, List<String>> entry : entries) {
      map.put(entry.getKey(), entry.getValue());
    }
    return map;
  }
}
