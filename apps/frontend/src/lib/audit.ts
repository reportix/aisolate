import type { Grounding } from "@aisolate/ui";
import { PERIODS, type Period, periodOf } from "./period";
import { number } from "./text";
import type { Borrower, Lender } from "./types";

// The shapes of the backend's audit endpoints (docs/api.md, The audit endpoints).

export type Outcome = "answered" | "dont_know" | "refused" | "error";

/** How a gateway's call ended, on its answer line: a gateway judges no answer. */
export type GatewayOutcome = "answered" | "upstream_error" | "cut" | "aborted" | "timeout";

/** A gateway's two lines: the request, recorded before the model is called, and the answer. */
export type GatewayEvent = "gateway_request" | "gateway_answer";

export type Figures = { sourced: number; computed: number; unsourced: number; mismatch: number };

/** sealed: the line's question, answer, grounding and tool arguments are in `sealed` alone. */
export type TextMode = "sealed" | "clear";

/** One sealed part: its nonce and its ciphertext with the tag, each in base64. */
export type SealedPart = { n: string; c: string };

/** What a sealed line keeps of its text, for the person who asked: the AIsolate UI opens none of it. */
export type Sealed = {
  v: 1;
  key_id: string;
  wrapped_key: string;
  parts: {
    question?: SealedPart;
    answer?: SealedPart;
    grounding?: SealedPart;
    /** A gateway request line's request. */
    request?: SealedPart;
    tools: (SealedPart | null)[];
  };
};

/** A line stored before sealing has no text: it is clear. */
export const isSealed = (e: { text?: TextMode }) => e.text === "sealed";

/**
 * What a read within an opening serves of a line it covers: its text, opened whole, each part the
 * line has (a part it lacks is left out), each tool call's arguments in the line's order, null for
 * a call that recorded none; or that it cannot be opened, and nothing of it. A gateway request
 * line's part is its request; a gateway answer line's answer is the assistant's message, an object,
 * as the line holds it in clear.
 */
export type Opened =
  | {
      status: "opened";
      question?: string | null;
      answer?: string | Record<string, unknown> | null;
      grounding?: Grounding | null;
      request?: Record<string, unknown> | null;
      tools?: (Record<string, unknown> | null)[];
    }
  | { status: "unreadable" };

/** One line of the list: its summary. */
export type AuditSummary = {
  id: number;
  received_at: string;
  ts: string;
  event: "exchange" | "refusal" | "tool_call" | GatewayEvent;
  space: string;
  airlock: string;
  /** The version that answered; null on lines written before versions. */
  version: string | null;
  revision: string | null;
  trace_id: string | null;
  user: string | null;
  client: string | null;
  /** null on a gateway's request line, recorded before the model is called. */
  outcome: Outcome | GatewayOutcome | null;
  reason: string | null;
  /** clear on a line stored before sealing, and on a development install's, a gateway's included. */
  text: TextMode;
  /** The key the line is sealed with; null when it is clear. */
  key_id: string | null;
  figures: Figures | null;
  input_tokens: number | null;
  output_tokens: number | null;
  /** null on a gateway's request line. */
  duration_ms: number | null;
  /** The gateway's model id on a gateway's line; null on an exchange or a refusal. */
  model_id: string | null;
  /**
   * Within an opening, on a line it covers: its question alone, none on a gateway's line; the rest
   * is read line by line.
   */
  opened?: { status: "opened"; question?: string | null } | { status: "unreadable" };
};

export type AuditPage = { events: AuditSummary[]; next_cursor: string | null };

