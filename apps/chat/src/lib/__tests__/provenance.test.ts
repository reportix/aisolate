import { describe, expect, it } from "vitest";
import {
  answerMarkdown,
  callLabel,
  callWords,
  citedEvidence,
  computedWords,
  contextOf,
  figureCard,
  groundingOf,
  heading,
  numericColumns,
  plainReason,
  quoteCard,
  sourceRows,
  ownTitle,
  tableCard,
  unavailableLines,
} from "../provenance";
import type { Evidence, Grounding, Message, Quote, ToolError } from "../types";
import { markAverage, outsideHeadcount } from "./answers.fixture";
import { elena, figures, quotes, topTwo } from "./grounding.fixture";

describe("groundingOf", () => {
  it("givenAFinalEventWithSegments_whenRead_thenSegmentsFiguresAndProvenanceKept", () => {
    // Arrange
    const event = { type: "done", grounded: true, ...elena };

    // Act
    const grounding = groundingOf(event);

    // Assert
    expect(grounding).toEqual(elena);
  });

  it("givenAFinalEventWithATableAndAQuote_whenRead_thenBothKept", () => {
    // Arrange
    const event = {
      segments: [{ table: "t1" }, { quote: "q1" }],
      figures: [],
      tables: [topTwo],
      quotes: [quotes.quoted],
    };

    // Act
    const grounding = groundingOf(event);

    // Assert
    expect(grounding).toEqual(event);
  });

  it.each([
    ["NoSegments", { figures: elena.figures }],
    ["ASegmentNamingNoFigure", { segments: [{ figure: "f9" }], figures: elena.figures }],
    [
      "AFigureWithAnUnknownStatus",
      { segments: [], figures: [{ id: "f1", display: "1", status: "ok" }] },
    ],
    ["SegmentsThatAreNotAList", { segments: "Your salary is 78,000", figures: [] }],
    ["ASegmentNamingNoTable", { segments: [{ table: "t9" }], figures: [], tables: [topTwo] }],
    [
      "ASegmentNamingNoQuote",
      { segments: [{ quote: "q9" }], figures: [], quotes: [quotes.quoted] },
    ],
    [
      "ATableCellWithAnUnknownStatus",
      {
        segments: [{ table: "t1" }],
        figures: [],
        tables: [{ ...topTwo, rows: [[{ display: "1", status: "ok" }]] }],
      },
    ],
  ])("givenFinalEventWith%s_whenRead_thenNothingKeptSoTheTextRendersAsBefore", (_, event) => {
    // Arrange / Act
    const grounding = groundingOf(event);

    // Assert
    expect(grounding).toEqual({});
  });
});

describe("answerMarkdown", () => {
  it("givenModelTextCarryingAFigureMark_whenJoined_thenOnlyTheAirlocksFiguresAreMarked", () => {
    // Arrange: the model tries to pass its own text off as figure 0
    const grounding = {
      segments: [{ text: "Bonus \uE000f0\uE001, salary " }, { figure: "f1" }],
      figures: [figures.sourced],
    };

    // Act
    const markdown = answerMarkdown(grounding);

    // Assert
    expect(markdown).toBe("Bonus f0, salary \uE000f0\uE001");
  });

  it.each([
    [
      "InQuotationMarks",
      'The letter says: "provide a complete list of related parties".',
      "The letter says: \uE000q0\uE001.",
    ],
    [
      "WithoutQuotationMarks",
      "We provide a complete list of related parties.",
      "We provide a complete list of related parties.",
    ],
  ])("givenAQuotesWords%s_whenJoined_thenOnlyTheQuotedOnesAreItsMark", (_, text, expected) => {
    // Arrange: the airlock writes a placed quote into the text, its words in quotation marks
    const grounding = { segments: [{ text }], figures: [], quotes: [quotes.quoted] };

    // Act
    const markdown = answerMarkdown(grounding);

    // Assert
    expect(markdown).toBe(expected);
  });
});

