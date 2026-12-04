import { ApiError, authHeaders, expectOk } from "@/ui";
import type { ConversationPage, KeptExchange } from "./history";
import type { Settings } from "./settings";
import { parseSse } from "./sse";
import type { StreamEvent } from "./types";

/** The part of the settings an AIsolate call needs. */
type Target = Pick<Settings, "aisolateUrl" | "airlockId" | "version">;

/**
 * A version of an airlock by the name its developer gave it, `v1` or `pilot`, with the URL to post
 * to. A gateway takes OpenAI's chat completions at its endpoint, which this chat does not speak:
 * discovery names its kind, and a version without one is a chat version.
 */
export type AirlockVersion = {
  version: string;
  description: string;
  kind?: "chat" | "gateway";
  endpoint: string;
  /** A chat version's; a gateway lists `models` instead. */
  tools?: string[];
  models?: string[];
};

/**
 * What AIsolate lists for a chat client: an airlock its token admits, with every version that runs.
 * `conversations`: the airlock keeps the person's conversations, and serves them beside its chat.
 */
export type AirlockListing = {
  id: string;
  name: string;
  description: string;
  conversations: boolean;
  versions: AirlockVersion[];
};

/**
 * How long the stream may stay silent before we give up on it. Longer than one model round, so a
 * slow answer is not mistaken for a dead connection.
 */
const STALL_TIMEOUT_MS = 120_000;

/**
 * POSTs one message to the AIsolate airlock endpoint and streams its events.
 *
 * @param conversation the chat's id, for an airlock that keeps conversations: the exchange is kept
 *     in it, and the airlock recalls the chat's earlier questions from it
 */
export async function streamChat(
  message: string,
  token: string,
  signal: AbortSignal,
  onEvent: (e: StreamEvent) => void,
  target: Target,
  conversation?: string,
): Promise<void> {
  // One discovery call per message resolves the version's endpoint; nothing here caches it, so a
  // version pulled mid-chat is caught on the very next message instead of failing silently later.
  const airlock = (await listAirlocks(token, target.aisolateUrl)).find(
    (a) => a.id === target.airlockId,
  );
  if (!airlock) throw new ApiError(404, `Airlock ${target.airlockId} is not available to you`);
  const version = airlock.versions.find((v) => v.version === target.version);
  if (!version) {
    throw new ApiError(404, `Version ${target.version} of ${airlock.name} is not available to you`);
  }
  onAIsolate(version.endpoint, target.aisolateUrl);
  // The watchdog's abort ends the request too, so events arriving late change nothing.
  const stalled = new AbortController();
  const res = await expectOk(
    await fetch(version.endpoint, {
      method: "POST",
      signal: AbortSignal.any([signal, stalled.signal]),
      headers: { ...authHeaders(token, "text/event-stream"), "Content-Type": "application/json" },
      body: JSON.stringify(conversation ? { message, conversation } : { message }),
    }),
  );
  if (!res.body) throw new ApiError(res.status, "Empty response");

  // Every event restarts the clock; nothing at all for two minutes means the stream is gone.
  let watchdog = setTimeout(() => stalled.abort(), STALL_TIMEOUT_MS);
  try {
    await Promise.race([
      parseSse(res.body, (e) => {
        clearTimeout(watchdog);
        watchdog = setTimeout(() => stalled.abort(), STALL_TIMEOUT_MS);
        onEvent(e);
      }),
      stalledAfter(stalled.signal, signal),
    ]);
  } finally {
    clearTimeout(watchdog);
  }
}

/** Never resolves; rejects when the watchdog fires, unless the user stopped the turn themselves. */
function stalledAfter(watchdog: AbortSignal, userStop: AbortSignal): Promise<never> {
  return new Promise((_, reject) =>
    watchdog.addEventListener("abort", () => {
      if (!userStop.aborted) reject(new Error("The assistant stopped responding"));
    }),
  );
}

/**
 * Deployed airlocks this user may use: every one AIsolate admits for the token, in its order, with
 * its chat versions. Gateways are left out, and so is an airlock whose versions are all gateways;
 * one that runs no version yet stays, as it had nothing to leave out.
 */