export type AuditTool = {
  name: string;
  /**
   * null when the call was refused: an argument it refused is never recorded. Absent on a sealed
   * line, which keeps them in `sealed`.
   */
  args?: Record<string, unknown> | null;
  data_source: string | null;
  rows: number | null;
  rule_version: string | null;
  sql_hash: string | null;
  rows_hash: string | null;
  /**
   * The names of the rules that matched, none for `[]`; null when the call failed, and absent on a
   * line written before the airlocks recorded them.
   */
  rules?: string[] | null;
  /**
   * The fingerprint of what the rules applied, in lowercase hex; "" when nothing was applied; null
   * when the call failed or its tool server sent none, and absent on a line written before it.
   */
  obligations_hash?: string | null;
  /**
   * Why a call read nothing; null or absent when it read its data. A word is one of
   * `TOOL_ERROR_LABELS`; `toolErrorLabel` reads one a newer backend adds as a failure.
   */
  error?: string | null;
  /** The airlock that lent the tool, on a borrowed call of an exchange; absent on an own one. */
  lender?: Lender | null;
  /**
   * A connector's call, and an exchange's call lent by one: the passages its tool server's answer
   * came to; null when it came to rows or the call failed. Absent on any other call.
   */
  passages?: number | null;
  /** A connector's call alone: whether the answer was cut to the bounds; null for a failed call. */
  truncated?: boolean | null;
  /**
   * A connector's call alone: the fingerprint of the tool as its server listed it for this call;
   * null when the call failed before the list.
   */
  description_hash?: string | null;
};

/**
 * What a call returned, counted with its unit: `3 rows` or `2 passages`, then `cut` when the answer
 * was cut to the bounds (`truncated` `true`, never another value). Passages are counted on any
 * entry that holds them; rows only on a connector's own line, which `description_hash` marks (its
 * entry alone has the key). Null otherwise: the call returned no passages and is no connector's
 * own, so its rows, if any, read as the bare number in `rows` (a call of an airlock's own, an
 * exchange's call lent by a connector that returned rows), or it failed and returned nothing.
 */
export function countOf(t: AuditTool): string | null {
  const [n, one, many] =
    typeof t.passages === "number"
      ? [t.passages, "passage", "passages"]
      : typeof t.description_hash === "string" && typeof t.rows === "number"
        ? [t.rows, "row", "rows"]
        : [null, "", ""];
  if (n === null) return null;
  return `${n} ${n === 1 ? one : many}${t.truncated === true ? ", cut" : ""}`;
}

/** A borrowed tool the exchange did not offer the model, and why. */
export type Unavailable = { name: string; error: string };

/**
 * Why a call failed, or a borrowed tool was not offered, as the version's page counts it and the
 * audit page tells it: a short label each, about whatever the call talked to (a tool need not read
 * data). Both pages read the record after the fact, so neither uses the chat's words
 * (apps/chat/src/lib/provenance.ts), which speak to the asker as it happens ("right now", "you may
 * make"); they name the same errors.
 */
const TOOL_ERROR_LABELS: Record<string, string> = {
  login_refused: "login refused",
  unreachable: "unreachable",
  failed: "failed",
  not_lent: "not lent",
  lender_unreachable: "lending airlock unreachable",
  limit: "call limit reached",
  // A connector's call, at the identity provider, at its tool server, and in its answer.
  exchange_refused: "token exchange refused",
  exchange_unreachable: "identity provider unreachable",
  server_unreachable: "tool server unreachable",
  server_failed: "tool server failed",
  server_error: "tool server answered an error",
  unreadable: "answer unreadable",
  too_large: "answer too large",
};

/** The label of an error word; a word this build does not know reads as `failed`. */
export const toolErrorLabel = (error: string): string =>
  // Own keys alone: a word such as "constructor" would otherwise read as what the object inherits.
  Object.hasOwn(TOOL_ERROR_LABELS, error) ? TOOL_ERROR_LABELS[error] : TOOL_ERROR_LABELS.failed;

/** A data source the airlock's newest exchange that called a tool could not read. */
export type DataError = {
  data_source: string | null;
  error: "login_refused" | "unreachable";
  ts: string;
};

const DATA_ERRORS: Record<DataError["error"], [said: string, fix: string]> = {
  login_refused: ["the database refused the login", "its password"],
  unreachable: ["the database could not be reached", "its URL"],
};

/** "Data source hr: the database refused the login, at 10:43. Check its password on the Data sources page." */
export function dataErrorMessage({ data_source, error }: DataError, at: string): string {
  const [said, fix] = DATA_ERRORS[error] ?? DATA_ERRORS.unreachable;
  const name = data_source ? `Data source ${data_source}` : "A data source";
  return `${name}: ${said}, at ${at}. Check ${fix} on the Data sources page.`;
}

/**
 * The audit line as the airlock pod sent it. A sealed line has no question, answer or grounding:
 * they are in `sealed`. A line stored before sealing has no `text` and its text in place.
 */
