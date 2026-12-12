import { describe, expect, it } from "vitest";
import type { AuditLine } from "../audit";
import {
  type Step,
  type TraceDetail,
  detailsOf,
  duration,
  filtersSearch,
  gatewayIoOf,
  gatewayLinesOf,
  ioOf,
  rowsOf,
  spansMessage,
  stepsLabel,
  traceFiltersOf,
  tracesQuery,
} from "../trace";
import {
  connectorCallDetail,
  gatewayAnswer,
  gatewayAnswerDetail,
  gatewayRequest,
  gatewayRequestDetail,
  sealedDetail,
} from "./audit.fixture";

const step = (
  id: string,
  name: string,
  kind: string,
  start: number,
  children: Step[] = [],
  attributes: Record<string, unknown> = {},
): Step => ({
  id,
  name,
  kind,
  service: "aisolate-airlock",
  start_us: start,
  duration_us: 100,
  error: false,
  error_type: null,
  attributes,
  children,
});

// As the backend maps a Java airlock's spans: HTTP around the exchange, Spring AI's wrappers around
// the model calls and the tool call, the tool server's endpoint between the call and its query.
const java: Step[] = [
  step("http", "http post /v1/spaces/{spaceId}/airlocks/{airlockId}/chat", "http", 0, [
    step("ex", "exchange acme/hr", "exchange", 10, [
      step("adm", "admission", "admission", 20),
      step(
        "read",
        "Read HR documents",
        "handler",
        30,
        [step("emb", "embedding", "embedding", 35, [], { "aisolate.llm": "nomic" })],
        {
          "aisolate.handler": "HrDocuments",
          "aisolate.data_source": "hr",
        },
      ),
      step("cc", "spring_ai chat_client", "other", 40, [
        step("c1", "chat granite4.1:8b", "model", 50, [step("h1", "http post", "http", 51)], {
          "aisolate.llm": "granite",
        }),
        step(
          "t1",
          "tool read_records",
          "tool",
          60,
          [
            step("mcp", "http post /mcp", "mcp", 61, [
              step(
                "q1",
                "governed query read_records",
                "query",
                62,
                [step("s1", "sql hr", "sql", 63, [], { "aisolate.data_source": "hr" })],
                {
                  "aisolate.entity": "hr.compensation",
                },
              ),
            ]),
          ],
          { "aisolate.tool": "read_records", "aisolate.rows": 1 },
        ),
        step("c2", "chat granite4.1:8b", "model", 70, [], { "aisolate.llm": "granite" }),
      ]),
    ]),
  ]),
];

const event = {
  space: "acme",
  airlock: "hr",
  revision: "594b56a06935",
  outcome: "answered",
  reason: null,
  tools: [
    {
      name: "read_records",
      args: { entity: "hr.compensation", limit: 20 },
      data_source: "hr",
      rows: 1,
      rule_version: null,
      sql_hash: null,
      rows_hash: null,
    },
  ],
} as unknown as AuditLine;

describe("rowsOf", () => {
  it("givenAJavaTrace_whenRowsBuilt_thenTransportAndWrappersLeftOutAndModelCallsNumbered", () => {
    // Arrange / Act
    const rows = rowsOf(java);

    // Assert
    expect(rows.map((r) => [r.depth, r.label, r.look])).toEqual([
      [0, "Exchange acme/hr", "step"],
      [1, "Admission", "step"],
      [1, "Read HR documents", "data"],
      [2, "Embedding · nomic", "model"],
      [1, "Model call 1 · granite", "model"],
      [1, "Tool read_records", "tool"],
      [2, "Governed query", "tool"],
      [3, "SQL on hr", "data"],
      [1, "Model call 2 · granite", "model"],
    ]);
  });
});