describe("callWords", () => {
  it.each([
    ["eq", "overdue", "Invoices where status is overdue"],
    ["ne", "paid", "Invoices where status is not paid"],
    ["neq", "paid", "Invoices where status is not paid"],
    ["gt", 1000, "Invoices where status is above 1000"],
    ["gte", 1000, "Invoices where status is at least 1000"],
    ["lt", 1000, "Invoices where status is below 1000"],
    ["lte", 1000, "Invoices where status is at most 1000"],
    ["in", ["open", "overdue"], "Invoices where status is one of open, overdue"],
    ["contains", "due", "Invoices where status contains due"],
    ["between", "x", "Invoices"],
  ])("givenAFilterWithOp %s_whenWorded_thenPlainWords", (op, value, expected) => {
    // Arrange
    const call = {
      tool: "read_records",
      args: { entity: "clients.invoices", filters: [{ column: "status", op, value }] },
    };

    // Act
    const said = callWords(call);

    // Assert
    expect(said).toBe(expected);
  });

  it.each([
    [
      { function: "avg", column: "gross_salary", group_by: "department" },
      "Average gross salary per department",
    ],
    [{ function: "sum", column: "amount_eur" }, "Total amount (EUR)"],
    [{ function: "count", group_by: "client" }, "Number of invoices per client"],
  ])("givenAnAggregate %j_whenWorded_thenItsFunctionAndGroup", (args, expected) => {
    // Arrange
    const call = { tool: "aggregate_records", args: { entity: "clients.invoices", ...args } };

    // Act
    const said = callWords(call);

    // Assert
    expect(said).toBe(expected);
  });
});

describe("computedWords", () => {
  const of = (...displays: string[]) =>
    displays.map((display) => ({
      evidence: "ev-1",
      entity: "clients.invoices",
      column: "amount_eur",
      unit: "EUR",
      display,
    }));

  it.each([
    [
      "sum",
      of("45,000 EUR", "27,500 EUR", "17,500 EUR"),
      "Sum of 3 invoices: 45,000 + 27,500 + 17,500 EUR",
    ],
    ["average", of("30 EUR", "18 EUR"), "Average of 2 invoices: 30, 18 EUR"],
    ["subtract", of("30 EUR", "18 EUR"), "Difference: 30 − 18 EUR"],
    ["divide", of("30 EUR", "4 EUR"), "Ratio: 30 ÷ 4 EUR"],
    [
      "subtract",
      [
        {
          evidence: "ev-1",
          entity: "hr.leave",
          column: "entitlement_days",
          unit: "days",
          display: "30 days",
        },
        {
          evidence: "ev-1",
          entity: "hr.leave",
          column: "taken_days",
          unit: "days",
          display: "12 days",
        },
      ],
      "Difference: entitlement days 30 − taken days 12",
    ],
  ])("givenA %s_whenWorded_thenTheOperationWithItsInputs", (op, operands, expected) => {
    // Arrange
    const computed = { op, of: operands };

    // Act
    const said = computedWords(computed);

    // Assert
    expect(said).toBe(expected);
  });

  it("givenARanking_whenWorded_thenItsOrderAndColumn", () => {
    // Arrange
    const computed = {
      op: "top_n",
      n: 3,
      by: { evidence: "ev-3", entity: "clients.accounts", column: "contract_value_eur" },
    };

    // Act
    const said = computedWords(computed);

    // Assert
    expect(said).toBe("Top 3 accounts by contract value (EUR)");
  });
});

describe("plainReason", () => {
  const ctx = {
    call: () => undefined,
    number: (id: string) => (id === "ev-2" ? 1 : id === "ev-3" ? 2 : undefined),
    outside: () => null,
  };

  it.each([
    [
      "the row is about Eric Lindholm, not Leo Brandt",
      "the row is about Eric Lindholm, not Leo Brandt",
    ],
    ["ev-3 (hr.leave) has no column gross_salary", "leave has no column gross salary"],
    [
      "column iban of ev-2 is masked: it cannot be cited",
      "column iban of source 1 is masked: it cannot be cited",
    ],
    ["there is no evidence ev-9 in this exchange", "it points to data this answer never read"],
    ["r5 is a row of ev-3, not of ev-2", "the row is from source 2, not source 1"],
    [
      "the answer places {f2} but gives no reference for it",
      "the answer places a figure but gives no reference for it",
    ],
    [
      "the rows are out of order: Leo Brandt (r7) ranks before Nora Varga (r5)",
      "the rows are out of order: Leo Brandt ranks before Nora Varga",
    ],
  ])("givenTheReason %s_whenMadePlain_thenNoIdIsLeft", (reason, expected) => {
    // Arrange / Act
    const plain = plainReason(reason, ctx);

    // Assert
    expect(plain).toBe(expected);
  });
});