export type AuditLine = Omit<
  AuditSummary,
  | "id"
  | "received_at"
  | "event"
  | "outcome"
  | "duration_ms"
  | "input_tokens"
  | "output_tokens"
  | "text"
  | "key_id"
  | "model_id"
  | "figures"
  | "opened"
> & {
  event: "exchange" | "refusal" | "tool_call";
  outcome: Outcome;
  duration_ms: number;
  /** Absent on a `tool_call` line. */
  figures?: Figures | null;
  text?: TextMode;
  question?: string | null;
  answer?: string | null;
  tools: AuditTool[];
  /**
   * The airlock that borrowed, on a lending airlock's `tool_call` and `refusal` lines for a call
   * that came through its lending entry; absent on any other line.
   */
  borrower?: Borrower | null;
  /**
   * The id of the outside tool server a connector serves, on a connector's `tool_call` and
   * `refusal` lines, beside `borrower`; absent on any other line.
   */
  tool_server?: string;
  /** The borrowed tools an exchange did not offer; absent on a line with none and on other lines. */
  unavailable?: Unavailable[];
  /** Absent on a `tool_call` line, which has no model, evidence or verdicts. */
  evidence?: string[];
  verifiers?: { name: string; verdict: "PASS" | "WARN" | "FAIL" }[];
  grounding?: Grounding | null;
  model?: {
    provider: string;
    name: string;
    calls: number;
    input_tokens: number | null;
    output_tokens: number | null;
  } | null;
  sealed?: Sealed;
};

/**
 * A gateway's line as its pod sent it: the readable part, and its text, the request on a request
 * line or the answer on an answer line, in `sealed` (in place on a development install's line, kept
 * in clear). Every field
 * of its kind is present, null when it has nothing; the request line has no outcome.
 */
export type GatewayLine = {
  ts: string;
  event: GatewayEvent;
  trace_id: string | null;
  space: string;
  airlock: string;
  version: string | null;
  revision: string | null;
  /** The person, by the subject the identity provider issues, asserted or their own token's. */
  user: string | null;
  client: string | null;
  text?: TextMode;
  /** The machine client that named the person in AIsolate-On-Behalf-Of; null when none did. */
  asserted_by: string | null;
  model: {
    id: string;
    name: string;
    provider: string;
    input_tokens?: number | null;
    output_tokens?: number | null;
  };
  stream: boolean;
  message_count?: number;
  tool_count?: number;
  request_bytes?: number;
  outcome?: GatewayOutcome;
  /** The HTTP status the caller got. */
  status?: number | null;
  tool_call_count?: number | null;
  answer_bytes?: number | null;
  duration_ms?: number | null;
  /** In place on a line kept in clear alone: the request as received. */
  request?: Record<string, unknown> | null;
  /** In place on a line kept in clear alone: the assistant's message as delivered. */
  answer?: Record<string, unknown> | null;
  sealed?: Sealed;
};

/** Whether a stored line is one of a gateway's two. */
export const isGatewayLine = (e: AuditLine | GatewayLine): e is GatewayLine =>
  e.event === "gateway_request" || e.event === "gateway_answer";

/**
 * `event` is the line as stored, sealed or not, so its hash verifies from what was received; a read
 * within an opening that covers it adds `opened`.
 */
export type AuditDetail = {
  id: number;
  received_at: string;
  prev_hash: string;
  hash: string;
  event: AuditLine | GatewayLine;
  opened?: Opened;
};

export type ChainStatus = {
  space: string;
  airlock: string;
  status: "ok" | "broken";
  events: number;
  first_id: number | null;
  last_id: number | null;
  head: string | null;
  broken: { id: number; reason: "altered" | "removed" } | null;
};

/**
 * The Audit page's one search, over the space, airlock, version, user, client and trace id (a
 * question is sealed, so it is searched no more), and Monitoring's periods; all time unless one is
 * picked.
 */
export type AuditFilters = { q?: string; period?: Period };

/** The export's files: a PDF to read, the lines as JSON, the AIsolate Audit XBRL report. */
export type ExportFormat = "pdf" | "json" | "xbrl";

/**
 * What one event exports as, so no item gives an empty file: a `tool_call` line has no XBRL report,
 * which holds exchanges and refusals alone; a gateway's line is in neither the PDF nor the XBRL
 * report, which are an airlock's.
 */