export async function listAirlocks(token: string, aisolateUrl: string): Promise<AirlockListing[]> {
  const listed = await json<AirlockListing[]>(
    await fetch(`${aisolateUrl}/v1/airlocks`, { headers: authHeaders(token) }),
  );
  return listed.flatMap((a) => {
    const chats = a.versions.filter((v) => v.kind !== "gateway");
    return a.versions.length > 0 && chats.length === 0 ? [] : [{ ...a, versions: chats }];
  });
}

/** The person's token goes to AIsolate only, whatever host a listing names. */
function onAIsolate(endpoint: string, aisolateUrl: string) {
  if (new URL(endpoint).origin !== new URL(aisolateUrl).origin) {
    throw new ApiError(502, "AIsolate named an endpoint on another host");
  }
}

/**
 * Where a version's pod serves the person's conversations: beside its chat endpoint, `/chat`
 * replaced by `/conversations`. Refused, as the chat is, when not on AIsolate's origin, and when the
 * endpoint is no chat endpoint, so no other path is ever made from it.
 */
export function historyBase(version: AirlockVersion, aisolateUrl: string): string {
  onAIsolate(version.endpoint, aisolateUrl);
  if (!/\/chat$/.test(version.endpoint)) {
    throw new ApiError(502, "AIsolate named an endpoint that is no chat endpoint");
  }
  return version.endpoint.replace(/\/chat$/, "/conversations");
}

const withCursor = (url: string, cursor?: string) =>
  cursor ? `${url}?${new URLSearchParams({ cursor })}` : url;

/** A page of the person's conversations with the airlock, newest first; the first without a cursor. */
export async function listConversations(
  token: string,
  base: string,
  cursor?: string,
): Promise<ConversationPage> {
  return historyJson<ConversationPage>(
    await fetch(withCursor(base, cursor), { method: "GET", headers: authHeaders(token) }),
  );
}

/**
 * Every exchange of one of the person's conversations, oldest first, page after page. A page that
 * brings none, or names a cursor already asked with, ends the read with what it has: asking again
 * would never end.
 */
export async function readConversation(
  token: string,
  base: string,
  id: string,
): Promise<KeptExchange[]> {
  const url = `${base}/${encodeURIComponent(id)}`;
  const exchanges: KeptExchange[] = [];
  const asked = new Set<string>();
  let cursor: string | undefined;
  for (;;) {
    const page = await historyJson<{ exchanges: KeptExchange[]; next_cursor: string | null }>(
      await fetch(withCursor(url, cursor), { method: "GET", headers: authHeaders(token) }),
    );
    exchanges.push(...page.exchanges);
    const next = page.next_cursor;
    if (!next || asked.has(next) || page.exchanges.length === 0) return exchanges;
    asked.add(next);
    cursor = next;
  }
}

/** Deletes one of the person's conversations at the airlock; one already gone (404) is deleted too. */
export async function deleteConversation(token: string, base: string, id: string): Promise<void> {
  const res = await fetch(`${base}/${encodeURIComponent(id)}`, {
    method: "DELETE",
    headers: authHeaders(token),
  });
  if (res.status !== 404) await historyOk(res);
}

/**
 * A history request's answer, as `expectOk` passes it but for a 401, which ends no session: a 401
 * is either the pod's own (no valid token) or the backend refusing one the pod took (its users'
 * issuer set apart from the pods', say, where a sign-out would meet it again at every load). A
 * failure of the history alone; whether a token is still to be had is `accessToken`'s to say.
 */
async function historyOk(res: Response): Promise<Response> {
  if (res.status === 401) throw new ApiError(401, "AIsolate refused to serve your conversations");
  return expectOk(res);
}

async function json<T>(res: Response): Promise<T> {
  return (await expectOk(res)).json() as Promise<T>;
}

async function historyJson<T>(res: Response): Promise<T> {
  return (await historyOk(res)).json() as Promise<T>;
}
