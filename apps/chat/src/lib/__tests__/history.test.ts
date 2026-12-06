import { describe, expect, it } from "vitest";
import { reduce } from "../events";
import { messagesFrom, type AnswerDocument, type KeptExchange } from "../history";
import type { Message } from "../types";
import { elena, elenaDone } from "./grounding.fixture";

const ID = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10";

/** Elena's salary as the airlock keeps it: the JSON answer document a caller asking for JSON gets. */
const salary: AnswerDocument = {
  answer: "Your gross salary for 2026 is 78,000 EUR a year. You have 12 days of leave left.",
  dont_know: false,
  ...elena,
  evidence: [
    { id: "ev-1", source: "read_my_records", name: "hr.compensation", rows: 1, data_source: "hr" },
    { id: "ev-2", source: "read_my_records", name: "hr.leave", rows: 1, data_source: "hr" },
  ],
  tool_errors: [],
  verification: {
    verified: false,
    verdicts: [
      { name: "PayPolicy", verdict: "PASS" },
      { name: "LeaveRules", verdict: "WARN" },
    ],
  },
  revision: "2026.12.1",
  trace_id: "0af7651916cd43dd8448eb211c80319c",
};

/** A conversation as the airlock reads it back, oldest first: kept, not kept, unreadable. */
const READ: { id: string; exchanges: KeptExchange[]; next_cursor: string | null } = {
  id: ID,
  exchanges: [
    {
      position: 1,
      at: "2026-12-03T10:15:30.123Z",
      version: "v1",
      trace_id: "0af7651916cd43dd8448eb211c80319c",
      unreadable: false,
      question: "What is my gross salary?",
      answer: salary,
    },
    {
      position: 2,
      at: "2026-12-03T10:16:02Z",
      version: "v1",
      trace_id: null,
      unreadable: false,
      question: "And every payslip since 2019?",
      answer: null,
    },
    {
      position: 3,
      at: "2026-12-03T10:17:45Z",
      version: "v2",
      trace_id: null,
      unreadable: true,
      question: null,
      answer: null,
    },
  ],
  next_cursor: null,
};

const streaming = (): Message => ({
  id: "a1",
  role: "assistant",
  content: "",
  toolCalls: [],
  evidence: [],
  status: "streaming",
});

describe("messagesFrom", () => {
  it("givenAKeptAnswer_whenRead_thenItsGroundingIsWhatTheDoneEventGivesTheStream", () => {
    // Arrange
    const streamed = reduce(streaming(), elenaDone);
    // Act
    const [question, answer] = messagesFrom(READ.exchanges, ID);
    // Assert
    expect(question).toMatchObject({
      role: "user",
      content: "What is my gross salary?",
      status: "done",
    });
    expect(answer).toMatchObject({
      role: "assistant",
      content: salary.answer,
      status: "done",
      grounded: streamed.grounded,
      segments: streamed.segments,
      figures: streamed.figures,
      tables: streamed.tables,
      quotes: streamed.quotes,
      provenance: streamed.provenance,
      toolCalls: [],
    });
  });

  it("givenAKeptAnswer_whenRead_thenEachVerifiersVerdictIsItsVerdictLine", () => {
    // Act
    const [, answer] = messagesFrom(READ.exchanges, ID);
    // Assert
    expect(answer.verdicts).toEqual([
      { handler: "PayPolicy", status: "PASS" },
      { handler: "LeaveRules", status: "WARN" },
    ]);
  });

  it("givenAKeptAnswer_whenRead_thenItsEvidenceIsTheSummariesWithoutRows", () => {
    // Act
    const [, answer] = messagesFrom(READ.exchanges, ID);
    // Assert
    expect(answer.evidence).toStrictEqual(
      ["hr.compensation", "hr.leave"].map((entity, i) => ({
        id: `ev-${i + 1}`,
        call_id: "",
        tool: "read_my_records",
        entity,
        row_count: 1,
        columns: [],
        rule_version: "",
        rules: [],
        sql_hash: "",
      })),
    );
  });

  it("givenAnAnswerThatGatheredNoEvidence_whenRead_thenItIsUngroundedAsTheDoneEventSaysIt", () => {
    // Arrange
    const plain: AnswerDocument = {
      ...salary,
      answer: "Hello! Ask me about your pay or your leave.",
      segments: [{ text: "Hello! Ask me about your pay or your leave." }],
      figures: [],
      tables: [],
      quotes: [],
      provenance: { status: "no_figures", sourced: 0, computed: 0, unsourced: 0, mismatch: 0 },
      evidence: [],
    };
    // Act
    const [, answer] = messagesFrom([{ ...READ.exchanges[0], answer: plain }], ID);
    // Assert
    expect(answer.grounded).toBe(false);
  });

  it("givenTheHistorysToolErrors_whenOneHasNoCall_thenItIsUnavailable", () => {
    // Arrange: one borrowed tool not offered, and one borrowed call that failed
    const told: AnswerDocument = {
      ...salary,
      tool_errors: [
        { call_id: null, tool: "budget/read_budget", error: "not_lent" },
        { call_id: "call-1", tool: "hr-contracts/read_headcount", error: "lender_unreachable" },
        { call_id: null, tool: "hr-contracts/read_salaries", error: "lender_unreachable" },
      ],
    };
    // Act
    const [, answer] = messagesFrom([{ ...READ.exchanges[0], answer: told }], ID);
    // Assert
    expect(answer.unavailable).toEqual([
      { tool: "budget/read_budget", error: "not_lent" },
      { tool: "hr-contracts/read_salaries", error: "lender_unreachable" },
    ]);
  });

  it("givenAKeptAnswerWithoutToolErrors_whenRead_thenNothingIsUnavailable", () => {
    // Act
    const [, answer] = messagesFrom(READ.exchanges, ID);
    // Assert
    expect(answer).not.toHaveProperty("unavailable");
  });

  it("givenAnAnswerThatWasNotKept_whenRead_thenTheQuestionAndThatItWasNotKept", () => {
    // Act
    const [, , question, answer] = messagesFrom(READ.exchanges, ID);
    // Assert
    expect([question.role, question.content]).toEqual(["user", "And every payslip since 2019?"]);
    expect([answer.role, answer.content, answer.status]).toEqual([
      "assistant",
      "This answer was not kept.",
      "done",
    ]);
  });

  it("givenAnUnreadableExchange_whenRead_thenBothMessagesSaySo", () => {
    // Act
    const [question, answer] = messagesFrom(READ.exchanges, ID).slice(4);
    // Assert
    expect([question.role, question.content]).toEqual([
      "user",
      "This exchange can no longer be read.",
    ]);
    expect([answer.role, answer.content]).toEqual([
      "assistant",
      "This exchange can no longer be read.",
    ]);
  });

  it("givenTheSameConversationReadTwice_whenMapped_thenItsMessageIdsAreStableAndUniqueToIt", () => {
    // Act
    const first = messagesFrom(READ.exchanges, ID).map((m) => m.id);
    const again = messagesFrom(READ.exchanges, ID).map((m) => m.id);
    const other = messagesFrom(READ.exchanges, "other-conversation").map((m) => m.id);
    // Assert
    expect(again).toEqual(first);
    expect(new Set(first).size).toBe(6);
    expect(first.filter((id) => other.includes(id))).toEqual([]);
  });
});
