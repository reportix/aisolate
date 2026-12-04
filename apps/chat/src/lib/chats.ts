import type { AirlockListing } from "./api";
import type { ConversationPage, KeptConversation } from "./history";
import type { Message } from "./types";

/**
 * Where a chat's exchanges are kept: in this browser's storage, or by its airlock, which keeps the
 * person's conversations and serves them back.
 */
export type Kept = "browser" | "airlock";

/** A saved conversation: a resumable log of past exchanges, not shared conversational memory. */
export type Chat = {
  id: string;
  title: string;
  airlockId: string;
  /** Which of the airlock's versions answers; switchable, the airlock is not. */
  version: string;
  messages: Message[];
  updatedAt: number;
};

// Each user's chats are stored under their own `sub`: a shared browser never opens one user's
// answers to the next.
let owner = "";
const chatsKey = () => `aisolate.chats.${owner}`;
const activeKey = () => `aisolate.activeChatId.${owner}`;

/** Points the stores at this user's chats; called on render, so no listener runs. */
export function chatsOwner(sub: string) {
  if (sub === owner) return;
  owner = sub;
  snapshot = null;
  activeId = undefined;
  held = {};
}

/**
 * Drops this user's chats from the browser, on sign-out. Those an airlock keeps stay with it: the
 * airlock is where they live, and the person reads them again at their next sign-in.
 */
export function clearChats() {
  try {
    window.localStorage.removeItem(chatsKey());
    window.localStorage.removeItem(activeKey());
  } catch {
    // No storage: nothing was kept.
  }
  snapshot = null;
  activeId = undefined;
  held = {};
}

function loadChats(): Record<string, Chat> {
  try {
    const raw = window.localStorage.getItem(chatsKey());
    return raw ? (JSON.parse(raw) as Record<string, Chat>) : {};
  } catch {
    return {};
  }
}

function saveChats(chats: Record<string, Chat>) {
  try {
    window.localStorage.setItem(chatsKey(), JSON.stringify(chats));
  } catch {
    // Private mode or blocked storage: history lives for this page only.
  }
}

// A tiny external store, the same shape as settingsStore: components read it with
// useSyncExternalStore, and every write goes through `set` so subscribers always agree.
let snapshot: Record<string, Chat> | null = null;
const listeners = new Set<() => void>();

export const chatsStore = {
  subscribe(listener: () => void) {
    listeners.add(listener);
    return () => void listeners.delete(listener);
  },
  getSnapshot(): Record<string, Chat> {
    return (snapshot ??= loadChats());
  },
  getServerSnapshot(): Record<string, Chat> {
    return {};
  },
  set(next: Record<string, Chat>) {
    saveChats(next);
    snapshot = next;
    listeners.forEach((l) => l());
  },
};

export function upsertChat(chat: Chat) {
  chatsStore.set({ ...chatsStore.getSnapshot(), [chat.id]: chat });
}

/**
 * A chat an airlock keeps, as the page holds it: which airlock and version it talks to, no more.
 * `reading`: the read of its exchanges under way, which it takes no message during.
 */
export type HeldChat = Pick<Chat, "id" | "airlockId" | "version"> & { reading?: number };

// The chats an airlock keeps, open now or opened since: in memory alone, so no question or answer
// of theirs reaches the browser's storage. The airlock serves their exchanges again.
let held: Record<string, HeldChat> = {};
const heldListeners = new Set<() => void>();
const NONE_HELD: Record<string, HeldChat> = {};

export const heldChatsStore = {
  subscribe(listener: () => void) {
    heldListeners.add(listener);
    return () => void heldListeners.delete(listener);
  },
  getSnapshot(): Record<string, HeldChat> {
    return held;
  },
  getServerSnapshot(): Record<string, HeldChat> {
    return NONE_HELD;
  },
  set(next: Record<string, HeldChat>) {
    held = next;
    heldListeners.forEach((l) => l());
  },
};

/** Holds a chat an airlock keeps, or changes the version it talks to. */
export function holdChat(chat: HeldChat) {
  heldChatsStore.set({ ...held, [chat.id]: chat });
}

let reads = 0;

/**
 * Opens a chat an airlock keeps: held, keeping a version already picked for it, and taking no
 * message until its exchanges are read back, which would otherwise replace a message sent
 * meanwhile. Returns this read's number, for `readHeld`.
 */
export function openHeld(id: string, airlockId: string): number {
  const read = ++reads;
  holdChat({ id, airlockId, version: held[id]?.version ?? "", reading: read });
  return read;
}