export const exportFormatsOf = ({
  event,
}: Pick<AuditLine | GatewayLine, "event">): ExportFormat[] =>
  event === "gateway_request" || event === "gateway_answer"
    ? ["json"]
    : event === "tool_call"
      ? ["pdf", "json"]
      : ["pdf", "json", "xbrl"];

/** The reasons a gateway alone refuses for: such a refusal is never the door's. */
const GATEWAY_REASONS = new Set([
  "on_behalf_of_unlisted",
  "on_behalf_of_person",
  "on_behalf_of_invalid",
  "invalid",
  "field",
  "unsupported",
  "model",
  "size",
]);

/** The reasons the door alone refuses for, once it admitted: a call's tool and the limit. */
const DOOR_REASONS = new Set(["tool", "limit"]);

/**
 * A refusal that may be the tools' door's: a door request has no question, where a chat refusal
 * keeps its own, sealed or in clear. A gateway's refusal has none either; one for a reason a
 * gateway alone gives is the gateway's.
 */
export const isDoorRefusal = (e: Pick<AuditLine, "event" | "question" | "sealed" | "reason">) =>
  e.event === "refusal" &&
  !e.question &&
  !e.sealed?.parts.question &&
  !GATEWAY_REASONS.has(e.reason ?? "");

/**
 * A refusal surely the door's: it names the call it refused, or refuses for the door's own reason.
 * The door's admission and a gateway's write the same line otherwise, its reason `role`, `client`
 * or `tester`, with no question and no call.
 */
export const isSurelyDoorRefusal = (
  e: Pick<AuditLine, "event" | "question" | "sealed" | "reason" | "tools">,
) => isDoorRefusal(e) && (e.tools.length > 0 || DOOR_REASONS.has(e.reason ?? ""));

/** The filters a page address names; a trace viewer's `?trace_id=` link becomes the search. */
export function auditFiltersOf(search: string): AuditFilters {
  const read = new URLSearchParams(search);
  const q = read.get("q") ?? read.get("trace_id");
  return { ...(q && { q }), period: periodOf(read.get("period") ?? "", "all") };
}

/** The page's own address for the filters, so a reload or the back button keeps them. */
export function auditSearch({ q, period }: AuditFilters): string {
  const s = new URLSearchParams();
  if (q?.trim()) s.set("q", q.trim());
  if (period && period !== "all") s.set("period", period);
  return s.size ? `?${s}` : "";
}

/**
 * Every outcome a line or Monitoring's list can carry, in words; `no_answer` is Monitoring's for a
 * gateway call whose answer line is not stored.
 */
const OUTCOMES: Record<Outcome | GatewayOutcome | "no_answer", string> = {
  answered: "Answered",
  dont_know: "Don't know",
  refused: "Refused",
  error: "Error",
  upstream_error: "Model server error",
  cut: "Cut at the answer limit",
  aborted: "Caller left",
  timeout: "Timed out",
  no_answer: "No answer recorded",
};

/** A refusal's reason in words; `user` is what lines written before roles carry. */
export const REASONS: Record<string, string> = {
  role: "no listed role",
  user: "user not listed",
  client: "client not admitted",
  // The airlock admitted the asker; the draft that answered admits its testers alone.
  tester: "not a tester of the draft",
  // A door request: the tool is not in the version's list, or the airlock's tool call limit is spent.
  tool: "Tool not listed",
  limit: "Tool call limit",
  llm_unavailable: "model unavailable",
  no_model_endpoint: "no model endpoint",
  deadline: "out of time",
  internal: "internal",
  // A request the gateway turned away; it reached no model.
  on_behalf_of_unlisted: "on-behalf-of client not listed",
  on_behalf_of_person: "on-behalf-of header beside a person's token",
  on_behalf_of_invalid: "invalid on-behalf-of subject",
  invalid: "malformed request",
  field: "field not allowed",
  unsupported: "field the model cannot honour",
  model: "unknown model",
  size: "request too large",
};

/**
 * "Answered": an outcome by its word, the backend's own for one the UI does not know; a dash for a
 * gateway's request line, which has none.
 */