describe("figureCard", () => {
  const ctx = { call: () => undefined, number: () => undefined, outside: () => null };

  it.each([
    [undefined, "The model typed this instead of citing it."],
    ["typed in the text, not referenced", "The model typed this instead of citing it."],
    [
      "typed in the text, not referenced; ev-3 r4 drug holds the same value",
      "The model typed this instead of citing it. The records hold the same value.",
    ],
    [
      "typed in the text, not referenced; ev-4 r8 value holds the same value",
      "The model typed this instead of citing it. The records hold the same value.",
    ],
  ])(
    "givenAnUnsourcedFigureWithTheReason %s_whenCarded_thenItSaysTypedAndNeverAnId",
    (reason, expected) => {
      // Arrange
      const figure = { display: "Apixaban", status: "unsourced" as const, reason };

      // Act
      const card = figureCard(figure, ctx);

      // Assert
      expect(card).toBe(expected);
    },
  );
});

describe("an outside tool server's evidence", () => {
  // ev-9 is the rows or passages of the outside tool server "archive", lent through a connector.
  const ctx = {
    call: () => undefined,
    number: (id: string) => (id === "ev-9" ? 1 : 2),
    outside: (id: string) => (id === "ev-9" ? "archive" : null),
  };
  const VALUE =
    "The value is the outside tool server archive's: whom, when and unit were not checked.";
  const VALUES =
    "Its values are the outside tool server archive's: whom, when and unit were not checked.";

  it("given_a_figure_of_outside_rows_when_carded_then_the_note", () => {
    // Arrange
    const figure = {
      display: "42",
      status: "sourced" as const,
      source: { evidence: "ev-9", entity: "planning.headcount", column: "planned" },
    };

    // Act
    const card = figureCard(figure, ctx);

    // Assert
    expect(card).toBe(`From headcount · planned. ${VALUE}`);
  });

  it.each<[string, string, string]>([
    // Every operand is the server's: Decision 11's words
    ["all_outside", "ev-9", VALUES],
    // The governed operand of ev-2 is AIsolate's own, never the server's: the note claims some alone
    [
      "mixed_with_a_governed_one",
      "ev-2",
      "Some of its values are the outside tool server archive's: whom, when and unit were not checked.",
    ],
  ])(
    "given_a_computed_figure_with_an_outside_operand_%s_when_carded_then_the_note",
    (_, other, note) => {
      // Arrange: the first operand from `other`, the second from the outside rows
      const figure = {
        display: "12",
        status: "computed" as const,
        computed: {
          op: "subtract",
          of: [
            { evidence: other, column: "granted", value: "30" },
            { evidence: "ev-9", column: "taken", value: "18" },
          ],
        },
      };

      // Act
      const card = figureCard(figure, ctx);

      // Assert
      expect(card).toBe(`Difference: granted 30 − taken 18. ${note}`);
    },
  );

  it.each<[string, () => string, string]>([
    [
      "figure",
      () =>
        figureCard(
          {
            display: "42",
            status: "mismatch",
            reason: "the row has no such concept",
            source: { evidence: "ev-9", entity: "planning.headcount", column: "planned" },
          },
          ctx,
        ),
      "This doesn't match its source: the row has no such concept.",
    ],
    [
      "table",
      () =>
        tableCard(
          { ...topTwo, evidence: "ev-9", status: "mismatch", reason: "the rows are out of order" },
          ctx,
        ),
      "This table doesn't match its source: the rows are out of order.",
    ],
  ])(
    "given_a_mismatched_%s_over_outside_evidence_when_carded_then_its_source_is_the_servers_answer",
    (_, card, said) => {
      // Arrange / Act: "The value is the server's" would read as vouching for the mismatched value
      const shown = card();

      // Assert
      expect(shown).toBe(
        `${said} Its source is the outside tool server archive's answer: whom, when and unit were not checked.`,
      );
    },
  );

  it("given_a_mismatched_computation_over_outside_and_governed_evidence_when_carded_then_part_of_its_source", () => {
    // Arrange: the governed operand of ev-2 is AIsolate's own, never the server's answer
    const figure = {
      display: "12",
      status: "mismatch" as const,
      reason: "the row has no such concept",
      computed: {
        op: "subtract",
        of: [
          { evidence: "ev-2", column: "granted", value: "30" },
          { evidence: "ev-9", column: "taken", value: "18" },
        ],
      },
    };

    // Act
    const card = figureCard(figure, ctx);

    // Assert
    expect(card).toBe(
      "This doesn't match its source: the row has no such concept. Part of its source is the outside tool server archive's answer: whom, when and unit were not checked.",
    );
  });

  it("given_a_computed_figure_over_two_outside_tool_servers_when_carded_then_both_are_named", () => {
    // Arrange: ev-8 is the rows of a second outside tool server, "records"
    const two = { ...ctx, outside: (id: string) => (id === "ev-8" ? "records" : ctx.outside(id)) };
    const figure = {
      display: "12",
      status: "computed" as const,
      computed: {
        op: "subtract",
        of: [
          { evidence: "ev-9", column: "granted", value: "30" },
          { evidence: "ev-8", column: "taken", value: "18" },
        ],
      },
    };

    // Act
    const card = figureCard(figure, two);

    // Assert
    expect(card).toBe(
      "Difference: granted 30 − taken 18. Its values are the outside tool servers archive's and records's: whom, when and unit were not checked.",
    );
  });

  it.each<[string, (id: string) => string | null, string]>([
    // Both operands are the servers': each server named, its answer among theirs
    [
      "two_outside_tool_servers",
      (id) => (id === "ev-8" ? "records" : ctx.outside(id)),
      "Its sources are the outside tool servers archive's and records's answers",
    ],
    // ev-2 stays governed: part of the source is the two servers' answers, never all of it
    [
      "two_outside_tool_servers_and_a_governed_operand",
      (id) => (id === "ev-8" ? "records" : ctx.outside(id)),
      "Part of its source is the outside tool servers archive's and records's answers",
    ],
  ])(
    "given_a_mismatched_computation_over_%s_when_carded_then_whose_answers_its_source_is",
    (shape, outside, said) => {
      // Arrange
      const of = [
        { evidence: "ev-9", column: "granted", value: "30" },
        { evidence: "ev-8", column: "taken", value: "18" },
        ...(shape.endsWith("governed_operand")
          ? [{ evidence: "ev-2", column: "carried", value: "2" }]
          : []),
      ];
      const figure = {
        display: "12",
        status: "mismatch" as const,
        reason: "the row has no such concept",
        computed: { op: "subtract", of },
      };

      // Act
      const card = figureCard(figure, { ...ctx, outside });

      // Assert
      expect(card).toBe(
        `This doesn't match its source: the row has no such concept. ${said}: whom, when and unit were not checked.`,
      );
    },
  );

  it("given_a_table_of_outside_rows_when_carded_then_the_note", () => {
    // Arrange
    const table = { ...topTwo, evidence: "ev-9" };

    // Act
    const card = tableCard(table, ctx);

    // Assert
    expect(card).toBe(`Rows of income. ${VALUES}`);
  });

  it.each<[string, Partial<Quote>, string]>([
    ["quoted", { status: "quoted" }, "Quoted from the outside tool server archive's answer"],
    [
      "not_in_it",
      { status: "mismatch", reason: "these words are not in ev-9, passage 1" },
      "These words aren't in the outside tool server archive's answer",
    ],
    [
      "a_mismatch_without_a_reason",
      { status: "mismatch", reason: undefined },
      "These words aren't in the outside tool server archive's answer",
    ],
  ])(
    "given_a_quote_of_outside_passages_%s_when_carded_then_the_tool_servers_answer",
    (_, over, said) => {
      // Arrange: a tool's passage has no title and no section
      const quote: Quote = {
        id: "q1",
        status: "quoted",
        evidence: "ev-9",
        index: 1,
        text: "the plan holds 42 people",
        ...over,
      };

      // Act
      const card = quoteCard(quote, ctx);

      // Assert
      expect(card).toBe(said);
    },
  );

  it.each<[string, () => string]>([
    ["figure", () => figureCard(figures.sourced, ctx)],
    ["computed_figure", () => figureCard(figures.computed, ctx)],
    ["table", () => tableCard(topTwo, ctx)],
    ["quote", () => quoteCard(quotes.quoted, ctx)],
  ])("given_a_governed_%s_when_carded_then_no_note", (_, card) => {
    // Arrange / Act
    const said = card();

    // Assert
    expect(said).not.toContain("outside");
    expect(said).not.toContain("not checked");
  });

  it.each<[string, Partial<Evidence>, Partial<Message>, string]>([
    ["rows", {}, {}, "2 rows · outside tool server archive"],
    ["one_row", { row_count: 1 }, {}, "1 row · outside tool server archive"],
    [
      "passages",
      { columns: [] },
      {
        segments: [{ quote: "q1" }],
        figures: [],
        quotes: [{ id: "q1", status: "quoted", evidence: "ev-1", index: 1, text: "42 people" }],
      },
      "2 passages · outside tool server archive",
    ],
  ])("given_outside_%s_when_listed_then_the_tool_server", (_, ev, grounding, detail) => {
    // Arrange
    const [, message] = outsideHeadcount;
    const read = {
      ...message,
      ...grounding,
      evidence: [{ ...message.evidence[0], ...ev }],
    };

    // Act
    const [row] = sourceRows(read, ["ev-1"]);

    // Assert
    expect([row.label, row.detail]).toEqual(["Headcount", detail]);
  });

  it("given_outside_rows_when_the_context_is_asked_then_the_tool_servers_id", () => {
    // Arrange
    const [, message] = outsideHeadcount;
    const governed = { ...message.evidence[0], id: "ev-2", outside: false };
    const ctxOf = contextOf(
      sourceRows({ ...message, evidence: [...message.evidence, governed] }, []),
    );

    // Act
    const said = [ctxOf.outside("ev-1"), ctxOf.outside("ev-2"), ctxOf.outside("ev-3")];

    // Assert
    expect(said).toEqual(["archive", null, null]);
  });

  it.each([
    ["undefined", undefined],
    ["null", null],
    ["empty", ""],
  ])(
    "given_outside_evidence_whose_tool_server_id_is_%s_when_carded_and_listed_then_an_outside_tool_server",
    (_, dataSource) => {
      // Arrange: no id to name, which is no reason to say less than that the evidence is outside
      const [, message] = outsideHeadcount;
      const read = { ...message, evidence: [{ ...message.evidence[0], data_source: dataSource }] };
      const rows = sourceRows(read, ["ev-1"]);
      const ctxOf = contextOf(rows);
      const quote: Quote = { id: "q1", status: "quoted", evidence: "ev-1", index: 1, text: "42" };
      const mismatch = { ...quote, status: "mismatch" as const, reason: undefined };
      const [figure] = message.figures ?? [];

      // Act
      const said = [
        figureCard(figure, ctxOf),
        figureCard({ ...figure, status: "mismatch", reason: "no such row" }, ctxOf),
        quoteCard(quote, ctxOf),
        quoteCard(mismatch, ctxOf),
        rows[0].detail,
      ];

      // Assert
      expect(said).toEqual([
        "From headcount · planned. The value is an outside tool server's: whom, when and unit were not checked.",
        "This doesn't match its source: no such row. Its source is an outside tool server's answer: whom, when and unit were not checked.",
        "Quoted from an outside tool server's answer",
        "These words aren't in an outside tool server's answer",
        "2 rows · outside tool server",
      ]);
    },
  );
});

