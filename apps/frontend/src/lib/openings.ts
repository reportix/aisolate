import type { ChainStatus } from "./audit";
import { MOST_NOTE_CHARS, chars } from "./build";
import { number } from "./text";

// The shapes of the backend's openings endpoints (docs/api.md): an auditor requests to read one
// person's audit text, an approver decides, the requester reads it until the opening ends, and
// every step is on the record.

/** As of now, whatever the record says yet: the backend tells lapses and expiries by the clock. */
export type OpeningState =
  "requested" | "approved" | "denied" | "withdrawn" | "lapsed" | "closed" | "expired";

/**
 * A request to read the lines sealed with one person's key over a period of whole UTC days, and
 * what became of it. `subject` is the person in the key directory, null when it holds no row for
 * the key; `user` and `client` are those of the newest line under the key. A person is named as
 * the record names them: the e-mail as sent, else the username. `mine`: the caller requested it.
 */
export type Opening = {
  id: number;
  key_id: string;
  subject: string | null;
  user: string | null;
  client: string | null;
  from: string;
  to: string;
  space: string | null;
  airlock: string | null;
  reason: string;
  requester: string;
  requester_role: "auditor" | "developer";
  state: OpeningState;
  requested_at: string;
  decided_by: string | null;
  decided_at: string | null;
  note: string | null;
  expires_at: string | null;
  ended_at: string | null;
  mine: boolean;
};

export type OpeningsPage = { openings: Opening[]; next_cursor: string | null };

/** The caller's requests, the requests of others awaiting a decision as of now, or all. */
export type OpeningsView = "mine" | "waiting" | "all";

/** Why the person's key did not open: every line the read covers stays closed. */
type KeyUnreadable = "key_changed" | "provider_changed" | "damaged" | "no_key";

/**
 * One event of the record as the backend stores it, every field of its kind, null where empty.
 * `actor` is null where no person acted: a lapse, an expiry, an approval at once.
 */
export type OpeningEventBody = { at: string; opening: number; actor: string | null } & (
  | {
      event: "requested";
      role: "auditor" | "developer";
      key_id: string;
      user: string | null;
      client: string | null;
      from: string;
      to: string;
      space: string | null;
      airlock: string | null;
      reason: string;
    }
  | { event: "approved"; note: string | null }
  | { event: "denied"; note: string }
  | { event: "withdrawn" | "lapsed" | "closed" | "expired" }
  | { event: "key_unwrapped"; provider: string; master_key_ref: string }
  | { event: "read"; lines: number; first_id: number; last_id: number }
  | { event: "unreadable"; reason: "line"; line_id: number }
  | { event: "unreadable"; reason: KeyUnreadable; lines: number }
);

/**
 * A row of the record: `event` is the stored body itself, which its hash covers. The record lists a
 * row whatever its body holds, for verify to name, so a body may be no event's.
 */
export type OpeningRecordEntry = {
  id: number;
  at: string;
  prev_hash: string;
  hash: string;
  event: OpeningEventBody | Record<string, unknown>;
};

/** The record, newest first: `next_cursor` is the next page's `before`. */
export type OpeningRecordPage = { events: OpeningRecordEntry[]; next_cursor: string | null };

/** The record's one chain, for the whole install: no space or airlock names it. */
export type OpeningsChain = Omit<ChainStatus, "space" | "airlock">;

export type OpeningAction = "approve" | "deny" | "withdraw" | "close" | "read";

/** A request as its form holds it: a blank space or airlock is every one. */
export type OpeningForm = {
  key_id: string;
  from: string;
  to: string;
  space: string;
  airlock: string;
  reason: string;
};

export const STATES: Record<OpeningState, string> = {
  requested: "Requested",
  approved: "Approved",
  denied: "Denied",
  withdrawn: "Withdrawn",
  lapsed: "Lapsed",
  closed: "Closed",
  expired: "Expired",
};

/**
 * The steps the viewer may take on the opening as of now, as the backend allows them: an approver
 * decides a request that is not theirs, its requester withdraws it, and once approved closes it or
 * reads its lines. An ended opening offers none.
 */
export function openingActions(o: Opening, approver: boolean): OpeningAction[] {
  if (o.state === "requested") {
    if (o.mine) return ["withdraw"];
    return approver ? ["approve", "deny"] : [];
  }
  return o.state === "approved" && o.mine ? ["close", "read"] : [];
}

/** Whose lines: the user, else the machine client, which has no user, else neither. */
export const concerns = (o: Pick<Opening, "user" | "client">) =>
  o.user ?? (o.client ? `client ${o.client}` : "an unnamed person");

type Scoped = Pick<Opening, "space" | "airlock">;

/** "Every space", "acme" or "acme/hr", as the audit list names a space and an airlock: a list's. */
export const scopeShort = (o: Scoped) =>
  o.space ? (o.airlock ? `${o.space}/${o.airlock}` : o.space) : "Every space";

/** "Every space", "Space acme" or "Airlock acme/hr", as the request form offers them. */
export const scopeLabel = (o: Scoped) =>
  o.space ? (o.airlock ? `Airlock ${o.space}/${o.airlock}` : `Space ${o.space}`) : "Every space";