export const outcomeOf = (o: keyof typeof OUTCOMES | null) => (o ? (OUTCOMES[o] ?? o) : "—");

/**
 * "Answered", or "Refused · no listed role" with the reason a refusal or an error names; a call
 * through the door reads "Tool call: answered" or "Tool call: error".
 */
export function outcomeLabel({
  event,
  outcome,
  reason,
}: {
  event?: AuditSummary["event"];
  outcome: keyof typeof OUTCOMES | null;
  reason: string | null;
}): string {
  if (event === "tool_call") return `Tool call: ${outcomeOf(outcome).toLowerCase()}`;
  return reason ? `${outcomeOf(outcome)} · ${REASONS[reason] ?? reason}` : outcomeOf(outcome);
}

/**
 * A gateway's line by its kind and model: "Request · qwen", or "Answer · qwen · Answered" with how
 * the call ended.
 */
export function gatewayLabel(
  event: GatewayEvent,
  modelId: string | null,
  outcome?: GatewayOutcome | Outcome | null,
): string {
  const kind = event === "gateway_request" ? "Request" : "Answer";
  return [kind, modelId, event === "gateway_answer" && outcomeOf(outcome ?? null)]
    .filter(Boolean)
    .join(" · ");
}

/**
 * A list's Outcome cell: a gateway's line by its kind and model, a door call by its own sentence,
 * any other line by its outcome's word.
 */
export const outcomeCell = (
  e: Pick<AuditSummary, "event" | "outcome" | "reason"> & { model_id?: string | null },
) =>
  e.event === "gateway_request" || e.event === "gateway_answer"
    ? gatewayLabel(e.event, e.model_id ?? null, e.outcome)
    : e.event === "tool_call"
      ? outcomeLabel(e)
      : outcomeOf(e.outcome);

/** An event's page names it so: a gateway's line by its kind, model and end; any other by its outcome. */
export const eventLabel = (e: AuditLine | GatewayLine) =>
  isGatewayLine(e) ? gatewayLabel(e.event, e.model.id, e.outcome) : outcomeLabel(e);

/**
 * A gateway line's other line, among its trace's (`GET /audit/events?trace_id=`, of its airlock
 * and version): the answer of a request, the request of an answer; null when its trace holds none.
 */
export function pairOf(e: GatewayLine, lines: AuditSummary[]): AuditSummary | null {
  const other = e.event === "gateway_request" ? "gateway_answer" : "gateway_request";
  return lines.find((l) => l.event === other && l.trace_id === e.trace_id) ?? null;
}

/** The list's query: the search, the period as its first instant counted back from `now`, the cursor. */
export function eventsQuery(filters: AuditFilters, now: number, cursor?: string | null): string {
  const q = new URLSearchParams();
  if (filters.q?.trim()) q.set("q", filters.q.trim());
  const span = PERIODS[filters.period ?? "all"].ms;
  if (span !== null) q.set("from", new Date(now - span).toISOString());
  if (cursor) q.set("cursor", cursor);
  return q.size ? `?${q}` : "";
}

/** The trace's address from `AISOLATE_UI_TRACE_URL`'s template, or nothing without one or a trace. */
export const traceLink = (template: string | undefined, traceId: string | null) =>
  template && traceId ? template.replaceAll("{trace_id}", encodeURIComponent(traceId)) : null;

/** When it began, in UTC to the second, as the filters read dates: "2026-10-18 09:11:57". */
export const utc = (iso: string) => iso.slice(0, 19).replace("T", " ");

/** "1,840 / 212", or a dash when the provider reported none. */
export const tokens = (input: number | null, output: number | null) =>
  input === null && output === null ? "—" : `${number(input ?? 0)} / ${number(output ?? 0)}`;

/** What verify says of a chain, an airlock's or the openings' record's, in one line. */
export function chainLine(
  c: Pick<ChainStatus, "broken" | "events" | "first_id" | "last_id">,
): string {
  if (c.broken) {
    return `Broken at event ${c.broken.id}: ${c.broken.reason === "altered" ? "its content no longer gives its hash" : "an event before it is gone"}`;
  }
  return c.events === 0
    ? "Intact: no events yet"
    : `Intact: ${number(c.events)} ${c.events === 1 ? "event" : "events"}, ${c.first_id} to ${c.last_id}`;
}