describe("detailsOf", () => {
  it("givenAToolCall_whenDetailed_thenItsArgumentsAndDataSourceFromTheAuditAndItsEntityFromItsQuery", () => {
    // Arrange
    const rows = rowsOf(java);
    const tool = rows.findIndex((r) => r.label === "Tool read_records");

    // Act
    const details = detailsOf(rows, tool, event);

    // Assert
    expect(details.kind).toBe("Tool call");
    expect(details.facts).toEqual([
      ["Tool", "read_records"],
      ["Data source", "hr"],
      ["Entity", "hr.compensation"],
      ["Rows returned", "1"],
    ]);
    expect(JSON.parse(details.args!)).toEqual({ entity: "hr.compensation", limit: 20 });
  });

  it("givenTheExchange_whenDetailed_thenItsQuestionAndAnswerAsJsonFromTheAudit", () => {
    // Arrange
    const rows = rowsOf(java);
    const asked = {
      ...event,
      question: "What is my salary?",
      answer: "I don't know",
      outcome: "dont_know" as const,
    };

    // Act
    const { io } = detailsOf(rows, 0, asked);

    // Assert
    expect(JSON.parse(io!.inputs)).toEqual({ question: "What is my salary?" });
    expect(JSON.parse(io!.outputs)).toMatchObject({ answer: "I don't know", outcome: "dont_know" });
    expect(io!.note).toBe(
      "From the audit record; the trace itself holds no question, answer or rows.",
    );
  });

  it.each([
    ["Model call 1 · granite", "asks for read_records"],
    ["Model call 2 · granite", "the answer"],
  ])("givenTheModelCall_%s_whenDetailed_thenItsResultIs_%s", (label, result) => {
    // Arrange
    const rows = rowsOf(java);

    // Act
    const details = detailsOf(
      rows,
      rows.findIndex((r) => r.label === label),
      event,
    );

    // Assert
    expect(details.facts).toContainEqual(["Result", result]);
  });
});

describe("the exchange step of a sealed line says sealed", () => {
  it("givenASealedLine_whenItsExchangeIsShown_thenTheInputsSaySealedAndTheOutputsHoldNoAnswer", () => {
    // Arrange / Act
    const io = ioOf(sealedDetail.event);

    // Assert
    expect(JSON.parse(io.inputs)).toEqual({ text: "sealed" });
    expect(JSON.parse(io.outputs)).toEqual({
      outcome: "answered",
      figures: { sourced: 1, computed: 0, unsourced: 0, mismatch: 0 },
    });
    expect(io.note).toBe("From the audit record. Its question and answer are sealed.");
  });
});

describe("a request at the door is shown as its call, never as a question and an answer", () => {
  // A tool_call line: one call, no question, answer, model or figures
  const toolCall: AuditLine = {
    ...sealedDetail.event,
    event: "tool_call",
    outcome: "answered",
    reason: null,
    question: undefined,
    answer: undefined,
    figures: undefined,
    // Its one sealed part, the call's arguments
    sealed: { ...sealedDetail.event.sealed!, parts: { tools: [{ n: "bm9uY2U=", c: "Y2lwaGVy" }] } },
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
  };

  it("givenASealedToolCall_whenItsIoIsShown_thenItsCallWithItsArgumentsSealed", () => {
    // Arrange / Act
    const io = ioOf(toolCall);

    // Assert
    expect(JSON.parse(io.inputs)).toEqual({ tool: "read_my_records", arguments: "sealed" });
    expect(JSON.parse(io.outputs)).toEqual({ outcome: "answered", rows: 3 });
    expect(io.note).toBe("From the audit record. Its call's arguments are sealed.");
  });

  it("givenAToolCallInTheClear_whenItsIoIsShown_thenItsCallWithItsArguments", () => {
    // Arrange: a line stored before sealing, or opened
    const clear: AuditLine = {
      ...toolCall,
      text: "clear",
      sealed: undefined,
      tools: [{ ...toolCall.tools[0], args: { entity: "hr.compensation" } }],
    };

    // Act
    const io = ioOf(clear);

    // Assert
    expect(JSON.parse(io.inputs)).toEqual({
      tool: "read_my_records",
      arguments: { entity: "hr.compensation" },
    });
    expect(io.note).toBe("From the audit record; the trace itself holds no arguments or rows.");
  });

  it("givenASealedDoorRefusal_whenItsIoIsShown_thenTheRefusedCallAndNoQuestion", () => {
    // Arrange: a call refused for its tool, which never ran
    const refusal: AuditLine = {
      ...toolCall,
      event: "refusal",
      outcome: "refused",
      reason: "tool",
      question: null,
      tools: [{ ...toolCall.tools[0], name: "read_all_records", rows: null, data_source: null }],
    };

    // Act
    const io = ioOf(refusal);

    // Assert
    expect(JSON.parse(io.inputs)).toEqual({ tool: "read_all_records", arguments: "sealed" });
    expect(JSON.parse(io.outputs)).toEqual({ outcome: "refused", reason: "tool" });
    expect(io.note).not.toContain("question");
  });
});