/**
 * Ends a read of a held chat, whether it brought its exchanges or failed: the chat takes messages
 * again, going on with the version that answered last unless one was picked meanwhile. Whether
 * this read's exchanges are the chat's to show: not when it was opened again since, or forgotten.
 */
export function readHeld(id: string, read: number, last = ""): boolean {
  const chat = held[id];
  if (!chat || chat.reading !== read) return false;
  holdChat({ id, airlockId: chat.airlockId, version: chat.version || last });
  return true;
}

/** A chat's first save, on its first message: the airlock it is bound to is fixed from here on. */
export function startChat(chat: Pick<Chat, "id" | "title" | "airlockId" | "version">) {
  upsertChat({ ...chat, messages: [], updatedAt: Date.now() });
}

/**
 * The chat a message goes to: the one open now, else a new one started for it. Read when the message
 * is sent, never from an older render, so retrying a failed first message stays in its chat. A new
 * chat of an airlock that keeps conversations is held in memory; the airlock keeps it under its id.
 */
export function chatFor(
  text: string,
  target: Pick<Chat, "airlockId" | "version">,
  kept: Kept = "browser",
): string {
  const open = activeChatStore.getSnapshot();
  if (open && (chatsStore.getSnapshot()[open] || held[open])) {
    // A chat this browser began, now answered by an airlock that keeps conversations: held from
    // here on, so nothing on screen of it is written to the browser again.
    if (kept === "airlock" && !held[open]) holdChat({ id: open, ...target });
    return open;
  }
  const id = crypto.randomUUID();
  if (kept === "airlock") holdChat({ id, ...target });
  else startChat({ id, title: titleFrom(text), ...target });
  activeChatStore.set(id);
  return id;
}

/** Forgets a chat here: the browser's copy and the one held in memory. */
export function deleteChat(id: string) {
  if (held[id]) {
    const rest = { ...held };
    delete rest[id];
    heldChatsStore.set(rest);
  }
  if (!chatsStore.getSnapshot()[id]) return;
  const next = { ...chatsStore.getSnapshot() };
  delete next[id];
  chatsStore.set(next);
}

/**
 * Saves the open chat's messages when the browser keeps them, including mid-stream, so a reload
 * never loses more than the in-flight chunk. Opening a chat hands back the stored array itself,
 * which is skipped, so merely looking at a chat never moves it to the top. An airlock that keeps
 * conversations keeps its chats' answers, and none is written here: not even into a chat this
 * browser began before the airlock kept them.
 */
export function saveMessages(id: string, messages: Message[], kept: Kept) {
  const existing = chatsStore.getSnapshot()[id];
  if (kept === "airlock" || !existing || existing.messages === messages) return;
  upsertChat({ ...existing, messages, updatedAt: Date.now() });
}

/**
 * A saved chat's messages, to open. Nothing streams into a chat as it opens, so an answer left
 * streaming (a reload, a switch or a sign-out mid-answer) is shown as stopped.
 */
export function messagesOf(chat: Chat | undefined): Message[] {
  const messages = chat?.messages ?? [];
  return messages.some((m) => m.status === "streaming")
    ? messages.map((m) => (m.status === "streaming" ? { ...m, status: "stopped" } : m))
    : messages;
}

/**
 * A chat as the sidebar lists it, whether its airlock is still one AIsolate admits, and where it is
 * kept, which says where it is read and deleted.
 */
export type ChatRow = Pick<Chat, "id" | "title" | "airlockId" | "updatedAt"> & {
  available: boolean;
  kept: Kept;
};

/**
 * The person's conversations with an airlock, as the sidebar has read them: the pages so far, the
 * next page's cursor, and the base they are read through.
 */
export type AirlockChats = { base: string; conversations: KeptConversation[]; next: string | null };

/**
 * Each airlock's list, by its id. `"headless"`: its install keeps no conversation (the list
 * answered 404), so the airlock's chats are the browser's.
 */
export type AirlockLists = Record<string, AirlockChats | "headless">;

/** An airlock's list as read; none while it is not read yet, or when its install keeps none. */
export function listOf(lists: AirlockLists, airlockId: string): AirlockChats | undefined {
  const list = lists[airlockId];
  return typeof list === "object" ? list : undefined;
}

/** The lists without one conversation: deleted, or gone from its airlock. */
export function withoutConversation(
  lists: AirlockLists,
  airlockId: string,
  id: string,
): AirlockLists {
  const list = listOf(lists, airlockId);
  if (!list) return lists;
  const conversations = list.conversations.filter((c) => c.id !== id);
  return { ...lists, [airlockId]: { ...list, conversations } };
}

