"use client";

import type { User } from "oidc-client-ts";
import { ApiError, Banner, UserMenu, Unauthorized, displayName } from "@/ui";
import { useEffect, useEffectEvent, useMemo, useRef, useState, useSyncExternalStore } from "react";
import { AuthGate } from "@/components/AuthGate";
import { Composer } from "@/components/Composer";
import { MessageList } from "@/components/MessageList";
import { Sidebar } from "@/components/Sidebar";
import { SettingsDialog, settingsDialog } from "@/components/SettingsDialog";
import { AirlockPicker, type PickerState } from "@/components/AirlockPicker";
import { VersionPicker } from "@/components/VersionPicker";
import {
  deleteConversation,
  historyBase,
  listAirlocks,
  listConversations,
  readConversation,
  streamChat,
  type AirlockListing,
} from "@/lib/api";
import {
  activeChatStore,
  chatFor,
  chatsOwner,
  chatsStore,
  deleteChat,
  heldChatsStore,
  holdChat,
  keptBy,
  keptFor,
  listChats,
  listOf,
  messagesOf,
  openHeld,
  readHeld,
  saveMessages,
  upsertChat,
  withPage,
  withoutConversation,
  type AirlockLists,
} from "@/lib/chats";
import { reduce } from "@/lib/events";
import { messagesFrom, type ConversationPage } from "@/lib/history";
import { NotConnected, accessToken, signOut, useAIsolateUser } from "@/lib/aisolateAuth";
import {
  followLink,
  keepLink,
  openChatVersion,
  pickAirlockVersion,
  settingsStore,
  takeLink,
  withoutLink,
  type Settings,
} from "@/lib/settings";
import type { Message } from "@/lib/types";

const LISTING_FAILED = "Could not load your airlocks";
const UNAVAILABLE = "This airlock is no longer available to you, so its chats stay closed.";
export default function Page() {
  const settings = useSyncExternalStore(
    settingsStore.subscribe,
    settingsStore.getSnapshot,
    settingsStore.getServerSnapshot,
  );
  const settingsOpen = useSyncExternalStore(
    settingsDialog.subscribe,
    settingsDialog.getSnapshot,
    settingsDialog.getServerSnapshot,
  );
  const user = useAIsolateUser(settings.aisolateUrl);
  // A link (the AIsolate UI's Try it) is kept for this tab before a sign-in, whose redirect comes
  // back without the query; the shell follows it once it knows what the person may ask.
  useEffect(() => keepLink(window.location.search), []);

  return (
    <>
      <AuthGate user={user} aisolateUrl={settings.aisolateUrl}>
        {(signedIn) => <ChatShell key={signedIn.profile.sub} user={signedIn} settings={settings} />}
      </AuthGate>
      <SettingsDialog
        open={settingsOpen}
        onClose={() => settingsDialog.set(false)}
        settings={settings}
        user={user}
      />
    </>
  );
}