describe("ownTitle", () => {
  it.each([
    [
      "Employment Contract John Doe (the asking user's own)",
      "John Doe",
      "Your employment contract",
    ],
    [
      "Employment Contract John Doe (the asking user's own)",
      undefined,
      "Your employment Contract John Doe",
    ],
    ["Employment Contract Jane Doe", "John Doe", "Employment Contract Jane Doe"],
  ])("givenTitle%s_whenOwnedBy%s_thenReadsAs%s", (title, user, expected) => {
    // Arrange

    // Act
    const read = ownTitle(title, user);

    // Assert
    expect(read).toBe(expected);
  });
});

describe("sourceRows", () => {
  it("givenCitedEvidenceAndAnUncitedCall_whenNumbered_thenCitedFirstThenTheRest", () => {
    // Arrange
    const [, message] = markAverage;
    const markdown = answerMarkdown(message as Grounding);

    // Act
    const rows = sourceRows(message, citedEvidence(markdown, message as Grounding));

    // Assert
    expect(rows.map((r) => [r.label, r.detail])).toEqual([
      ["Average gross salary per department where department is Sales", "1 row"],
      ["Your compensation", ""],
    ]);
  });

  it("givenOneFilterOnAPersonsName_whenListed_thenTheRowIsTheirs", () => {
    // Arrange: a read of someone else's row, which the rules let through empty
    const call = {
      id: "c1",
      tool: "read_records",
      args: { filters: [{ column: "employee", op: "ilike", value: "Jane Doe" }] },
      done: true,
    };
    const evidence = {
      id: "ev-1",
      call_id: "c1",
      tool: "read_records",
      entity: "hr.contract_terms",
      row_count: 0,
      columns: ["employee"],
      rule_version: "",
      rules: [],
      sql_hash: "",
    };
    const message = { ...markAverage[1], toolCalls: [call], evidence: [evidence] };

    // Act
    const [row] = sourceRows(message, []);

    // Assert
    expect([row.label, row.detail, row.none]).toEqual([
      "Jane Doe's contract terms",
      "nothing you may read",
      true,
    ]);
  });

  it("givenACallStillRunning_whenListed_thenItSaysSo", () => {
    // Arrange
    const message = { ...markAverage[1], status: "streaming" as const, evidence: [] };

    // Act
    const rows = sourceRows(message, []);

    // Assert
    expect(rows.map((r) => [r.detail, r.running])).toEqual([
      ["", true],
      ["", true],
    ]);
  });

  it.each([
    ["login_refused", "the login was refused"],
    ["unreachable", "could not be reached"],
    ["failed", "did not complete"],
    ["a_category_this_build_does_not_know", "did not complete"],
  ])("givenACallThatFailedWith_%s_whenListed_thenItIsMarkedFailed_%s", (error, why) => {
    // Arrange
    const message: Message = {
      id: "a1",
      role: "assistant",
      content: "I couldn't reach the data to answer this.",
      evidence: [],
      status: "done",
      toolCalls: [
        {
          id: "call-1",
          tool: "read_records",
          args: {
            entity: "hr.compensation",
            filters: [{ column: "full_name", op: "ilike", value: "elena" }],
          },
          done: true,
          error: error as ToolError,
        },
      ],
    };

    // Act
    const rows = sourceRows(message, []);

    // Assert
    expect(rows.map((r) => [r.label, r.detail, r.error])).toEqual([
      ["Compensation where full name contains elena", "", why],
    ]);
  });

  it.each([
    ["not_lent", "is not available to this assistant right now"],
    ["lender_unreachable", "could not be reached through its airlock"],
    ["limit", "reached the limit of calls you may make in a minute"],
    ["a_word_this_build_does_not_know", "did not complete"],
    ["constructor", "did not complete"],
  ])("givenTheWord_%s_whenRendered_thenItReadsAsDecided_%s", (error, why) => {
    // Arrange: a borrowed call that failed with the word, and a borrowed tool not offered for it
    const message: Message = {
      id: "a1",
      role: "assistant",
      content: "I couldn't reach the data to answer this.",
      evidence: [],
      status: "done",
      toolCalls: [
        {
          id: "call-1",
          tool: "hr-contracts/read_headcount",
          args: {},
          done: true,
          error: error as ToolError,
        },
      ],
      unavailable: [{ tool: "budget/read_budget", error: error as ToolError }],
    };

    // Act
    const rows = sourceRows(message, []);
    const lines = unavailableLines(message);

    // Assert
    expect(rows.map((r) => r.error)).toEqual([why]);
    expect(lines).toEqual([`budget/read_budget ${why}`]);
  });
});

