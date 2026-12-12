import type { AuditDetail, AuditLine, AuditSummary, ChainStatus, GatewayLine } from "../audit";

/** A detail whose line is an airlock's, or a gateway's: the fixtures read their own kind's fields. */
type AirlockDetail = AuditDetail & { event: AuditLine };
type GatewayDetail = AuditDetail & { event: GatewayLine };

/**
 * Elena asks the Acme HR airlock for her salary; shaped as docs/api.md's audit endpoints answer. A
 * line stored before sealing: the migration marked it clear, and its text stayed on it.
 */
export const summary: AuditSummary = {
  id: 1042,
  received_at: "2026-10-18T09:12:03.120Z",
  ts: "2026-10-18T09:11:57.006Z",
  event: "exchange",
  space: "acme",
  airlock: "hr",
  version: "v1",
  revision: "7b2280eab4b5",
  trace_id: "4bf92f3577b34da6a3ce929d0e0e4736",
  user: "elena@example.com",
  client: "acme-chat",
  outcome: "answered",
  reason: null,
  text: "clear",
  key_id: null,
  figures: { sourced: 1, computed: 0, unsourced: 1, mismatch: 0 },
  input_tokens: 1840,
  output_tokens: 212,
  duration_ms: 6114,
  model_id: null,
};

export const detail: AirlockDetail = {
  id: 1042,
  received_at: summary.received_at,
  prev_hash: "9c1d".padEnd(64, "0"),
  hash: "e3b0".padEnd(64, "1"),
  event: {
    ts: summary.ts,
    event: "exchange",
    trace_id: summary.trace_id,
    space: "acme",
    airlock: "hr",
    version: "v1",
    revision: "7b2280eab4b5",
    user: "elena@example.com",
    client: "acme-chat",
    question: "What is my gross salary?",
    answer: "Your gross salary is 78,000 EUR, and 2026 is the year.",
    outcome: "answered",
    reason: null,
    tools: [
      {
        name: "read_my_records",
        args: { entity: "hr.compensation" },
        data_source: "hr",
        rows: 1,
        rule_version: "1.7b2280eab4b5",
        sql_hash: "3f9a1c0d2b7e",
        rows_hash: "5c1e9b0a4d7f2e8c3b6a1d0f9e8c7b6a5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a",
        rules: ["own_records", "hide_salary_band"],
        obligations_hash: "a41f0c7e2b9d8365f1e0a7c4b2d9e8f61357a0c4e2b9d8f7615a3c0e9b8d7f2a",
      },
    ],
    evidence: ["ev-1"],
    verifiers: [{ name: "FigureVerifier", verdict: "PASS" }],
    figures: { sourced: 1, computed: 0, unsourced: 1, mismatch: 0 },
    grounding: {
      segments: [
        { text: "Your gross salary is " },
        { figure: "f1" },
        { text: ', as the policy says "paid in twelve parts". The year is ' },
        { figure: "u1" },
        { text: "." },
        { table: "t1" },
      ],
      figures: [
        {
          id: "f1",
          display: "78,000 EUR",
          status: "sourced",
          source: {
            evidence: "ev-1",
            entity: "hr.compensation",
            column: "gross_salary",
            row_key: "3",
          },
        },
        { id: "u1", display: "2026", status: "unsourced" },
      ],
      tables: [
        {
          id: "t1",
          status: "sourced",
          evidence: "ev-1",
          entity: "hr.compensation",
          call: { tool: "read_my_records", args: { entity: "hr.compensation" } },
          columns: ["gross_salary"],
          rows: [
            [
              {
                display: "78,000 EUR",
                status: "sourced",
                source: { evidence: "ev-1", entity: "hr.compensation", column: "gross_salary" },
              },
            ],
          ],
        },
      ],
      quotes: [
        {
          id: "q1",
          status: "quoted",
          evidence: "ev-2",
          index: 1,
          title: "Pay policy",
          section: "Salary",
          text: "paid in twelve parts",
        },
      ],
    },
    model: {
      provider: "ollama",
      name: "qwen3.6:27b-q4_K_M",
      calls: 2,
      input_tokens: 1840,
      output_tokens: 212,
    },
    duration_ms: 6114,
  },
};

const HASH = "774e0c425d97dde7b89cb5a1ad0b8f1cc5558fd9c27ce263af5d50762e195112";

/** What a connector's pod writes for a call: the tool server's id as data source, no rule applied. */
const connectorTool = (over: Record<string, unknown> = {}) => ({
  name: "search_minutes",
  args: { query: "headcount" },
  data_source: "archive",
  rows: 3,
  passages: null,
  rule_version: null,
  rules: null,
  obligations_hash: null,
  sql_hash: null,
  rows_hash: "f228979d4f314e653af0855fa17b27b1981d72410ea9804b92c06f2278a74ec6",
  truncated: false,
  description_hash: HASH,
  error: null,
  ...over,
});

/**
 * A connector's `tool_call` line, as docs/audit.md ("A connector's lines") shows it: 3 rows, not
 * cut. A call's line has no reason, conversation, evidence or model.
 */
