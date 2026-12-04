import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { gatewayAnswerDetail, gatewayRequestDetail } from "@/lib/__tests__/audit.fixture";
import type { GatewayLine } from "@/lib/audit";
import type { TraceDetail, TraceSummary } from "@/lib/trace";
import { GatewayCall } from "../TraceSteps";
import { TraceTable } from "../TraceTable";

const NOW = new Date("2026-12-04T12:00:00Z");

/** A gateway call as Monitoring lists it: its answer line, with its outcome and status. */
const answered: TraceSummary = {
  id: 2002,
  ts: "2026-12-04T09:30:14.002Z",
  event: "gateway_answer",
  space: "acme",
  airlock: "models",
  version: "v1",
  trace_id: "9f2c4e6a8b0d4f1e3a5c7e9b1d3f5a7c",
  user: "5f0c6a2e-8d4b-4e1a-9c3f-7b2d1e0a6c48",
  outcome: "answered",
  status: 200,
  reason: null,
  model: "qwen3.6:27b-q4_K_M",
  model_calls: null,
  tool_calls: null,
  input_tokens: 214,
  output_tokens: 38,
  duration_ms: 1657,
};

const list = (traces: TraceSummary[]) =>
  renderToStaticMarkup(createElement(TraceTable, { traces, now: NOW }));

describe("TraceTable lists a gateway call", () => {
  it.each<[TraceSummary["outcome"], string, string]>([
    ["answered", "Answered", "text-ok"],
    ["upstream_error", "Model server error", "text-error"],
    ["cut", "Cut at the answer limit", "text-warn"],
    ["aborted", "Caller left", "text-warn"],
    ["timeout", "Timed out", "text-error"],
    ["no_answer", "No answer recorded", "text-warn"],
  ])(
    "givenAGatewayCall_%s_whenListed_thenItsChipInTheAuditsWordsAndTone",
    (outcome, word, tone) => {
      // Arrange
      const row: TraceSummary =
        outcome === "no_answer"
          ? { ...answered, event: "gateway_request", outcome, status: null, duration_ms: null }
          : { ...answered, outcome };

      // Act
      const html = list([row]);

      // Assert
      expect(html).toMatch(new RegExp(`class="[^"]*${tone}[^"]*">${word}</span>`));
    },
  );

  it("givenAnAnsweredGatewayCall_whenListed_thenOneModelCallAndItsTokens", () => {
    // Arrange / Act
    const html = list([answered]);

    // Assert
    expect(html).toContain("gateway · 1 model call");
    expect(html).toContain(">252<");
    expect(html).not.toContain("0 model calls");
  });
});

const trace = (answer: GatewayLine | null): TraceDetail => ({
  trace_id: answered.trace_id!,
  event_id: 2001,
  event: gatewayRequestDetail.event,
  answer_event_id: answer ? 2002 : null,
  answer_event: answer,
  spans_status: "held",
  steps: [],
});

const call = (detail: TraceDetail) =>
  renderToStaticMarkup(createElement(GatewayCall, { detail })).replaceAll("&quot;", '"');

describe("GatewayCall shows the request with its answer beside it", () => {
  it("givenAnAnsweredCall_whenShown_thenTheRequestAndTheAnswerEachLinkedToItsEvent", () => {
    // Arrange / Act
    const html = call(trace(gatewayAnswerDetail.event));

    // Assert
    expect(html).toContain('href="/audit/2001"');
    expect(html).toContain('href="/audit/2002"');
    expect(html).toContain("Answered · status 200");
    expect(html).toContain('"text": "sealed"');
    expect(html).not.toContain("No answer recorded");
  });

  it("givenARequestWithoutAnAnswerLine_whenShown_thenNoAnswerRecorded", () => {
    // Arrange / Act
    const html = call(trace(null));

    // Assert
    expect(html).toContain('href="/audit/2001"');
    expect(html).toContain("No answer recorded");
    expect(html).not.toContain('href="/audit/2002"');
  });

  it("givenAnAnswerLineWithoutItsRequestLine_whenShown_thenNoRequestRecordedAndTheAnswerLinked", () => {
    // Arrange: the backend reads such a trace as its answer line alone, as its event
    const detail: TraceDetail = {
      ...trace(null),
      event_id: 2002,
      event: gatewayAnswerDetail.event,
    };

    // Act
    const html = call(detail);

    // Assert: the answer is the answer, never taken for the request
    expect(html).toContain("No request recorded");
    expect(html).toContain('href="/audit/2002"');
    expect(html).toContain("Answered · status 200");
    expect(html).not.toContain("No answer recorded");
    expect(html).not.toContain("0 messages");
    expect(html).not.toContain("0 bytes");
  });

  it("givenARequestLineWithoutItsCounts_whenShown_thenADashNotZero", () => {
    // Arrange: a line that holds no count says nothing of it
    const uncounted = {
      ...gatewayRequestDetail.event,
      message_count: undefined,
      request_bytes: undefined,
    };

    // Act
    const html = call({ ...trace(null), event: uncounted });

    // Assert
    expect(html).toContain("— messages");
    expect(html).toContain("— bytes");
  });
});
