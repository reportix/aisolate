package com.acme.planning.post_llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

import com.acme.planning.support.FakeAIsolateManager;
import com.reportix.aisolate.sdk.Answer;
import com.reportix.aisolate.sdk.Evidence;
import com.reportix.aisolate.sdk.Verdict;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class CostVerifierTest {

  private static final String NORA = "Nora Varga";
  private static final String LEO = "Leo Brandt";

  /** The HR airlock's tool, as the airlock pod names the evidence of a borrowed call. */
  private static final String LENT_TERMS = "hr-contracts/read_contract_terms";

  private static final String PASS =
      "every figure is from the contracts' terms the HR airlock lends or this airlock's own budget";

  private final CostVerifier verifier = new CostVerifier();

  @Test
  void givenABorrowedSalaryAndAnOwnBudget_whenVerified_thenPass() {
    // Arrange: the Executive's pay summed from the terms the HR airlock lent, its budget read here
    String grounded =
        grounding(
            List.of(
                computed(
                    "f1",
                    "520,000 EUR",
                    term("235,000 EUR", "ev-1", NORA, "salary_eur"),
                    term("55,000 EUR", "ev-1", NORA, "bonus_eur"),
                    term("190,000 EUR", "ev-1", LEO, "salary_eur"),
                    term("40,000 EUR", "ev-1", LEO, "bonus_eur")),
                figure("f2", budget("540,000 EUR", "ev-2"))),
            List.of());

    // Act
    Verdict verdict =
        verify(
            grounded,
            Evidence.borrowed("ev-1", LENT_TERMS, terms()),
            new Evidence("ev-2", "read_budget", budgets()));

    // Assert
    assertThat(verdict).isEqualTo(Verdict.pass(PASS));
  }

  @Test
  void givenASalaryFromNoBorrowedEvidence_whenVerified_thenFailNamingIt() {
    // Arrange: a tool of this airlock's own, named like the HR airlock's, returned the contracts'
    // rows; the HR team lent nothing
    String grounded =
        grounding(
            List.of(figure("f1", term("235,000 EUR", "ev-1", NORA, "salary_eur"))), List.of());

    // Act
    Verdict verdict =
        verify(
            grounded,
            new Evidence("ev-1", "read_contract_terms", terms()),
            new Evidence("ev-2", "read_budget", budgets()));

    // Assert
    assertThat(verdict)
        .isEqualTo(
            Verdict.fail(
                "235,000 EUR is a term of the contracts: it must come from the read_contract_terms"
                    + " the HR airlock lends, not from this airlock's own read_contract_terms"));
  }

  // Borrowed is told by lendingAirlock, never by a tool's name: an own tool named like the lent
  // one, either way the airlock pod writes a borrowed name, is no borrowed evidence; nor is another
  // tool of the HR airlock.
  static Stream<Arguments> notTheLentTerms() {
    return Stream.of(
        argumentSet(
            "an own tool named as the borrowed one",
            new Evidence("ev-1", LENT_TERMS, terms()),
            "this airlock's own hr-contracts/read_contract_terms"),
        argumentSet(
            "an own tool named as the model is offered the borrowed one",
            new Evidence("ev-1", "hr-contracts__read_contract_terms", terms()),
            "this airlock's own hr-contracts__read_contract_terms"),
        argumentSet(
            "a borrowed tool of another name",
            Evidence.borrowed("ev-1", "hr-contracts/read_payroll", terms()),
            "hr-contracts/read_payroll"));
  }

  @ParameterizedTest
  @MethodSource("notTheLentTerms")
  void givenSalaryEvidenceNotFromTheLentTool_whenVerified_thenFail(Evidence terms, String origin) {
    // Arrange
    String grounded =
        grounding(
            List.of(figure("f1", term("235,000 EUR", "ev-1", NORA, "salary_eur"))), List.of());

    // Act
    Verdict verdict = verify(grounded, terms);

    // Assert
    assertThat(verdict)
        .isEqualTo(
            Verdict.fail(
                "235,000 EUR is a term of the contracts: it must come from the read_contract_terms"
                    + " the HR airlock lends, not from "
                    + origin));
  }

  // The budget's cell wherever the answer cites it: as a figure, as an operand of one, in a table.
  static Stream<Arguments> borrowedBudgets() {
    Map<String, Object> borrowed = budget("540,000 EUR", "ev-2");
    return Stream.of(
        argumentSet("a figure", grounding(List.of(figure("f1", borrowed)), List.of())),
        argumentSet(
            "an operand",
            grounding(
                List.of(
                    computed(
                        "f1",
                        "315,000 EUR",
                        borrowed,
                        term("235,000 EUR", "ev-1", NORA, "salary_eur"))),
                List.of())),
        argumentSet("a table's cell", grounding(List.of(), List.of(table(borrowed)))));
  }

  @ParameterizedTest
  @MethodSource("borrowedBudgets")
  void givenABudgetFromABorrowedEvidence_whenVerified_thenFail(String grounded) {
    // Arrange: another airlock lent a read_budget; the budget is this airlock's own to read
    Evidence[] evidence = {
      Evidence.borrowed("ev-1", LENT_TERMS, terms()),
      Evidence.borrowed("ev-2", "finance-plans/read_budget", budgets())
    };

    // Act
    Verdict verdict = verify(grounded, evidence);

    // Assert
    assertThat(verdict)
        .isEqualTo(
            Verdict.fail(
                "540,000 EUR is a budget: it must come from this airlock's own read_budget, not"
                    + " from finance-plans/read_budget"));
  }

  @Test
  void givenNoGrounding_whenVerified_thenNothingToCheck() {
    // Arrange
    Answer answer =
        new Answer(
            "I don't know.", List.of(), "What does Engineering cost against its budget?", "");

    // Act
    Verdict verdict = verifier.verify(answer, List.of(), new FakeAIsolateManager());

    // Assert
    assertThat(verdict).isEqualTo(Verdict.pass("no figure to check"));
  }

  @Test
  void givenOnlyAnUnsourcedFigure_whenVerified_thenNothingToCheck() {
    // Arrange: a number the model typed cites no cell; grounding flags it, not this verifier
    String grounded =
        grounding(
            List.of(object("id", "u1", "display", "500,000", "status", "unsourced")), List.of());

    // Act
    Verdict verdict = verify(grounded, Evidence.borrowed("ev-1", LENT_TERMS, terms()));

    // Assert
    assertThat(verdict).isEqualTo(Verdict.pass("no figure to check"));
  }

  static Stream<Arguments> unclassified() {
    return Stream.of(
        argumentSet("evidence the exchange does not hold", (Object) null),
        argumentSet(
            "passages",
            new Evidence(
                "ev-3",
                "PlanningNotes",
                json(List.of(object("title", "Hiring plan", "section", "2026", "body", "...."))))),
        argumentSet(
            "another entity's rows",
            new Evidence(
                "ev-3",
                "read_invoices",
                json(
                    object(
                        "entity",
                        "clients.invoices",
                        "row_count",
                        1,
                        "columns",
                        List.of("number", "amount_eur"),
                        "rows",
                        List.of(object("number", "INV-031", "amount_eur", 45000)))))));
  }

  @ParameterizedTest
  @MethodSource("unclassified")
  void givenAFigureFromEvidenceOfNeitherKind_whenVerified_thenFailNamingIt(Evidence other) {
    // Arrange: the figure cites ev-3, which holds neither the contracts' terms nor a budget
    String grounded =
        grounding(
            List.of(
                figure(
                    "f1",
                    object(
                        "evidence",
                        "ev-3",
                        "entity",
                        "clients.invoices",
                        "column",
                        "amount_eur",
                        "row_key",
                        "5",
                        "unit",
                        "EUR",
                        "display",
                        "45,000 EUR"))),
            List.of());
    Stream<Evidence> held =
        Stream.of(
            Evidence.borrowed("ev-1", LENT_TERMS, terms()),
            new Evidence("ev-2", "read_budget", budgets()));

    // Act
    Verdict verdict =
        verify(grounded, Stream.concat(held, Stream.ofNullable(other)).toArray(Evidence[]::new));

    // Assert
    assertThat(verdict)
        .isEqualTo(
            Verdict.fail(
                "45,000 EUR comes from ev-3, which holds neither the contracts' terms nor a"
                    + " budget"));
  }

  /** The verdict on an answer about the Executive's cost, with this grounding and evidence. */
  private Verdict verify(String grounded, Evidence... evidence) {
    return verifier.verify(
        new Answer(
            "The answer.",
            List.of(),
            "What does the Executive cost against its personnel budget?",
            grounded),
        List.of(evidence),
        new FakeAIsolateManager());
  }

  /**
   * The HR airlock's read_contract_terms as its tool server returns it: the contracts of the
   * Executive department, one row per employee.
   */
  private static String terms() {
    return json(
        object(
            "entity",
            "hr.contract_terms",
            "row_count",
            2,
            "columns",
            List.of("employee", "department", "salary_eur", "bonus_eur"),
            "rows",
            List.of(
                object(
                    "employee",
                    NORA,
                    "department",
                    "Executive",
                    "salary_eur",
                    235000,
                    "bonus_eur",
                    55000),
                object(
                    "employee",
                    LEO,
                    "department",
                    "Executive",
                    "salary_eur",
                    190000,
                    "bonus_eur",
                    40000)),
            "labels",
            object(
                "row_key",
                "employee",
                "subject",
                "employee",
                "units",
                object("salary_eur", "EUR", "bonus_eur", "EUR"),
                "function",
                null)));
  }

  /** This airlock's read_budget as the tool server returns it: the Executive's personnel budget. */
  private static String budgets() {
    return json(
        object(
            "entity",
            "finance.budgets",
            "row_count",
            1,
            "columns",
            List.of("budget_id", "department", "year", "category", "budget_eur"),
            "rows",
            List.of(
                object(
                    "budget_id",
                    1,
                    "department",
                    "Executive",
                    "year",
                    "2026",
                    "category",
                    "personnel",
                    "budget_eur",
                    540000)),
            "labels",
            object(
                "row_key",
                "budget_id",
                "subject",
                "department",
                "period",
                "year",
                "units",
                object("budget_eur", "EUR"),
                "function",
                null)));
  }

  /** A cited cell of one employee's contract terms, as the airlock writes its source. */
  private static Map<String, Object> term(
      String display, String evidence, String employee, String column) {
    return object(
        "evidence",
        evidence,
        "entity",
        "hr.contract_terms",
        "column",
        column,
        "row_key",
        employee,
        "subject",
        employee,
        "unit",
        "EUR",
        "display",
        display);
  }

  /** The cited cell of the Executive's personnel budget. */
  private static Map<String, Object> budget(String display, String evidence) {
    return object(
        "evidence",
        evidence,
        "entity",
        "finance.budgets",
        "column",
        "budget_eur",
        "row_key",
        "1",
        "subject",
        "Executive",
        "period",
        "2026",
        "unit",
        "EUR",
        "display",
        display);
  }

  private static Map<String, Object> figure(String id, Map<String, Object> source) {
    return object(
        "id", id, "display", source.get("display"), "status", "sourced", "source", source);
  }

  @SafeVarargs
  private static Map<String, Object> computed(
      String id, String display, Map<String, Object>... operands) {
    return object(
        "id",
        id,
        "display",
        display,
        "status",
        "computed",
        "computed",
        object("op", "sum", "of", List.of(operands)));
  }

  @SafeVarargs
  private static Map<String, Object> table(Map<String, Object>... sources) {
    List<List<Object>> rows =
        Stream.of(sources)
            .map(source ->
                List.<Object>of(
                    object(
                        "display", source.get("display"), "status", "sourced", "source", source)))
            .toList();
    return object("id", "t1", "status", "sourced", "rows", rows);
  }

  private static String grounding(List<?> figures, List<?> tables) {
    return json(object("figures", figures, "tables", tables));
  }

  // The SDK reads JSON and does not write it: these two build the fixtures' text.

  private static Map<String, Object> object(Object... pairs) {
    Map<String, Object> members = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      members.put((String) pairs[i], pairs[i + 1]);
    }
    return members;
  }

  private static String json(Object value) {
    return switch (value) {
      case Map<?, ?> map ->
          map.entrySet().stream()
              .map(member -> json(member.getKey()) + ":" + json(member.getValue()))
              .collect(Collectors.joining(",", "{", "}"));
      case List<?> list ->
          list.stream().map(CostVerifierTest::json).collect(Collectors.joining(",", "[", "]"));
      case String text -> '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
      case null, default -> String.valueOf(value);
    };
  }

  // A grounding AIsolate would never write still gets a verdict: the Python twin gives the same.
  static Stream<Arguments> malformedGroundings() {
    return Stream.of(
        argumentSet("not an object", "[]", Verdict.pass("no figure to check")),
        argumentSet(
            "figures that are no list", "{\"figures\": 3}", Verdict.pass("no figure to check")),
        argumentSet(
            "a figure without display citing evidence the exchange lacks",
            "{\"figures\": [{\"source\": {\"evidence\": \"ev-9\"}}]}",
            Verdict.fail(
                "null comes from ev-9, which holds neither the contracts' terms nor a budget")),
        argumentSet(
            "a table whose cell is a string",
            "{\"tables\": [{\"rows\": [[\"cell\"]]}]}",
            Verdict.pass("no figure to check")));
  }

  @ParameterizedTest
  @MethodSource("malformedGroundings")
  void givenAMalformedGrounding_whenVerified_thenAVerdict(String grounded, Verdict expected) {
    // Arrange
    Evidence terms = Evidence.borrowed("ev-1", LENT_TERMS, terms());

    // Act
    Verdict verdict = verify(grounded, terms);

    // Assert
    assertThat(verdict).isEqualTo(expected);
  }
}