/**
 * Where an airlock's chats are kept: by the airlock when its listing says it keeps conversations,
 * unless its install answered that it keeps none. Before its list answers, the airlock's: a chat
 * started then must not reach the browser's storage.
 */
export function keptBy(
  airlock: Pick<AirlockListing, "id" | "conversations"> | undefined,
  lists: AirlockLists,
): Kept {
  return airlock?.conversations && lists[airlock.id] !== "headless" ? "airlock" : "browser";
}

/**
 * Where the open chat's messages are kept, decided by the chat as much as by its airlock: by the
 * airlock once it is held or its airlock lists it, since its messages may then be the airlock's
 * whatever a later listing says, and while its airlock is unresolved (the listing not read yet, or
 * no longer naming it), since nothing then tells; else as its airlock keeps chats.
 */
export function keptFor(
  id: string,
  airlock: Pick<AirlockListing, "id" | "conversations"> | undefined,
  lists: AirlockLists,
  heldChats: Record<string, HeldChat>,
): Kept {
  if (!airlock || heldChats[id]) return "airlock";
  const listed = Object.keys(lists).some((a) =>
    listOf(lists, a)?.conversations.some((c) => c.id === id),
  );
  return listed ? "airlock" : keptBy(airlock, lists);
}

const UNTITLED = "Untitled conversation";

/**
 * Every chat, newest first, whatever its airlock or where it is kept; one whose airlock is gone is
 * marked so. A conversation the airlock keeps under the id of a chat this browser began before it
 * kept them is listed once, as the airlock's: it holds the latest exchanges.
 */
export function listChats(
  chats: Record<string, Chat>,
  listing: AirlockListing[],
  lists: AirlockLists = {},
): ChatRow[] {
  const fromAirlocks = listing.flatMap((a): ChatRow[] => {
    const list = listOf(lists, a.id);
    if (!a.conversations || !list) return [];
    return list.conversations.map((c) => ({
      id: c.id,
      title: c.title ?? UNTITLED,
      airlockId: a.id,
      updatedAt: Date.parse(c.last_exchange_at),
      available: true,
      kept: "airlock",
    }));
  });
  const listed = new Set(fromAirlocks.map((r) => r.id));
  const fromBrowser = Object.values(chats)
    .filter((c) => !listed.has(c.id))
    .map((c): ChatRow => ({
      id: c.id,
      title: c.title,
      airlockId: c.airlockId,
      updatedAt: c.updatedAt,
      available: listing.some((a) => a.id === c.airlockId),
      kept: "browser",
    }));
  return [...fromAirlocks, ...fromBrowser].sort((a, b) => b.updatedAt - a.updatedAt);
}

/**
 * An airlock's list with a page read into it. The next page follows what was read and brings the
 * cursor after it. The first page read again, after an answer, leads with the conversations that
 * moved and keeps the later pages read and their cursor: the list is ordered by last exchange, so a
 * conversation that moved is on the first page, and the cursor still points past the last one read.
 */
export function withPage(
  list: AirlockChats | undefined,
  base: string,
  page: ConversationPage,
  which: "first" | "next",
): AirlockChats {
  const read = list?.conversations ?? [];
  const all =
    which === "next" ? [...read, ...page.conversations] : [...page.conversations, ...read];
  // Each once, where it comes first: a conversation read again replaces its older read.
  const byId = new Map<string, KeptConversation>();
  for (const c of all) if (!byId.has(c.id)) byId.set(c.id, c);
  return {
    base,
    conversations: [...byId.values()],
    next: which === "first" && list ? list.next : page.next_cursor,
  };
}

/** The first user message, trimmed to a short title. */
export function titleFrom(message: string): string {
  const trimmed = message.trim().replace(/\s+/g, " ");
  return trimmed.length > 60 ? `${trimmed.slice(0, 60)}…` : trimmed;
}

// Which saved chat (if any) is on screen, so a refresh resumes it instead of starting fresh.
let activeId: string | null | undefined;
const activeListeners = new Set<() => void>();

export const activeChatStore = {
  subscribe(listener: () => void) {
    activeListeners.add(listener);
    return () => void activeListeners.delete(listener);
  },
  getSnapshot(): string | null {
    if (activeId === undefined) {
      try {
        activeId = window.localStorage.getItem(activeKey());
      } catch {
        activeId = null;
      }
    }
    return activeId;
  },
  getServerSnapshot(): string | null {
    return null;
  },
  set(id: string | null) {
    activeId = id;
    try {
      if (id) window.localStorage.setItem(activeKey(), id);
      else window.localStorage.removeItem(activeKey());
    } catch {
      // No storage: the chat still works, it just won't resume after a refresh.
    }
    activeListeners.forEach((l) => l());
  },
};