describe("a connector's call is shown with its tool server, what it returned and its cut", () => {
  const line = connectorCallDetail.event;
  const tool = (over: Record<string, unknown>, outcome = "answered") =>
    ({ ...line, outcome, tools: [{ ...line.tools[0], ...over }] }) as AuditLine;

  it.each<[string, AuditLine, Record<string, unknown>]>([
    ["rows", line, { outcome: "answered", tool_server: "archive", rows: 3, truncated: false }],
    [
      "passages_cut",
      tool({ rows: null, passages: 2, truncated: true }),
      { outcome: "answered", tool_server: "archive", passages: 2, truncated: true },
    ],
    [
      "a_failure",
      tool(
        {
          args: null,
          rows: null,
          rows_hash: null,
          truncated: null,
          description_hash: null,
          error: "server_unreachable",
        },
        "error",
      ),
      { outcome: "error", tool_server: "archive", error: "server_unreachable" },
    ],
  ])("given_a_connectors_call_of_%s_when_its_io_is_shown_then_what_it_returned", (_, e, said) => {
    // Arrange / Act
    const io = ioOf(e);

    // Assert
    expect(JSON.parse(io.inputs)).toEqual({
      tool: "search_minutes",
      arguments: e.tools[0].args ?? null,
    });
    expect(JSON.parse(io.outputs)).toEqual(said);
  });

  it("given_a_connectors_tool_step_when_detailed_then_its_tool_server_passages_and_cut", () => {
    // Arrange: the connector's pod's spans, as docs/observability.md lists them
    const rows = rowsOf([
      step("l", "lending records/archive", "lending", 0, [
        step("x", "token exchange", "other", 10, [], { "aisolate.outcome": "exchanged" }),
        step("t", "tool search_minutes", "tool", 20, [], {
          "aisolate.tool": "search_minutes",
          "aisolate.tool_server": "archive",
          "aisolate.passages": "2",
          "aisolate.outcome": "answered",
        }),
      ]),
    ]);
    const tool = rows.findIndex((r) => r.label === "Tool search_minutes");
    const cut = {
      ...line,
      tools: [{ ...line.tools[0], rows: null, passages: 2, truncated: true }],
    };

    // Act
    const details = detailsOf(rows, tool, cut as AuditLine);

    // Assert
    expect(details.facts).toEqual([
      ["Tool", "search_minutes"],
      ["Tool server", "archive"],
      ["Data source", "archive"],
      ["Passages returned", "2"],
      ["Cut to the bounds", "yes"],
    ]);
  });

  it("given_a_step_the_connectors_line_does_not_record_when_detailed_then_no_tool_server", () => {
    // Arrange: a span without the tool server, of another call than the line's
    const rows = rowsOf([step("t", "tool read_budget", "tool", 0, [], { "aisolate.rows": 1 })]);

    // Act
    const details = detailsOf(rows, 0, line);

    // Assert
    expect(details.facts).toEqual([
      ["Tool", "read_budget"],
      ["Rows returned", "1"],
    ]);
  });

  it("given_a_borrowed_call_of_passages_when_detailed_then_its_passages_and_no_cut", () => {
    // Arrange: the borrowing exchange's span and entry, which record no cut and no tool server
    const rows = rowsOf([
      step("ex", "exchange planning/workforce-cost", "exchange", 0, [
        step("t", "tool archive/search_minutes", "tool", 10, [], {
          "aisolate.tool": "archive/search_minutes",
          "aisolate.lender": "archive",
          "aisolate.passages": "2",
        }),
      ]),
    ]);
    const exchange = {
      ...event,
      tools: [
        {
          name: "archive/search_minutes",
          args: { query: "headcount" },
          lender: { space: "records", airlock: "archive", version: "v1", kind: "connector" },
          data_source: "archive",
          rows: null,
          passages: 2,
          rule_version: null,
          sql_hash: null,
          rows_hash: null,
        },
      ],
    } as unknown as AuditLine;

    // Act
    const details = detailsOf(rows, 1, exchange);

    // Assert
    expect(details.facts).toEqual([
      ["Tool", "archive/search_minutes"],
      ["Data source", "archive"],
      ["Passages returned", "2"],
    ]);
  });
});

describe("spansMessage", () => {
  it.each([
    ["held", null],
    [
      "gone",
      "The trace store no longer holds this trace's steps: it keeps traces for a while only. The audit record is kept.",
    ],
    ["unavailable", "The trace store did not answer. Try again in a moment."],
  ] as const)("givenTheSpans_%s_whenShown_thenThePlainSentence", (status, message) => {
    // Arrange / Act
    const said = spansMessage(status);

    // Assert
    expect(said).toBe(message);
  });
});

