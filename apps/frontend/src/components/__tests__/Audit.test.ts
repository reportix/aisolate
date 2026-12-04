import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { broken, detail, intact, sealedDetail, summary } from "@/lib/__tests__/audit.fixture";
import { AuditEventView } from "../AuditEvent";
import { AuditTable } from "../AuditTable";

const table = (events = [summary]) => renderToStaticMarkup(createElement(AuditTable, { events }));
const view = (chain = intact, d = detail) =>
  renderToStaticMarkup(createElement(AuditEventView, { detail: d, chain }));
// The markup escapes an apostrophe; a sentence is compared as the reader reads it.
const read = (html: string) => html.replaceAll("&#x27;", "'");

const SEALED =
  "Sealed with the asker's key. The question, the answer and each tool's arguments are not readable here.";

describe("AuditTable", () => {
  it("givenNoEvent_whenRendered_thenTheHeadsStayOverOneQuietRow", () => {
    // Arrange / Act
    const html = table([]);

    // Assert
    expect(html).toContain("Time (UTC)");
    expect(html).toContain("Tokens");
    expect(html).toContain("There are no audit events for these filters.");
  });

  it("givenAnEvent_whenRendered_thenItsTimeLinksToItAndItsFiguresAreBadges", () => {
    // Arrange / Act
    const html = table();

    // Assert
    expect(html).toContain('href="/audit/1042"');
    expect(html).toContain(">hr<");
    expect(html).toContain(">v1<");
    expect(html).toContain("2026-10-18 09:11<");
    expect(html).toContain("1 sourced");
    expect(html).toContain("1 unsourced");
    expect(html).not.toContain("0 computed");
    expect(html).toContain("1,840 / 212");
  });

  describe("the audit list has no question", () => {
    it("givenASummaryThatCarriesAQuestion_whenListed_thenItsRowLinkHasNoTitle", () => {
      // Arrange: a question on the summary, as before sealing, so that a list still reading one shows it
      const before = { ...summary, question: "What is my gross salary?" };

      // Act
      const html = table([before]);

      // Assert
      const link = html.match(/<a [^>]*>/)?.[0];
      expect(link).toContain('href="/audit/1042"');
      expect(link).not.toContain("title=");
      expect(html).not.toContain("What is my gross salary?");
    });
  });
});

