import type { AuditDetail, AuditSummary, ChainStatus } from "../audit";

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
};

export const detail: AuditDetail = {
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

/**
 * Elena asks again, after sealing: her question, the answer, its grounding and the first call's
 * arguments are in `sealed` alone. The second call could not reach its data source, so it recorded
 * no arguments and its part is null.
 */
export const sealedDetail: AuditDetail = {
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
export const openedDetail: AuditDetail = {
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