export const connectorCallDetail: AirlockDetail = {
  ...detail,
  id: 1050,
  event: {
    ts: summary.ts,
    event: "tool_call",
    trace_id: summary.trace_id,
    space: "records",
    airlock: "archive",
    version: "v1",
    revision: "25d47e24e424",
    user: "eric@example.com",
    client: "workforce-chat",
    borrower: { space: "planning", airlock: "workforce-cost", version: "v1" },
    text: "clear",
    tool_server: "archive",
    outcome: "answered",
    tools: [connectorTool()],
    duration_ms: 212,
  } as unknown as AuditLine,
};

/**
 * A connector's refusal: the caller's token was a machine client's (`client`), so nothing was sent
 * to the tool server. A refusal's line has every key of a refusal at the door, each null or empty,
 * and its one call the name and arguments the borrower sent, its other keys null.
 */
export const connectorRefusalDetail: AirlockDetail = {
  ...detail,
  id: 1051,
  event: {
    ts: summary.ts,
    event: "refusal",
    trace_id: summary.trace_id,
    space: "records",
    airlock: "archive",
    version: "v1",
    revision: "25d47e24e424",
    user: "eric@example.com",
    client: "workforce-chat",
    borrower: { space: "planning", airlock: "workforce-cost", version: "v1" },
    conversation: null,
    text: "clear",
    tool_server: "archive",
    question: null,
    answer: null,
    outcome: "refused",
    reason: "client",
    tools: [
      {
        name: "search_minutes",
        args: { query: "headcount" },
        data_source: null,
        rows: null,
        rule_version: null,
        rules: null,
        obligations_hash: null,
        sql_hash: null,
        rows_hash: null,
        error: null,
      },
    ],
    evidence: [],
    verifiers: [],
    figures: null,
    grounding: null,
    model: null,
    duration_ms: 4,
  } as unknown as AuditLine,
};

/**
 * Elena asks again, after sealing: her question, the answer, its grounding and the first call's
 * arguments are in `sealed` alone. The second call could not reach its data source, so it recorded
 * no arguments and its part is null.
 */
export const sealedDetail: AirlockDetail = {
  id: 1043,
  received_at: "2026-10-18T09:14:28.410Z",
  prev_hash: detail.hash,
  hash: "7d4e".padEnd(64, "2"),
  event: {
    ts: "2026-10-18T09:14:21.512Z",
    event: "exchange",
    trace_id: "0af7651916cd43dd8448eb211c80319c",
    space: "acme",
    airlock: "hr",
    version: "v1",
    revision: "7b2280eab4b5",
    user: "elena@example.com",
    client: "acme-chat",
    text: "sealed",
    outcome: "answered",
    reason: null,
    tools: [
      {
        name: "read_my_records",
        data_source: "hr",
        rows: 1,
        rule_version: "1.7b2280eab4b5",
        sql_hash: "3f9a1c0d2b7e",
        rows_hash: "5c1e9b0a4d7f2e8c3b6a1d0f9e8c7b6a5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a",
        error: null,
      },
      {
        name: "read_records",
        data_source: "hr",
        rows: null,
        rule_version: null,
        sql_hash: null,
        rows_hash: null,
        error: "unreachable",
      },
    ],
    evidence: ["ev-1"],
    verifiers: [{ name: "FigureVerifier", verdict: "PASS" }],
    figures: { sourced: 1, computed: 0, unsourced: 0, mismatch: 0 },
    model: {
      provider: "ollama",
      name: "qwen3.6:27b-q4_K_M",
      calls: 3,
      input_tokens: 2410,
      output_tokens: 188,
    },
    duration_ms: 7380,
    sealed: {
      v: 1,
      key_id: "pk_00000000000000a1",
      wrapped_key: "OG4Zp9yBIE7+e3cSoQ9nCbPsFkpwO51NMA7oX/b2jWqCPCOIV2EtCfDTmf1cOzml",
      parts: {
        question: { n: "35q+d3wU6T1viZyd", c: "q0Fh2b7XcN4mWv9sJ1kYtR8eLz3uPa6g" },
        answer: { n: "Xvq7DTDjxGBAM7Cv", c: "h5Jt0nQe8YwK2vRb4LmXs9Ud1Zc7Fo3i" },
        grounding: { n: "m2Pq9sLc4VxN8bTe", c: "Wk3rT9yLp1Hs6Qa0Ze8Nv5Mb2Xc7Ju4d" },
        tools: [{ n: "Rb8sKe2Lw9Tq5Vn1", c: "Gy4uN7cPq2Xs9Lt1Wd6Rm3Hz8Ke5Fa0b" }, null],
      },
    },
  },
};

/**
 * Elena's sealed line read within the auditor's opening: `event` is the line as stored, sealed,
 * and `opened` holds its text. The second call recorded no arguments, so its part is null.
 */
export const openedDetail: AirlockDetail = {
  ...sealedDetail,
  opened: {
    status: "opened",
    question: "What is my gross salary?",
    answer: detail.event.answer,
    grounding: detail.event.grounding,
    tools: [{ entity: "hr.compensation" }, null],
  },
};