function ChatShell({ user, settings }: { user: User; settings: Settings }) {
  chatsOwner(user.profile.sub);
  const activeChatId = useSyncExternalStore(
    activeChatStore.subscribe,
    activeChatStore.getSnapshot,
    activeChatStore.getServerSnapshot,
  );
  const chats = useSyncExternalStore(
    chatsStore.subscribe,
    chatsStore.getSnapshot,
    chatsStore.getServerSnapshot,
  );
  const held = useSyncExternalStore(
    heldChatsStore.subscribe,
    heldChatsStore.getSnapshot,
    heldChatsStore.getServerSnapshot,
  );
  const [messages, setMessages] = useState<Message[]>(() => {
    const id = activeChatStore.getSnapshot();
    return id ? messagesOf(chatsStore.getSnapshot()[id]) : [];
  });
  const [streaming, setStreaming] = useState(false);
  const [banner, setBanner] = useState<{ message: string; retry?: () => void } | null>(null);
  const [listing, setListing] = useState<AirlockListing[] | null>(null);
  // The person's conversations with each airlock that keeps them, as read so far.
  const [lists, setLists] = useState<AirlockLists>({});
  const [reloads, setReloads] = useState(0);
  const abort = useRef<AbortController | null>(null);
  // Leaving the shell (a session lost mid-answer) stops the stream it can no longer save.
  useEffect(() => () => abort.current?.abort(), []);
  // The chat a stream started against, so a mid-stream chat switch can tell its own late updates
  // apart from stale ones meant for whatever is no longer on screen.
  const activeChatIdRef = useRef(activeChatId);
  useEffect(() => {
    activeChatIdRef.current = activeChatId;
  }, [activeChatId]);

  // A link is followed once, with the first list of what the person may ask: to the airlock and
  // version it names, in a new chat (the chat left open answers from its own airlock), when the list
  // has them; else the chat keeps what it had and says why, never answering from another version.
  const [linkNotice, setLinkNotice] = useState<string | null>(null);
  const linkTaken = useRef(false);
  const followOnce = useEffectEvent((found: AirlockListing[]) => {
    if (linkTaken.current) return;
    linkTaken.current = true;
    const read = followLink(settingsStore.getSnapshot(), takeLink(window.location.search), found);
    // Taken once: a reload must not take it again and close the chat it opened.
    const left = withoutLink(window.location.href);
    if (left !== window.location.href) window.history.replaceState(window.history.state, "", left);
    setLinkNotice(read.notice);
    if (!read.followed) return;
    settingsStore.set(read.settings);
    activeChatStore.set(null);
    setMessages([]);
  });

  // A token AIsolate no longer takes ends the session. No banner needed: signing out lands on the
  // identity provider's login page.
  const signedOut = async (e: unknown) => {
    if (!(e instanceof NotConnected || e instanceof Unauthorized)) return false;
    await signOut(settings.aisolateUrl);
    return true;
  };

  // A chat the airlock keeps, read back: after the part this browser holds of one it began before
  // the airlock kept conversations. It takes no message until then (openHeld), and goes on with the
  // version that answered last, as a saved chat goes on with its own.
  const openKept = async (airlockId: string, base: string, id: string) => {
    const read = openHeld(id, airlockId);
    const earlier = messagesOf(chatsStore.getSnapshot()[id]);
    setMessages(earlier);
    try {
      const exchanges = await readConversation(await accessToken(settings.aisolateUrl), base, id);
      const latest = readHeld(id, read, exchanges.at(-1)?.version);
      if (latest && activeChatStore.getSnapshot() === id) {
        setMessages([...earlier, ...messagesFrom(exchanges, id)]);
      }
    } catch (e) {
      const latest = readHeld(id, read);
      if (await signedOut(e)) return;
      if (!latest || activeChatStore.getSnapshot() !== id) return;
      if (e instanceof ApiError && e.status === 404) {
        // Removed since the list was read: idle past its airlock's retention, or deleted elsewhere.
        setLists((ls) => withoutConversation(ls, airlockId, id));
        setBanner({ message: "This conversation is no longer kept." });
        return;
      }
      setBanner({
        message: "Could not load this conversation",
        retry: () => {
          setBanner(null);
          void openKept(airlockId, base, id);
        },
      });
    }
  };

  // A reload resumes the chat left open; one the airlock keeps, once its list names it, with the
  // part this browser holds of one it began before the airlock kept conversations.
  const resume = (airlockId: string, base: string, page: ConversationPage) => {
    const open = activeChatStore.getSnapshot();
    if (!open || heldChatsStore.getSnapshot()[open]) return;
    if (page.conversations.some((c) => c.id === open)) void openKept(airlockId, base, open);
  };

  // A page of the person's conversations with an airlock, the first without a cursor, read through
  // its newest version the person may ask: every version of an airlock serves the same ones.
  const readList = async (airlock: AirlockListing, cursor?: string) => {
    const newest = airlock.versions.at(-1);
    if (!newest) return;
    try {
      const base = historyBase(newest, settings.aisolateUrl);
      const page = await listConversations(await accessToken(settings.aisolateUrl), base, cursor);
      const which = cursor ? "next" : "first";
      setLists((ls) => ({
        ...ls,
        [airlock.id]: withPage(listOf(ls, airlock.id), base, page, which),
      }));
      if (!cursor) resume(airlock.id, base, page);
    } catch (e) {
      if (await signedOut(e)) return;
      if (e instanceof ApiError && e.status === 404) {
        // An install without a backend keeps no conversation: the browser keeps this airlock's
        // chats, which still name their ids for the airlock's own recall.
        setLists((ls) => ({ ...ls, [airlock.id]: "headless" }));
        return;
      }
      setBanner({
        message: `Could not load your conversations with ${airlock.name}`,
        retry: () => {
          setBanner(null);
          void readList(airlock, cursor);
        },
      });
    }
  };

  // Deleted at the airlock; one it no longer has is gone all the same.
  const deleteKept = async (airlockId: string, base: string, id: string) => {
    try {
      await deleteConversation(await accessToken(settings.aisolateUrl), base, id);
    } catch (e) {
      if (await signedOut(e)) return;
      setBanner({
        message: "Could not delete this conversation",
        retry: () => {
          setBanner(null);
          void deleteKept(airlockId, base, id);
        },
      });
      return;
    }
    setLists((ls) => withoutConversation(ls, airlockId, id));
    // With the part this browser holds of a chat it began before the airlock kept it.
    deleteChat(id);
    if (activeChatStore.getSnapshot() === id) onNewChat();
  };

  // Each airlock that keeps conversations lists the person's, with every list of airlocks read.
  const readLists = useEffectEvent((found: AirlockListing[]) => {
    found.filter((a) => a.conversations).forEach((a) => void readList(a));
  });

  // The airlocks AIsolate admits for this user: the sidebar's projects. The airlock pods serve
  // this list, so it fails while they are down; a load that succeeds again takes its banner away.
  useEffect(() => {
    let cancelled = false;
    listAirlocks(user.access_token, settings.aisolateUrl)
      .then((found) => {
        if (cancelled) return;
        setListing(found);
        setBanner((shown) => (shown?.message === LISTING_FAILED ? null : shown));
        followOnce(found);
        readLists(found);
      })
      .catch(
        () =>
          !cancelled &&
          setBanner({
            message: LISTING_FAILED,
            retry: () => {
              setBanner(null);
              setReloads((n) => n + 1);
            },
          }),
      );
    return () => {
      cancelled = true;
    };
  }, [settings.aisolateUrl, user, reloads]);

  const rows = useMemo(() => listing && listChats(chats, listing, lists), [chats, listing, lists]);
  const more = useMemo(
    () =>
      (listing ?? []).flatMap((a) =>
        a.conversations && listOf(lists, a.id)?.next ? [{ airlockId: a.id, name: a.name }] : [],
      ),
    [listing, lists],
  );

  // Where a new chat goes. A stale or preset airlock is dropped, a version it no longer lists
  // falls to its newest; the only airlock there is is selected without asking.
  useEffect(() => {
    if (!listing) return;
    const chosen = pickAirlockVersion(settings, listing);
    if (chosen.airlockId !== settings.airlockId || chosen.version !== settings.version) {
      settingsStore.set({ ...settings, ...chosen });
    }
  }, [listing, settings]);

  // Who answers: the open chat's own airlock, never another — else the airlock a new chat goes to.
  // An airlock that is gone resolves to nothing at all.
  const activeChat = activeChatId ? (chats[activeChatId] ?? held[activeChatId]) : undefined;
  const airlockId = (activeChat ?? settings).airlockId;
  const current = listing?.find((a) => a.id === airlockId);
  const unavailable = Boolean(listing && airlockId && !current);
  // What the pill offers: an open chat its own airlock, a new chat every airlock.
  const offered = activeChat ? (current ? [current] : []) : (listing ?? []);
  // Which of its versions answers. An open chat's own, always: one the listing no longer has for
  // the person is kept, said, and answers nothing until the person picks another. A new chat's
  // setting while the airlock lists it, else its newest. An airlock that runs no version yet takes
  // no message.
  const versions = current?.versions ?? [];
  const own = activeChat && listing ? openChatVersion(activeChat, listing) : null;
  const version = own ? own.version : pickAirlockVersion(activeChat ?? settings, offered).version;
  const versionGone = own?.notice ?? null;
  // A chat the airlock keeps takes no message while it is read back: its exchanges would replace it.
  const reading = Boolean(activeChatId && held[activeChatId]?.reading);
  const ready = Boolean(current && version && !versionGone && !reading);
  const pickerState: PickerState =
    banner?.message === LISTING_FAILED
      ? "failed"
      : !listing
        ? "loading"
        : offered.length === 0
          ? "none"
          : "ready";

  // Saves the open chat whenever its messages change, when the browser keeps it: decided by the
  // chat, so a listing read again (the airlock gone, or keeping no more) never writes the airlock's
  // answers on screen. Writes on every streamed chunk; throttle if that shows up as a perf problem.
  const activeKept = activeChatId ? keptFor(activeChatId, current, lists, held) : "airlock";
  useEffect(() => {
    if (activeChatId) saveMessages(activeChatId, messages, activeKept);
  }, [activeChatId, messages, activeKept]);

  // A new chat goes where the pill points; an open chat keeps its airlock.
  const onPickAirlock = (id: string) => {
    setLinkNotice(null);
    if (!activeChat) settingsStore.set({ ...settings, airlockId: id, version: "" });
  };
  // A new chat's version is a setting; an open chat switches its own, the airlock staying.
  const onPickVersion = (picked: string) => {
    setLinkNotice(null);
    const saved = activeChatId ? chats[activeChatId] : undefined;
    const kept = activeChatId ? held[activeChatId] : undefined;
    if (saved) upsertChat({ ...saved, version: picked });
    else if (kept) holdChat({ ...kept, version: picked });
    else settingsStore.set({ ...settings, version: picked });
  };

  const send = async (text: string) => {
    if (!current) return;
    setBanner(null);
    // A fresh chat is saved on its first message, or held for an airlock that keeps conversations:
    // nothing is kept for a chat nobody used. Its airlock is fixed here, for good.
    const kept = keptBy(current, lists);
    const chatId = chatFor(text, { airlockId, version }, kept);

    // Guards every update below: if the user switches to another chat mid-stream, this stream's
    // own late events must not go on writing into whatever is on screen now.
    const stillActive = () => activeChatIdRef.current === chatId;
    const patchLast = (fn: (m: Message) => Message) => {
      if (!stillActive()) return;
      setMessages((ms) => ms.map((m, i) => (i === ms.length - 1 ? fn(m) : m)));
    };

    const id = crypto.randomUUID();
    setMessages((ms) => [
      ...ms,
      { id: `u-${id}`, role: "user", content: text, toolCalls: [], evidence: [], status: "done" },
      {
        id: `a-${id}`,
        role: "assistant",
        content: "",
        toolCalls: [],
        evidence: [],
        status: "streaming",
      },
    ]);
    setStreaming(true);
    const controller = new AbortController();
    abort.current = controller;
    try {
      const token = await accessToken(settings.aisolateUrl);
      await streamChat(
        text,
        token,
        controller.signal,
        (e) => patchLast((m) => reduce(m, e)),
        { aisolateUrl: settings.aisolateUrl, airlockId, version },
        // The exchange is kept in the chat's own conversation; an install that keeps none still
        // recalls the chat's earlier questions by it.
        current.conversations ? chatId : undefined,
      );
      // A stream that ends without a done frame still has to leave the message settled.
      patchLast((m) => (m.status === "streaming" ? { ...m, status: "done" } : m));
      // Read again, the airlock's list holds the chat, newest first.
      if (kept === "airlock") void readList(current);
    } catch (e) {
      if (await signedOut(e)) return;
      if (e instanceof DOMException && e.name === "AbortError") {
        patchLast((m) => ({ ...m, status: "stopped" }));
        return;
      }
      const message =
        e instanceof ApiError && e.status === 403
          ? "You are not allowed to use this airlock."
          : e instanceof Error
            ? e.message
            : "Request failed";
      patchLast((m) => ({ ...m, status: "error", error: message }));
      if (stillActive()) {
        setBanner({
          message,
          retry: e instanceof ApiError && e.status === 403 ? undefined : () => void send(text),
        });
      }
    } finally {
      abort.current = null;
      setStreaming(false);
    }
  };

  const onNewChat = () => {
    abort.current?.abort();
    setBanner(null);
    activeChatStore.set(null);
    setMessages([]);
  };

  const onSelectChat = (id: string) => {
    if (id === activeChatId) return;
    abort.current?.abort();
    setBanner(null);
    activeChatStore.set(id);
    const row = rows?.find((r) => r.id === id);
    const list = row?.kept === "airlock" ? listOf(lists, row.airlockId) : undefined;
    if (row && list) void openKept(row.airlockId, list.base, id);
    else setMessages(messagesOf(chatsStore.getSnapshot()[id]));
  };

  const onDeleteChat = (id: string) => {
    const row = rows?.find((r) => r.id === id);
    const list = row?.kept === "airlock" ? listOf(lists, row.airlockId) : undefined;
    if (row && list) {
      void deleteKept(row.airlockId, list.base, id);
      return;
    }
    deleteChat(id);
    if (id === activeChatId) onNewChat();
  };

  const onMore = (airlockId: string) => {
    const airlock = listing?.find((a) => a.id === airlockId);
    const next = listOf(lists, airlockId)?.next;
    if (airlock && next) void readList(airlock, next);
  };

  return (
    <div className="flex h-dvh">
      <Sidebar
        rows={rows}
        more={more}
        activeChatId={activeChatId}
        account={(compact) => (
          <UserMenu
            compact={compact}
            name={displayName(user)}
            email={user.profile.email}
            onOpenSettings={() => settingsDialog.set(true)}
            onSignOut={() => void signOut(settings.aisolateUrl)}
          />
        )}
        onNewChat={onNewChat}
        onSelectChat={onSelectChat}
        onDeleteChat={onDeleteChat}
        onMore={onMore}
      />
      <div className="flex min-w-0 flex-1 flex-col bg-paper">
        <main className="min-h-0 flex-1 overflow-y-auto">
          <div className="mx-auto flex w-full max-w-3xl flex-col gap-4 px-6 py-8">
            {banner && (
              <Banner
                message={banner.message}
                actionLabel={banner.retry ? "Retry" : undefined}
                onAction={banner.retry}
              />
            )}
            {unavailable && !banner && <Banner message={UNAVAILABLE} />}
            {versionGone && !banner && <Banner message={versionGone} />}
            {linkNotice && (
              <Banner
                message={linkNotice}
                actionLabel="Dismiss"
                onAction={() => setLinkNotice(null)}
              />
            )}
            {messages.length === 0 && listing && !banner && (
              <Home
                airlockName={current?.name}
                description={current?.description}
                none={!listing.length}
              />
            )}
            <MessageList messages={messages} userName={displayName(user)} />
          </div>
        </main>
        <footer>
          <div className="mx-auto w-full max-w-3xl px-6 pb-6 pt-2">
            <Composer
              streaming={streaming}
              disabled={!ready}
              picker={
                <>
                  <AirlockPicker
                    options={offered}
                    selected={airlockId}
                    version={versions.length === 1 && !versionGone ? version : undefined}
                    state={pickerState}
                    onPick={onPickAirlock}
                  />
                  <VersionPicker versions={versions} selected={version} onPick={onPickVersion} />
                </>
              }
              onSend={(t) => void send(t)}
              onStop={() => abort.current?.abort()}
            />
          </div>
        </footer>
      </div>
    </div>
  );
}

/** A chat before its first message: who answers it, in the airlock's own words. */
function Home({
  airlockName,
  description,
  none,
}: {
  airlockName?: string;
  description?: string;
  none: boolean;
}) {
  if (none) {
    return (
      <section className="grid gap-3 py-12">
        <h1 className="text-2xl font-semibold tracking-tight">No airlock yet</h1>
        <p className="text-sm text-ink-secondary">No airlock is deployed for you yet.</p>
      </section>
    );
  }
  if (!airlockName) {
    return (
      <section className="grid gap-3 py-12">
        <h1 className="text-2xl font-semibold tracking-tight">Choose an airlock</h1>
        <p className="text-sm text-ink-secondary">Pick one below, next to the message box.</p>
      </section>
    );
  }
  return (
    <section className="grid gap-3 py-12">
      <h1 className="text-[1.75rem] font-semibold tracking-tight">Ask {airlockName}</h1>
      {description && <p className="text-sm text-ink-secondary">{description}</p>}
    </section>
  );
}