describe("stepsLabel", () => {
  it.each([
    [{ event: "exchange", model_calls: 4, tool_calls: 3 }, "4 model calls · 3 tools"],
    [{ event: "exchange", model_calls: 1, tool_calls: 1 }, "1 model call · 1 tool"],
    [{ event: "refusal", model_calls: null, tool_calls: null }, "admission only"],
    // A gateway call is one model call, retried never; its tools are the caller's own.
    [{ event: "gateway_answer", model_calls: null, tool_calls: null }, "gateway · 1 model call"],
    [{ event: "gateway_request", model_calls: null, tool_calls: null }, "gateway · no answer"],
  ] as const)("givenTheCounts_%o_whenLabelled_then_%s", (t, label) => {
    // Arrange / Act
    const said = stepsLabel(t);

    // Assert
    expect(said).toBe(label);
  });
});

describe("duration", () => {
  it.each([
    [8_565_600, "8.57 s"],
    [9_500, "9.5 ms"],
    [3_000, "3 ms"],
    [40, "40 µs"],
  ])("givenMicroseconds_%d_whenShown_then_%s", (us, text) => {
    // Arrange / Act
    const said = duration(us);

    // Assert
    expect(said).toBe(text);
  });
});

describe("traceFiltersOf", () => {
  it.each([
    ["NoPeriod", "", "24h"],
    ["AKnownPeriod", "?period=7d", "7d"],
    ["AnUnknownPeriod", "?period=2y", "24h"],
    ["AnObjectsOwnName_constructor", "?period=constructor", "24h"],
    ["AnObjectsOwnName_toString", "?period=toString", "24h"],
  ])("givenTheAddress_%s_whenRead_thenItsPeriodOrTheLast24Hours", (_, search, period) => {
    // Arrange / Act
    const read = traceFiltersOf(search);

    // Assert
    expect(read.period).toBe(period);
  });
});

describe("tracesQuery", () => {
  it.each([
    [{ period: "24h" }, "?from=2026-10-18T10%3A00%3A00.000Z"],
    [{ space: "acme", airlock: " hr ", period: "all" }, "?space=acme&airlock=hr"],
  ] as const)("givenTheFilters_%o_whenQueried_then_%s", (filters, query) => {
    // Arrange
    const now = Date.parse("2026-10-19T10:00:00Z");

    // Act
    const q = tracesQuery(filters, now);

    // Assert
    expect(q).toBe(query);
  });
});

describe("the tracing filters keep no question", () => {
  it("givenAnAddressAndFiltersThatCarryAQuestion_whenReadAndWritten_thenNoQ", () => {
    // Arrange: as saved while Tracing still searched the questions, which GET /v1/traces no longer does
    const address = "?space=acme&q=salary&period=7d";
    const carried = { space: "acme", period: "7d" as const, q: "salary" };
    const now = Date.parse("2026-10-19T10:00:00Z");

    // Act
    const read = traceFiltersOf(address);
    const search = filtersSearch(carried);
    const query = tracesQuery(carried, now);

    // Assert
    expect(read).toEqual({ space: "acme", period: "7d" });
    expect(search).toBe("?space=acme&period=7d");
    expect(query).toBe("?space=acme&from=2026-10-12T10%3A00%3A00.000Z");
  });
});

describe("a gateway call's two lines from its trace", () => {
  const traced = (
    event: TraceDetail["event"],
    answer: TraceDetail["answer_event"],
  ): TraceDetail => ({
    trace_id: "9f2c4e6a8b0d4f1e3a5c7e9b1d3f5a7c",
    event_id: 2001,
    event,
    answer_event_id: answer ? 2002 : null,
    answer_event: answer,
    spans_status: "held",
    steps: [],
  });

  it("givenARequestLineWithItsAnswerLine_whenRead_thenEachInItsPlace", () => {
    // Arrange / Act
    const call = gatewayLinesOf(traced(gatewayRequestDetail.event, gatewayAnswerDetail.event));

    // Assert
    expect(call).toEqual({
      request: gatewayRequestDetail.event,
      requestId: 2001,
      answer: gatewayAnswerDetail.event,
      answerId: 2002,
    });
  });

  it("givenAnAnswerLineAlone_whenRead_thenItIsTheAnswerAndNoRequest", () => {
    // Arrange / Act: the backend gives the answer line as the trace's event
    const call = gatewayLinesOf(traced(gatewayAnswerDetail.event, null));

    // Assert
    expect(call).toEqual({
      request: null,
      requestId: null,
      answer: gatewayAnswerDetail.event,
      answerId: 2001,
    });
  });

  it("givenAnExchange_whenRead_thenNoGatewayCall", () => {
    // Arrange / Act / Assert
    expect(gatewayLinesOf(traced(sealedDetail.event, null))).toBeNull();
  });
});

