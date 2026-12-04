import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { TraceSummary } from "@/lib/trace";
import { TraceTable } from "../TraceTable";

const NOW = new Date("2026-10-19T15:00:00Z");

const trace: TraceSummary = {
  id: 1042,
  ts: "2026-10-18T09:11:57.000Z",
  event: "exchange",
  space: "acme",
  airlock: "hr",
  version: "v1",
  trace_id: "4bf92f3577b34da6a3ce929d0e0e4736",
  user: "eric@example.com",
  outcome: "answered",
  reason: null,
  status: null,
  model: "granite",
  model_calls: 2,
  tool_calls: 1,
  input_tokens: 1840,
  output_tokens: 212,
  duration_ms: 3400,
};

const table = (traces: TraceSummary[]) =>
  renderToStaticMarkup(createElement(TraceTable, { traces, now: NOW }));

describe("TraceTable", () => {
  it.each([
    ["answered", "Tool call: answered"],
    ["error", "Tool call: error"],
  ] as const)(
    "givenAToolCallThatIs%s_whenListed_thenItsOutcomeReadsAsTheAuditListsIt_%s",
    (outcome, said) => {
      // Arrange / Act: a call through the door, which no model answered
      const html = table([{ ...trace, event: "tool_call", outcome, model: null, model_calls: 0 }]);

      // Assert
      expect(html).toContain(`>${said}</span>`);
    },
  );

  it("givenAnExchange_whenListed_thenItsOutcomeIsItsWord", () => {
    // Arrange / Act
    const html = table([trace]);

    // Assert
    expect(html).toContain(">Answered</span>");
  });
});