describe("AuditEventView", () => {
  describe("a sealed event shows no text", () => {
    it("givenASealedEvent_whenRendered_thenOneSealedSectionAndItsKeyAndNoQuestionOrAnswer", () => {
      // Arrange / Act
      const html = read(view(intact, sealedDetail));
      const [, technical] = html.split("<details");

      // Assert
      expect(html).toContain(">Question and answer</h2>");
      expect(html).toContain(SEALED);
      expect(technical).toMatch(/>Sealing key<\/dt><dd[^>]*>(<span[^>]*>)+pk_00000000000000a1</);
      expect(html).not.toContain(">Question</h2>");
      expect(html).not.toContain(">Answer</h2>");
    });
  });

  describe("a sealed event names its tools without arguments", () => {
    it("givenASealedEvent_whenRendered_thenEachCallByItsNameAndRefusedWhereItHasAnError", () => {
      // Arrange / Act
      const html = view(intact, sealedDetail);

      // Assert
      expect(html).toContain("Each call the model made. Its arguments are sealed.");
      expect(html).toContain(">read_my_records</td>");
      expect(html).toContain(">read_records (refused)</td>");
      expect(html).not.toContain("read_my_records (refused)");
      expect(html).not.toContain("read_my_records(");
    });
  });

  describe("a clear event shows its text as before", () => {
    it.each([
      ["StoredBeforeSealing", detail],
      ["MarkedClear", { ...detail, event: { ...detail.event, text: "clear" as const } }],
    ])("givenAClearEvent_%s_whenRendered_thenItsQuestionAnswerAndCallWithItsArguments", (_, d) => {
      // Arrange / Act
      const html = view(intact, d);

      // Assert
      expect(html).toContain(">Question</h2>");
      expect(html).toContain("What is my gross salary?");
      expect(html).toContain(">Answer</h2>");
      expect(html).toContain("Your gross salary is ");
      expect(html).toContain("Each call the model made, with the arguments it ran with.");
      expect(html).toContain(">read_my_records(entity: hr.compensation)</td>");
      expect(html).not.toContain("Question and answer");
      expect(html).not.toContain("Sealing key");
    });
  });

  it("givenAGroundedAnswer_whenRendered_thenEachFigureQuoteAndTableCarriesItsMarker", () => {
    // Arrange / Act
    const html = view();

    // Assert
    expect(html).toContain("What is my gross salary?");
    expect(html).toContain('aria-label="78,000 EUR, sourced from hr.compensation"');
    expect(html).toContain("hr.compensation · gross_salary · 3");
    expect(html).toContain('aria-label="2026, unsourced"');
    expect(html).toContain('aria-label="Quoted from Pay policy · Salary"');
    expect(html).toContain("<q>paid in twelve parts</q>");
    expect(html).toContain("From read_my_records(entity: hr.compensation)");
  });

  it("givenTheEvent_whenRendered_thenToolsVerdictsTokensAndModelShow", () => {
    // Arrange / Act
    const html = view();

    // Assert
    expect(html).toContain("read_my_records(entity: hr.compensation)");
    expect(html).toContain("FigureVerifier: PASS");
    expect(html).toContain("ollama/qwen3.6:27b-q4_K_M");
    expect(html).toContain("1,840 / 212");
    expect(html).toContain("6.1 s");
  });

  it("givenTheEvent_whenRendered_thenItsIdsAndHashesSitInAClosedTechnicalDetailsPanel", () => {
    // Arrange / Act
    const html = view();
    const [shown, technical] = html.split("<details");

    // Assert
    expect(shown).toContain("Unchanged since it was recorded");
    expect(shown).not.toContain(detail.hash);
    expect(shown).not.toContain("Rows hash");
    expect(technical).not.toMatch(/^[^>]*\sopen/);
    expect(technical).toContain("Technical details");
    for (const value of [
      detail.hash,
      detail.event.client,
      detail.event.trace_id,
      "read_my_records: 5c1e9b0a4d7f",
    ]) {
      expect(technical).toContain(value);
    }
  });

  it.each([
    [intact, "Intact: 1,042 events, 1 to 1042", "text-ok"],
    [broken, "Broken at event 517", "text-error"],
  ])("givenTheChain_whenRendered_thenItsStatus %#", (chain, line, tone) => {
    // Arrange / Act
    const html = view(chain);

    // Assert
    expect(html).toContain(line);
    expect(html).toContain(tone);
  });

  it("givenARefusal_whenRendered_thenNothingAnsweredAndNoTool", () => {
    // Arrange
    const refusal = {
      ...detail,
      event: {
        ...detail.event,
        event: "refusal" as const,
        outcome: "refused" as const,
        reason: "role",
        answer: null,
        grounding: null,
        tools: [],
        model: null,
      },
    };

    // Act
    const html = view(intact, refusal);

    // Assert
    expect(html).toContain("Nothing was answered: refused · no listed role.");
    expect(html).toContain("No tool was called.");
  });

  describe("a tool call through the door", () => {
    const call = {
      ...detail,
      event: {
        ...detail.event,
        event: "tool_call" as const,
        question: undefined,
        answer: undefined,
        grounding: undefined,
        model: null,
        verifiers: [],
        evidence: [],
        text: "sealed" as const,
        tools: [
          {
            name: "read_my_records",
            data_source: "hr",
            rows: 3,
            rule_version: "1.7b2280eab4b5",
            rules: ["own-record"],
            sql_hash: "3f9a1c0d2b7e",
            rows_hash: "5c1e9b0a",
            error: null,
          },
        ],
      },
    };

    it("givenAToolCall_whenRendered_thenAToolCallSectionAndNoQuestionOrAnswer", () => {
      // Arrange / Act
      const html = read(view(intact, call));

      // Assert
      expect(html).toContain(">Tool call</h2>");
      for (const label of [
        "Tool",
        "Data source",
        "Rows",
        "Rule version",
        "Rules",
        "Statement hash",
        "Rows hash",
        "Error",
      ]) {
        expect(html).toContain(`>${label}</dt>`);
      }
      expect(html).toContain("3f9a1c0d2b7e");
      expect(html).toContain("own-record");
      expect(html).toContain("Arguments: sealed");
      expect(html).toContain(">Duration</dt>");
      expect(html).toContain(">Client</dt>");
      expect(html).toContain("Tool call: answered");
      expect(html).not.toContain(">Question</h2>");
      expect(html).not.toContain(">Answer</h2>");
      expect(html).not.toContain("Question and answer");
      expect(html).not.toContain(">Tools</h2>");
    });

    it("givenADoorRefusal_whenRendered_thenItSaysItWasRefusedAtTheToolsDoor", () => {
      // Arrange
      const refusal = {
        ...call,
        event: {
          ...call.event,
          event: "refusal" as const,
          outcome: "refused" as const,
          reason: "tool",
          question: null,
          tools: [],
        },
      };

      // Act
      const html = read(view(intact, refusal));

      // Assert
      expect(html).toContain("Refused at the tools' door");
      expect(html).not.toContain(">Question</h2>");
      expect(html).toContain("Refused · Tool not listed");
    });

    it.each([
      ["answered", "Tool call: answered"],
      ["error", "Tool call: error"],
    ] as const)(
      "givenAToolCallLineThatIs%s_whenListed_thenItsOutcomeCellReads_%s",
      (outcome, said) => {
        // Arrange / Act
        const html = table([{ ...summary, event: "tool_call", outcome }]);

        // Assert
        expect(html).toContain(`>${said}</td>`);
      },
    );
  });
});