describe("unavailableLines", () => {
  it("givenNoToolUnavailable_whenListed_thenNoLine", () => {
    // Arrange
    const [, message] = markAverage;

    // Act
    const lines = unavailableLines(message);

    // Assert
    expect(lines).toEqual([]);
  });
});

describe("callLabel", () => {
  it.each([
    ["NoArguments", {}, "read_my_records()"],
    [
      "TextAndNumbers",
      { order: "income desc", limit: 5 },
      "read_my_records(order: income desc, limit: 5)",
    ],
    [
      "AFilterList",
      { filters: [{ column: "amount", op: "gt", value: 1000 }] },
      'read_my_records(filters: [{"column":"amount","op":"gt","value":1000}])',
    ],
  ])("given%s_whenShown_thenTheToolAndEachArgument", (_, args, expected) => {
    // Arrange
    const call = { tool: "read_my_records", args };

    // Act
    const label = callLabel(call);

    // Assert
    expect(label).toBe(expected);
  });
});

describe("heading", () => {
  it.each([
    ["gross_salary", "Gross salary"],
    ["income", "Income"],
    ["amount_eur", "Amount (EUR)"],
  ])("givenColumn%s_whenAHead_thenSentenceCase", (column, expected) => {
    // Arrange / Act
    const head = heading(column);

    // Assert
    expect(head).toBe(expected);
  });
});

describe("numericColumns", () => {
  it("givenATableOfNamesAndAmounts_whenAligned_thenOnlyTheAmountsAreNumeric", () => {
    // Arrange
    const table = topTwo;

    // Act
    const numeric = numericColumns(table);

    // Assert
    expect(numeric).toEqual([false, true]);
  });
});