const UNREADABLE: Record<string, string> = {
  key_changed: "the person's key is wrapped under another master key",
  provider_changed: "the person's key is wrapped by another provider",
  damaged: "the person's key is damaged",
  no_key: "the person's key is not in the key directory",
};

const lines = (n: number) => `${number(n)} ${n === 1 ? "line" : "lines"}`;

/** A note ends the sentence as written, with its full stop when it has none. */
const noted = (note: string | null) => {
  const said = note?.trim();
  if (!said) return ".";
  return `: ${said}${/[.!?]$/.test(said) ? "" : "."}`;
};

/** Every kind, by its type: a kind OpeningEventBody gains does not compile until it is here. */
const KINDS: Record<OpeningEventBody["event"], true> = {
  requested: true,
  approved: true,
  denied: true,
  withdrawn: true,
  lapsed: true,
  closed: true,
  expired: true,
  key_unwrapped: true,
  read: true,
  unreadable: true,
};

// Its own keys alone: a body claiming "toString" is no event.
const isEvent = (e: OpeningRecordEntry["event"]): e is OpeningEventBody =>
  typeof e?.event === "string" && Object.hasOwn(KINDS, e.event);

/**
 * One sentence per event; a field the event leaves empty is not said. A body of no known kind, a
 * row changed after it was written, names the kind it claims, if any.
 */
export function eventLine(e: OpeningRecordEntry["event"]): string {
  if (!isEvent(e)) {
    return typeof e?.event === "string" ? `Not a known event: ${e.event}.` : "Not a known event.";
  }
  const by = e.actor ? ` by ${e.actor}` : "";
  const forWhom = e.actor ? ` for ${e.actor}` : "";
  switch (e.event) {
    case "requested": {
      const scope =
        e.space && e.airlock
          ? `airlock ${e.space}/${e.airlock}`
          : e.space
            ? `space ${e.space}`
            : "every space";
      return `Requested${by} as ${e.role}: the lines of ${concerns(e)} from ${e.from} to ${e.to}, in ${scope}.`;
    }
    case "approved":
      return `Approved${by}${noted(e.note)}`;
    case "denied":
      return `Denied${by}${noted(e.note)}`;
    case "withdrawn":
      return `Withdrawn${by}.`;
    case "lapsed":
      return "Lapsed: no approver decided it in time.";
    case "closed":
      return `Closed${by}.`;
    case "expired":
      return "Expired: its time ran out.";
    case "key_unwrapped":
      return `Key unwrapped${forWhom}: provider ${e.provider}, master key ${e.master_key_ref}.`;
    case "read":
      return e.lines === 1
        ? `Read${by}: 1 line, ${e.first_id}.`
        : `Read${by}: ${lines(e.lines)}, ${e.first_id} to ${e.last_id}.`;
    case "unreadable":
      if (e.reason === "line") return `Unreadable${forWhom}: line ${e.line_id} cannot be opened.`;
      return `Unreadable${forWhom}: ${lines(e.lines)} cannot be opened, as ${UNREADABLE[e.reason] ?? e.reason}.`;
  }
}

const KEY_ID = /^pk_[0-9a-f]{16}$/;
const DATE = /^\d{4}-\d{2}-\d{2}$/;

const blank = (s: string) => s.trim() === "";

/** A day that exists, written as the backend reads it: 2026-02-30 is none. */
function isDate(s: string): boolean {
  if (!DATE.test(s)) return false;
  const day = new Date(`${s}T00:00:00Z`);
  return !Number.isNaN(day.getTime()) && day.toISOString().startsWith(s);
}

function dateProblem(field: "from" | "to", value: string): string | null {
  if (blank(value)) return `${field}: required, a date (2026-10-16)`;
  return isDate(value) ? null : `${field}: a date, yyyy-MM-dd (2026-10-16)`;
}

/**
 * What the backend would refuse in the request, in its words, before it is sent. The longest
 * period is the install's setting, which the backend alone knows and checks.
 */
export function requestProblems(f: OpeningForm): string[] {
  const problems: string[] = [];
  if (!KEY_ID.test(f.key_id)) {
    problems.push("key_id: pk_ and 16 hex digits, as a sealed line names the person's key");
  }
  if (!blank(f.airlock) && blank(f.space)) problems.push("airlock: only with its space");
  const from = dateProblem("from", f.from);
  const to = dateProblem("to", f.to);
  if (from) problems.push(from);
  if (to) problems.push(to);
  // Both written as yyyy-MM-dd: their text sorts as their days do.
  if (!from && !to && f.to < f.from) problems.push("to: not before from");
  // Counted as the backend counts a note: in characters, not in UTF-16 units.
  const reason = chars(f.reason);
  if (blank(f.reason)) problems.push("reason: required");
  else if (reason > MOST_NOTE_CHARS) {
    problems.push(`reason: at most ${MOST_NOTE_CHARS} characters, not ${reason}`);
  }
  return problems;
}

/**
 * The audit list's query for exactly the opening's lines: its key, its period and its scope, and
 * the opening, so the lines it covers come with their text.
 */
export function linesQuery(o: Opening): URLSearchParams {
  const q = new URLSearchParams({
    opening: String(o.id),
    key_id: o.key_id,
    from: o.from,
    to: o.to,
  });
  if (o.space) q.set("space", o.space);
  if (o.airlock) q.set("airlock", o.airlock);
  return q;
}
