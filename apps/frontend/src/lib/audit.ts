import type { Grounding } from "@aisolate/ui";
import { PERIODS, type Period, periodOf } from "./period";
import { number } from "./text";

// The shapes of the backend's audit endpoints (docs/api.md, The audit endpoints).

export type Outcome = "answered" | "dont_know" | "refused" | "error";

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
    tools: (SealedPart | null)[];
  };
};

/** A line stored before sealing has no text: it is clear. */
export const isSealed = (e: { text?: TextMode }) => e.text === "sealed";

/**
 * What a read within an opening serves of a line it covers: its text, opened whole, each part the
 * line has (a part it lacks is left out), each tool call's arguments in the line's order, null for
 * a call that recorded none; or that it cannot be opened, and nothing of it.
 */
export type Opened =
  | {
      status: "opened";
      question?: string | null;
      answer?: string | null;
      grounding?: Grounding | null;
      tools?: (Record<string, unknown> | null)[];
    }
  | { status: "unreadable" };

/** One line of the list: its summary. */
export type AuditSummary = {
  id: number;
  received_at: string;
  ts: string;
  event: "exchange" | "refusal" | "tool_call";
  space: string;
  airlock: string;
  /** The version that answered; null on lines written before versions. */
  version: string | null;
  revision: string | null;
  trace_id: string | null;
  user: string | null;
  client: string | null;
  outcome: Outcome;
  reason: string | null;
  /** clear on a line stored before sealing. */
  text: TextMode;
  /** The key the line is sealed with; null when it is clear. */
  key_id: string | null;
  figures: Figures | null;
  input_tokens: number | null;
  output_tokens: number | null;
  duration_ms: number;
  /** Within an opening, on a line it covers: its question alone; the rest is read line by line. */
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
  /** Why a call read nothing; null or absent when it read its data. */
  error?: "login_refused" | "unreachable" | "failed" | null;
};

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
  "id" | "received_at" | "input_tokens" | "output_tokens" | "text" | "key_id" | "figures" | "opened"
> & {
  /** Absent on a `tool_call` line. */
  figures?: Figures | null;
  text?: TextMode;
  question?: string | null;
  answer?: string | null;
  tools: AuditTool[];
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
 * `event` is the line as stored, sealed or not, so its hash verifies from what was received; a read
 * within an opening that covers it adds `opened`.
 */
export type AuditDetail = {
  id: number;
  received_at: string;
  prev_hash: string;
  hash: string;
  event: AuditLine;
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
 * What one event exports as: a `tool_call` line has no XBRL report, which holds exchanges and
 * refusals alone, so its item is not offered rather than giving an empty report.
 */
export const exportFormatsOf = ({ event }: Pick<AuditLine, "event">): ExportFormat[] =>
  event === "tool_call" ? ["pdf", "json"] : ["pdf", "json", "xbrl"];

/**
 * A refusal at the tools' door: a door request has no question, where a chat refusal keeps its
 * own, sealed or in clear.
 */
export const isDoorRefusal = (e: Pick<AuditLine, "event" | "question" | "sealed">) =>
  e.event === "refusal" && !e.question && !e.sealed?.parts.question;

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

const OUTCOMES: Record<Outcome, string> = {
  answered: "Answered",
  dont_know: "Don't know",
  refused: "Refused",
  error: "Error",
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
};

/** "Answered": an outcome by its word, the backend's own for one the UI does not know. */
export const outcomeOf = (o: Outcome) => OUTCOMES[o] ?? o;

/**
 * "Answered", or "Refused · no listed role" with the reason a refusal or an error names; a call
 * through the door reads "Tool call: answered" or "Tool call: error".
 */
export function outcomeLabel({
  event,
  outcome,
  reason,
}: Pick<AuditSummary, "outcome" | "reason"> & { event?: AuditSummary["event"] }): string {
  if (event === "tool_call") return `Tool call: ${outcomeOf(outcome).toLowerCase()}`;
  return reason ? `${outcomeOf(outcome)} · ${REASONS[reason] ?? reason}` : outcomeOf(outcome);
}

/** The list's Outcome cell: the outcome's word, and a door call's own sentence. */
export const outcomeCell = (e: Pick<AuditSummary, "event" | "outcome" | "reason">) =>
  e.event === "tool_call" ? outcomeLabel(e) : outcomeOf(e.outcome);

/** The list's query: the search, the period as its first instant counted back from `now`, the cursor. */
export function eventsQuery(filters: AuditFilters, now: number, cursor?: string | null): string {
  const q = new URLSearchParams();
  if (filters.q?.trim()) q.set("q", filters.q.trim());
  const span = PERIODS[filters.period ?? "all"].ms;
  if (span !== null) q.set("from", new Date(now - span).toISOString());
  if (cursor) q.set("cursor", cursor);
  return q.size ? `?${q}` : "";
}

/** The trace's address from `NEXT_PUBLIC_TRACE_URL`'s template, or nothing without one or a trace. */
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
