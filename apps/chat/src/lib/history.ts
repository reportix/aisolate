import { groundingOf } from "./provenance";
import type { Evidence, Grounding, Message, ToolError, Verdict } from "./types";

/**
 * The airlock's JSON answer document (`ChatAnswer`), the one a caller asking for JSON gets, as a
 * conversation's read embeds it: evidence is summaries only, never rows or text.
 */
export type AnswerDocument = { answer: string; dont_know: boolean } & Grounding & {
    evidence: {
      id: string;
      source: string;
      name: string;
      rows: number;
      data_source: string | null;
      /** The result is an outside tool server's, as the stream's evidence event said it. */
      outside: boolean;
    }[];
    /** `call_id` null: a borrowed tool the exchange could not offer. */
    tool_errors: { call_id: string | null; tool: string; error: ToolError }[];
    verification: { verified: boolean; verdicts: { name: string; verdict: Verdict["status"] }[] };
    revision: string;
    trace_id: string | null;
  };

/** One of the person's conversations, as the airlock lists it; `title` null when it cannot be read. */
export type KeptConversation = {
  id: string;
  title: string | null;
  created_at: string;
  last_exchange_at: string;
  exchanges: number;
};

/** A page of the person's conversations, newest first; `next_cursor` null on the last. */
export type ConversationPage = { conversations: KeptConversation[]; next_cursor: string | null };

/**
 * One exchange as the airlock reads it back. Unreadable (its key replaced since): question and
 * answer null. An answer larger than the airlock keeps: answer null, the question kept.
 */
export type KeptExchange = {
  position: number;
  at: string;
  version: string;
  trace_id: string | null;
  unreadable: boolean;
  question: string | null;
  answer: AnswerDocument | null;
};

const UNREADABLE = "This exchange can no longer be read.";
const NOT_KEPT = "This answer was not kept.";

/**
 * Each exchange as the user's message and the assistant's, as the stream would have left them.
 * Ids are the conversation's and the position's: the same on every read, and none shared with
 * another conversation, so opening another never hands one answer's state to the next.
 */
export function messagesFrom(exchanges: KeptExchange[], conversation: string): Message[] {
  return exchanges.flatMap((x) => {
    const said = (role: Message["role"], content: string): Message => ({
      id: `${role === "user" ? "u" : "a"}-${conversation}-${x.position}`,
      role,
      content,
      toolCalls: [],
      evidence: [],
      status: "done",
    });
    if (x.unreadable) return [said("user", UNREADABLE), said("assistant", UNREADABLE)];
    const question = said("user", x.question ?? "");
    if (!x.answer) return [question, said("assistant", NOT_KEPT)];
    return [question, { ...said("assistant", x.answer.answer), ...answered(x.answer) }];
  });
}

/** What the stream's events would have folded into the message, from the document they made. */
function answered(doc: AnswerDocument): Partial<Message> {
  const evidence = doc.evidence.map((e): Evidence => ({
    id: e.id,
    // The document names no call: its sources stand on the evidence alone.
    call_id: "",
    tool: e.source,
    entity: e.name,
    row_count: e.rows,
    columns: [],
    rule_version: "",
    rules: [],
    sql_hash: "",
    data_source: e.data_source,
    // An outside result's figures carry their note on reading back, as they did in the stream.
    outside: e.outside === true,
  }));
  // A failed call's error has no row to go on, as the document names no call; an unavailable tool
  // needs none, and the person is to learn of it on reading back as they did in the stream.
  const unavailable = doc.tool_errors.flatMap((t) =>
    t.call_id === null ? [{ tool: t.tool, error: t.error }] : [],
  );
  return {
    ...(unavailable.length > 0 && { unavailable }),
    // The done event's `grounded` is whether the exchange gathered evidence; the document always
    // carries a provenance, a plain answer's included, so it cannot tell that.
    grounded: evidence.length > 0,
    ...groundingOf(doc),
    verdicts: doc.verification.verdicts.map((v) => ({ handler: v.name, status: v.verdict })),
    evidence,
  };
}