describe("a gateway call's inputs and outputs", () => {
  it("givenASealedRequestAndItsSealedAnswer_whenShown_thenSealedAndTheAnswersOutcomeAndStatus", () => {
    // Arrange / Act
    const io = ioOf(gatewayRequestDetail.event, gatewayAnswerDetail.event);

    // Assert
    expect(JSON.parse(io.inputs)).toEqual({ text: "sealed" });
    expect(JSON.parse(io.outputs)).toEqual({ outcome: "answered", status: 200 });
    expect(io.note).toBe("From the audit record. Its request and answer are sealed.");
  });

  it("givenAnAnswerLineWithoutItsRequestLine_whenShown_thenNoRequestAndTheAnswersOutcome", () => {
    // Arrange / Act
    const io = gatewayIoOf(null, gatewayAnswerDetail.event);

    // Assert
    expect(JSON.parse(io.inputs)).toEqual({ request: "not recorded" });
    expect(JSON.parse(io.outputs)).toEqual({ outcome: "answered", status: 200 });
  });

  it("givenARequestWithoutAnAnswerLine_whenShown_thenNoAnswer", () => {
    // Arrange / Act
    const io = ioOf(gatewayRequestDetail.event, null);

    // Assert
    expect(JSON.parse(io.outputs)).toEqual({ outcome: "no_answer" });
  });

  it("givenLinesStoredInClear_whenShown_thenTheRequestAndTheAnswerAsRecorded", () => {
    // Arrange: a development install keeps its lines in clear
    const request = {
      ...gatewayRequestDetail.event,
      text: "clear" as const,
      request: gatewayRequest,
    };
    const answer = { ...gatewayAnswerDetail.event, text: "clear" as const, answer: gatewayAnswer };

    // Act
    const io = ioOf(request, answer);

    // Assert
    expect(JSON.parse(io.inputs)).toEqual({ request: gatewayRequest });
    expect(JSON.parse(io.outputs)).toEqual({
      answer: gatewayAnswer,
      outcome: "answered",
      status: 200,
    });
    expect(io.note).toBe("From the audit record; the trace itself holds no request or answer.");
  });

  it("givenAToolStepUnderAGatewayLine_whenDetailed_thenNoRecordedCallAndNoFailure", () => {
    // Arrange: a gateway line records no tool calls of its own
    const rows = rowsOf([step("t", "tool find_free_rooms", "tool", 0)]);

    // Act
    const details = detailsOf(rows, 0, gatewayRequestDetail.event);

    // Assert
    expect(details.args).toBeNull();
    expect(details.facts).toContainEqual(["Tool", "find_free_rooms"]);
  });
});

describe("a door request's root step", () => {
  it("givenADoorStep_whenRowsBuilt_thenItIsLabelledDoor", () => {
    // Arrange / Act
    const rows = rowsOf([step("d", "door acme/hr/v1", "door", 0)]);

    // Assert
    expect(rows.map((r) => r.label)).toEqual(["Door"]);
  });
});

describe("rowsOf of a lending airlock's trace", () => {
  it("givenALendingRootAndABorrowedToolsSpan_whenLabelled_thenTheirWords", () => {
    // Arrange
    const steps = [
      step("ex", "exchange planning/workforce-cost", "exchange", 0, [
        step("b", "borrowed tools", "borrowed", 10),
      ]),
      step("l", "lending hr-acme/hr-contracts", "lending", 20, [
        step("adm", "admission", "admission", 30),
      ]),
    ];

    // Act
    const rows = rowsOf(steps);

    // Assert
    expect(rows.map((r) => [r.depth, r.label, r.look])).toEqual([
      [0, "Exchange planning/workforce-cost", "step"],
      [1, "Borrowed tools", "step"],
      [0, "Lending entry · hr-acme/hr-contracts", "step"],
      [1, "Admission", "step"],
    ]);
  });
});