export const intact: ChainStatus = {
  space: "acme",
  airlock: "hr",
  status: "ok",
  events: 1042,
  first_id: 1,
  last_id: 1042,
  head: detail.hash,
  broken: null,
};

export const broken: ChainStatus = {
  ...intact,
  status: "broken",
  broken: { id: 517, reason: "altered" },
};

/**
 * A gateway call through the models airlock: a client asks for a person it names, so the lines
 * carry the person's subject and record the client in `asserted_by`. The request line and the
 * answer line share the trace id; their text is sealed.
 */
export const gatewayRequestSummary: AuditSummary = {
  ...summary,
  id: 2001,
  received_at: "2026-12-04T09:30:12.512Z",
  ts: "2026-12-04T09:30:12.345Z",
  event: "gateway_request",
  airlock: "models",
  revision: "4c8e2a6f0b3d",
  trace_id: "9f2c4e6a8b0d4f1e3a5c7e9b1d3f5a7c",
  user: "5f0c6a2e-8d4b-4e1a-9c3f-7b2d1e0a6c48",
  client: "reporting",
  outcome: null,
  text: "sealed",
  key_id: "pk_00000000000000a1",
  figures: null,
  input_tokens: null,
  output_tokens: null,
  duration_ms: null,
  model_id: "qwen",
};

export const gatewayAnswerSummary: AuditSummary = {
  ...gatewayRequestSummary,
  id: 2002,
  received_at: "2026-12-04T09:30:14.120Z",
  ts: "2026-12-04T09:30:14.002Z",
  event: "gateway_answer",
  outcome: "answered",
  input_tokens: 214,
  output_tokens: 38,
  duration_ms: 1657,
};

const gatewaySeal = (part: "request" | "answer") => ({
  v: 1 as const,
  key_id: "pk_00000000000000a1",
  wrapped_key: "OG4Zp9yBIE7+e3cSoQ9nCbPsFkpwO51NMA7oX/b2jWqCPCOIV2EtCfDTmf1cOzml",
  parts: { [part]: { n: "HhwYwLRFuXZUm8bX", c: "xlsO3flpnnL13R4EeIjTcVO2JVi0T4H" }, tools: [] },
});

export const gatewayRequestDetail: GatewayDetail = {
  id: 2001,
  received_at: gatewayRequestSummary.received_at,
  prev_hash: "0".repeat(64),
  hash: "a1b2".padEnd(64, "3"),
  event: {
    ts: gatewayRequestSummary.ts,
    event: "gateway_request",
    trace_id: gatewayRequestSummary.trace_id,
    space: "acme",
    airlock: "models",
    version: "v1",
    revision: "4c8e2a6f0b3d",
    user: gatewayRequestSummary.user,
    client: "reporting",
    text: "sealed",
    asserted_by: "reporting",
    model: { id: "qwen", name: "qwen3.6:27b-q4_K_M", provider: "ollama" },
    stream: false,
    message_count: 2,
    tool_count: 1,
    request_bytes: 485,
    sealed: gatewaySeal("request"),
  },
};

export const gatewayAnswerDetail: GatewayDetail = {
  id: 2002,
  received_at: gatewayAnswerSummary.received_at,
  prev_hash: gatewayRequestDetail.hash,
  hash: "c4d5".padEnd(64, "6"),
  event: {
    ts: gatewayAnswerSummary.ts,
    event: "gateway_answer",
    trace_id: gatewayAnswerSummary.trace_id,
    space: "acme",
    airlock: "models",
    version: "v1",
    revision: "4c8e2a6f0b3d",
    user: gatewayAnswerSummary.user,
    client: "reporting",
    text: "sealed",
    asserted_by: "reporting",
    model: {
      id: "qwen",
      name: "qwen3.6:27b-q4_K_M",
      provider: "ollama",
      input_tokens: 214,
      output_tokens: 38,
    },
    stream: false,
    outcome: "answered",
    status: 200,
    tool_call_count: 1,
    answer_bytes: 226,
    duration_ms: 1657,
    sealed: gatewaySeal("answer"),
  },
};

/** The request as the client sent it, opened within an auditor's opening. */
export const gatewayRequest = {
  model: "qwen",
  messages: [
    { role: "system", content: "You help plan the team's week." },
    { role: "user", content: "Which meeting room is free on Friday afternoon?" },
  ],
  tool_choice: "auto",
};

/** The assistant's message as delivered, an object on the answer line. */
export const gatewayAnswer = {
  role: "assistant",
  content: "I'll look for a free room on Friday afternoon.",
  tool_calls: [
    {
      id: "call_5b1e8d",
      type: "function",
      function: { name: "find_free_rooms", arguments: '{"day":"Friday"}' },
    },
  ],
};

export const openedGatewayRequest: GatewayDetail = {
  ...gatewayRequestDetail,
  opened: { status: "opened", request: gatewayRequest, tools: [] },
};

export const openedGatewayAnswer: GatewayDetail = {
  ...gatewayAnswerDetail,
  opened: { status: "opened", answer: gatewayAnswer, tools: [] },
};
