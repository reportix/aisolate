import { beforeEach, describe, expect, it, vi } from "vitest";
import type { AirlockChats, AirlockLists, Chat, Kept } from "../chats";
import type { KeptConversation } from "../history";
import type { Message } from "../types";

function memoryStorage(): Storage {
  const map = new Map<string, string>();
  return {
    get length() {
      return map.size;
    },
    clear: () => map.clear(),
    getItem: (k) => map.get(k) ?? null,
    key: (i) => [...map.keys()][i] ?? null,
    removeItem: (k) => void map.delete(k),
    setItem: (k, v) => void map.set(k, v),
  };
}

async function freshModule(localStorage = memoryStorage()) {
  vi.resetModules();
  vi.stubGlobal("window", { localStorage });
  return import("../chats");
}

const entries = (storage: Storage) =>
  Array.from({ length: storage.length }, (_, i) => {
    const key = storage.key(i) ?? "";
    return [key, storage.getItem(key)] as const;
  });

/** A question and its answer, as the stream leaves them. */
const answered = (question: string, answer: string): Message[] => [
  { id: "u-1", role: "user", content: question, toolCalls: [], evidence: [], status: "done" },
  { id: "a-1", role: "assistant", content: answer, toolCalls: [], evidence: [], status: "done" },
];

const chat = (id: string, updatedAt: number): Chat => ({
  id,
  title: id,
  airlockId: "acme-hr",
  version: "v1",
  messages: [],
  updatedAt,
});

describe("titleFrom", () => {
  it("givenShortMessage_whenTitling_thenKeepsItWhole", async () => {
    // Arrange
    const { titleFrom } = await freshModule();
    // Act / Assert
    expect(titleFrom("  What is my salary?  ")).toBe("What is my salary?");
  });

  it("givenLongMessage_whenTitling_thenTruncatesWithEllipsis", async () => {
    // Arrange
    const { titleFrom } = await freshModule();
    const long = "a".repeat(80);
    // Act
    const title = titleFrom(long);
    // Assert
    expect(title).toBe(`${"a".repeat(60)}…`);
  });

  it("givenInternalNewlinesAndSpaces_whenTitling_thenCollapsesToSingleSpaces", async () => {
    // Arrange
    const { titleFrom } = await freshModule();
    // Act / Assert
    expect(titleFrom("What is\n\nmy   salary?")).toBe("What is my salary?");
  });
});

describe("listChats", () => {
  const listing = [
    { id: "hr", name: "HR", description: "", conversations: false, versions: [] },
    { id: "finance", name: "Finance", description: "", conversations: false, versions: [] },
  ];
  const on = (airlockId: string, id: string, updatedAt: number): Chat => ({
    ...chat(id, updatedAt),
    airlockId,
  });

  it("givenChatsOfSeveralAirlocks_whenListing_thenOneListNewestFirstWhateverTheAirlock", async () => {
    // Arrange
    const { listChats } = await freshModule();
    const chats = {
      a: on("finance", "a", 1),
      b: on("gone-old", "b", 2),
      c: on("gone-new", "c", 5),
      d: on("hr", "d", 3),
    };
    // Act
    const rows = listChats(chats, listing);
    // Assert
    expect(rows.map((r) => r.id)).toEqual(["c", "d", "b", "a"]);
  });

  it("givenAChatOfAnAirlockNoLongerListed_whenListing_thenItIsMarkedUnavailable", async () => {
    // Arrange
    const { listChats } = await freshModule();
    // Act
    const rows = listChats({ a: on("hr", "a", 1), b: on("gone", "b", 2) }, listing);
    // Assert
    expect(rows.map((r) => [r.id, r.available])).toEqual([
      ["b", false],
      ["a", true],
    ]);
  });

  it("givenConversationsAnAirlockKeeps_whenListing_thenTheyMergeWithTheBrowsersNewestFirst", async () => {
    // Arrange
    const { listChats } = await freshModule();
    const keeping = [
      { id: "hr", name: "HR", description: "", conversations: true, versions: [] },
      listing[1],
    ];
    const lists = {
      hr: {
        base: "http://localhost:8080/v1/spaces/s/airlocks/hr/versions/v1/conversations",
        conversations: [
          kept("notice-period", "What is my notice period?", "2026-12-03T10:16:05Z"),
          kept("unreadable-title", null, "2026-12-01T08:00:00Z"),
        ],
        next: null,
      },
    };
    const chats = {
      budget: on("finance", "budget", Date.parse("2026-12-02T09:00:00Z")),
      // A chat this browser began before HR kept conversations, which HR has kept since.
      "notice-period": on("hr", "notice-period", Date.parse("2026-11-20T09:00:00Z")),
    };
    // Act
    const rows = listChats(chats, keeping, lists);
    // Assert
    expect(rows.map((r) => [r.id, r.title, r.kept])).toEqual([
      ["notice-period", "What is my notice period?", "airlock"],
      ["budget", "budget", "browser"],
      ["unreadable-title", "Untitled conversation", "airlock"],
    ]);
  });

  it("givenAnInstallThatKeepsNoConversation_whenListing_thenTheAirlocksChatsAreTheBrowsers", async () => {
    // Arrange
    const { listChats } = await freshModule();
    const keeping = [{ id: "hr", name: "HR", description: "", conversations: true, versions: [] }];
    // Act
    const rows = listChats({ a: on("hr", "a", 1) }, keeping, { hr: "headless" });
    // Assert
    expect(rows.map((r) => [r.id, r.kept])).toEqual([["a", "browser"]]);
  });
});

const kept = (id: string, title: string | null, lastExchangeAt: string): KeptConversation => ({
  id,
  title,
  created_at: lastExchangeAt,
  last_exchange_at: lastExchangeAt,
  exchanges: 1,
});

describe("keptBy", () => {
  const hr = (conversations: boolean) => ({ id: "hr", conversations });
  const list: AirlockChats = { base: "b", conversations: [], next: null };

  it.each<{ name: string; conversations: boolean; lists: AirlockLists; where: Kept }>([
    {
      name: "givenAnAirlockThatKeepsConversations_whenKeptBy_thenItsChatsAreKeptByTheAirlock",
      conversations: true,
      lists: { hr: list },
      where: "airlock",
    },
    {
      name: "givenItsListNotReadYet_whenKeptBy_thenItsChatsAreKeptByTheAirlock",
      conversations: true,
      lists: {},
      where: "airlock",
    },
    {
      name: "givenAnInstallThatKeepsNone_whenKeptBy_thenItsChatsAreKeptByTheBrowser",
      conversations: true,
      lists: { hr: "headless" },
      where: "browser",
    },
    {
      name: "givenAnAirlockThatKeepsNone_whenKeptBy_thenItsChatsAreKeptByTheBrowser",
      conversations: false,
      lists: {},
      where: "browser",
    },
  ])("$name", async ({ conversations, lists, where }) => {
    // Arrange
    const { keptBy } = await freshModule();
    // Act / Assert
    expect(keptBy(hr(conversations), lists)).toBe(where);
  });
});

describe("keptFor", () => {
  const hr = (conversations: boolean) => ({ id: "hr", conversations });
  const listing = (id: string): AirlockChats => ({
    base: "b",
    conversations: [kept(id, "What is my salary?", "2026-12-03T10:16:05Z")],
    next: null,
  });
  const HELD = { salary: { id: "salary", airlockId: "hr", version: "v1" } };

  it.each<{
    name: string;
    airlock: { id: string; conversations: boolean } | undefined;
    lists: AirlockLists;
    held: Record<string, { id: string; airlockId: string; version: string }>;
    where: Kept;
  }>([
    {
      name: "givenItsAirlockGoneFromTheListing_whenKeptFor_thenTheOpenChatIsKeptByTheAirlock",
      airlock: undefined,
      lists: {},
      held: {},
      where: "airlock",
    },
    {
      name: "givenAHeldChatWhoseAirlockNoLongerKeepsConversations_whenKeptFor_thenTheOpenChatIsKeptByTheAirlock",
      airlock: hr(false),
      lists: {},
      held: HELD,
      where: "airlock",
    },
    {
      name: "givenAChatItsAirlockListsThatNoLongerKeepsConversations_whenKeptFor_thenTheOpenChatIsKeptByTheAirlock",
      airlock: hr(false),
      lists: { hr: listing("salary") },
      held: {},
      where: "airlock",
    },
    {
      name: "givenItsAirlocksListPending_whenKeptFor_thenTheOpenChatIsKeptByTheAirlock",
      airlock: hr(true),
      lists: {},
      held: {},
      where: "airlock",
    },
    {
      name: "givenAnInstallThatKeepsNone_whenKeptFor_thenTheOpenChatIsKeptByTheBrowser",
      airlock: hr(true),
      lists: { hr: "headless" },
      held: {},
      where: "browser",
    },
    {
      name: "givenAnAirlockThatKeepsNone_whenKeptFor_thenTheOpenChatIsKeptByTheBrowser",
      airlock: hr(false),
      lists: {},
      held: {},
      where: "browser",
    },
  ])("$name", async ({ airlock, lists, held, where }) => {
    // Arrange
    const { keptFor } = await freshModule();
    // Act / Assert
    expect(keptFor("salary", airlock, lists, held)).toBe(where);
  });

  it.each([
    {
      name: "givenABrowserChatAnsweredByItsAirlockThatKeptIt_whenItsAirlockGoneFromTheListing_thenNoneOfTheAirlocksAnswersIsWritten",
      airlock: undefined,
    },
    {
      name: "givenABrowserChatAnsweredByItsAirlockThatKeptIt_whenItsAirlockNoLongerKeepingConversations_thenNoneOfTheAirlocksAnswersIsWritten",
      airlock: hr(false),
    },
  ])("$name", async ({ airlock }) => {
    // Arrange
    const storage = memoryStorage();
    const {
      activeChatStore,
      chatFor,
      chatsOwner,
      heldChatsStore,
      keptFor,
      saveMessages,
      upsertChat,
    } = await freshModule(storage);
    chatsOwner("elena");
    upsertChat({ ...chat("salary", 1), airlockId: "hr" });
    activeChatStore.set("salary");
    const id = chatFor("And my bonus?", { airlockId: "hr", version: "v1" }, "airlock");
    const shown = answered("And my bonus?", "Your bonus is 4,000 EUR.");
    // Act
    saveMessages(id, shown, keptFor(id, airlock, {}, heldChatsStore.getSnapshot()));
    // Assert
    expect(JSON.stringify(Object.fromEntries(entries(storage)))).not.toContain("4,000 EUR");
  });
});

describe("openHeld", () => {
  it("givenAConversationBeingRead_whenItsExchangesArrive_thenItTakesMessagesAgainWithTheVersionThatAnsweredLast", async () => {
    // Arrange
    const { heldChatsStore, openHeld, readHeld } = await freshModule();
    const read = openHeld("salary", "hr");
    const reading = heldChatsStore.getSnapshot().salary.reading;
    // Act
    const applies = readHeld("salary", read, "v2");
    // Assert
    expect(reading).toBeTruthy();
    expect(applies).toBe(true);
    expect(heldChatsStore.getSnapshot().salary).toEqual({
      id: "salary",
      airlockId: "hr",
      version: "v2",
    });
  });

  it("givenAVersionPickedWhileTheConversationWasRead_whenItsExchangesArrive_thenThePickStays", async () => {
    // Arrange
    const { heldChatsStore, holdChat, openHeld, readHeld } = await freshModule();
    const read = openHeld("salary", "hr");
    holdChat({ ...heldChatsStore.getSnapshot().salary, version: "pilot" });
    // Act
    readHeld("salary", read, "v1");
    // Assert
    expect(heldChatsStore.getSnapshot().salary.version).toBe("pilot");
  });

  it("givenTheConversationOpenedAgainWhileItWasRead_whenTheFirstReadArrives_thenItChangesNothing", async () => {
    // Arrange
    const { heldChatsStore, openHeld, readHeld } = await freshModule();
    const first = openHeld("salary", "hr");
    const again = openHeld("salary", "hr");
    // Act
    const applies = readHeld("salary", first, "v1");
    // Assert
    expect(applies).toBe(false);
    expect(heldChatsStore.getSnapshot().salary.reading).toBe(again);
    expect(heldChatsStore.getSnapshot().salary.version).toBe("");
  });
});

describe("withPage", () => {
  const BASE = "http://localhost:8080/v1/spaces/s/airlocks/hr/versions/v1/conversations";
  const read: AirlockChats = {
    base: BASE,
    conversations: [
      kept("b", "B", "2026-12-03T10:00:00Z"),
      kept("c", "C", "2026-12-02T10:00:00Z"),
      kept("d", "D", "2026-12-01T10:00:00Z"),
    ],
    next: "after-d",
  };

  it("givenTheNextPage_whenRead_thenItsConversationsFollowAndItsCursorIsTheNext", async () => {
    // Arrange
    const { withPage } = await freshModule();
    const page = { conversations: [kept("e", "E", "2026-11-30T10:00:00Z")], next_cursor: null };
    // Act
    const list = withPage(read, BASE, page, "next");
    // Assert
    expect(list.conversations.map((c) => c.id)).toEqual(["b", "c", "d", "e"]);
    expect(list.next).toBeNull();
  });

  it("givenTheFirstPageReadAgainAfterAnAnswer_whenRead_thenTheMovedOneLeadsAndThePagesReadStay", async () => {
    // Arrange
    const { withPage } = await freshModule();
    const page = {
      conversations: [
        kept("c", "C", "2026-12-04T09:00:00Z"),
        kept("b", "B", "2026-12-03T10:00:00Z"),
      ],
      next_cursor: "after-b",
    };
    // Act
    const list = withPage(read, BASE, page, "first");
    // Assert
    expect(list.conversations.map((c) => [c.id, c.last_exchange_at])).toEqual([
      ["c", "2026-12-04T09:00:00Z"],
      ["b", "2026-12-03T10:00:00Z"],
      ["d", "2026-12-01T10:00:00Z"],
    ]);
    expect(list.next).toBe("after-d");
  });
});

describe("chatsStore", () => {
  it("givenChatUpserted_whenReadBack_thenItRoundTripsThroughStorage", async () => {
    // Arrange
    const { chatsStore, upsertChat } = await freshModule();
    const c = chat("a", 1);
    // Act
    upsertChat(c);
    // Assert
    expect(chatsStore.getSnapshot()).toEqual({ a: c });
  });

  it("givenChatDeleted_whenReadBack_thenItIsGone", async () => {
    // Arrange
    const { chatsStore, upsertChat, deleteChat } = await freshModule();
    upsertChat(chat("a", 1));
    upsertChat(chat("b", 2));
    // Act
    deleteChat("a");
    // Assert
    expect(Object.keys(chatsStore.getSnapshot())).toEqual(["b"]);
  });

  it("givenSubscriber_whenChatUpserted_thenListenerFires", async () => {
    // Arrange
    const { chatsStore, upsertChat } = await freshModule();
    const listener = vi.fn();
    chatsStore.subscribe(listener);
    // Act
    upsertChat(chat("a", 1));
    // Assert
    expect(listener).toHaveBeenCalledTimes(1);
  });
});

describe("activeChatStore", () => {
  beforeEach(() => vi.unstubAllGlobals());

  it("givenIdSet_whenReadBack_thenItRoundTripsThroughStorage", async () => {
    // Arrange
    const { activeChatStore } = await freshModule();
    // Act
    activeChatStore.set("a");
    // Assert
    expect(activeChatStore.getSnapshot()).toBe("a");
  });

  it("givenIdSetThenCleared_whenReadBack_thenItIsNull", async () => {
    // Arrange
    const { activeChatStore } = await freshModule();
    activeChatStore.set("a");
    // Act
    activeChatStore.set(null);
    // Assert
    expect(activeChatStore.getSnapshot()).toBeNull();
  });

  it("givenNothingStored_whenReadBack_thenItIsNull", async () => {
    // Arrange
    const { activeChatStore } = await freshModule();
    // Act / Assert
    expect(activeChatStore.getSnapshot()).toBeNull();
  });
});

describe("chatsOwner", () => {
  it("givenElenasChats_whenMarkSignsInOnTheSameBrowser_thenHeSeesNoneOfThem", async () => {
    // Arrange
    const { activeChatStore, chatsOwner, chatsStore, upsertChat } = await freshModule();
    chatsOwner("elena");
    upsertChat(chat("salary", 1));
    activeChatStore.set("salary");
    // Act
    chatsOwner("mark");
    // Assert
    expect(chatsStore.getSnapshot()).toEqual({});
    expect(activeChatStore.getSnapshot()).toBeNull();
  });

  it("givenElenasChats_whenCleared_thenTheyAreGoneFromTheBrowser", async () => {
    // Arrange
    const storage = memoryStorage();
    const { activeChatStore, chatsOwner, chatsStore, clearChats, upsertChat } =
      await freshModule(storage);
    chatsOwner("elena");
    upsertChat(chat("salary", 1));
    activeChatStore.set("salary");
    // Act
    clearChats();
    // Assert
    expect(storage.length).toBe(0);
    expect(chatsStore.getSnapshot()).toEqual({});
    expect(activeChatStore.getSnapshot()).toBeNull();
  });

  it.each([
    {
      name: "givenElenasChatHeldInMemory_whenCleared_thenItIsGone",
      leave: (m: Awaited<ReturnType<typeof freshModule>>) => m.clearChats(),
    },
    {
      name: "givenElenasChatHeldInMemory_whenMarkSignsIn_thenItIsGone",
      leave: (m: Awaited<ReturnType<typeof freshModule>>) => m.chatsOwner("mark"),
    },
  ])("$name", async ({ leave }) => {
    // Arrange
    const chats = await freshModule();
    chats.chatsOwner("elena");
    chats.chatFor("What is my salary?", { airlockId: "acme-hr", version: "v1" }, "airlock");
    // Act
    leave(chats);
    // Assert
    expect(chats.heldChatsStore.getSnapshot()).toEqual({});
  });
});

describe("chatFor", () => {
  const hr = { airlockId: "acme-hr", version: "v1" };

  it("givenNoOpenChat_whenAFailedFirstMessageIsRetried_thenBothLandInOneChat", async () => {
    // Arrange
    const { activeChatStore, chatFor, chatsStore } = await freshModule();
    const first = chatFor("What is my salary?", hr);
    // Act
    const retried = chatFor("What is my salary?", hr);
    // Assert
    expect(retried).toBe(first);
    expect(Object.keys(chatsStore.getSnapshot())).toEqual([first]);
    expect(activeChatStore.getSnapshot()).toBe(first);
  });

  it("givenNoOpenChatOfAnAirlockThatKeepsConversations_whenAFailedFirstMessageIsRetried_thenBothLandInOneChatHeldInMemory", async () => {
    // Arrange
    const { activeChatStore, chatFor, chatsStore, heldChatsStore } = await freshModule();
    const first = chatFor("What is my salary?", hr, "airlock");
    // Act
    const retried = chatFor("What is my salary?", hr, "airlock");
    // Assert
    expect(retried).toBe(first);
    expect(chatsStore.getSnapshot()).toEqual({});
    expect(heldChatsStore.getSnapshot()).toEqual({ [first]: { id: first, ...hr } });
    expect(activeChatStore.getSnapshot()).toBe(first);
  });

  it.each([
    {
      name: "givenAnAirlockThatKeepsConversations_whenAChatIsAskedAndAnswered_thenTheBrowserKeepsNothing",
      kept: "airlock" as const,
      saved: false,
    },
    {
      name: "givenAnAirlockThatKeepsNone_whenAChatIsAskedAndAnswered_thenTheBrowserKeepsIt",
      kept: "browser" as const,
      saved: true,
    },
  ])("$name", async ({ kept, saved }) => {
    // Arrange
    const storage = memoryStorage();
    const { chatFor, chatsOwner, saveMessages } = await freshModule(storage);
    chatsOwner("elena");
    const id = chatFor("What is my salary?", hr, kept);
    // Act
    saveMessages(id, answered("What is my salary?", "Your gross salary is 78,000 EUR."), kept);
    // Assert
    const stored = JSON.stringify(Object.fromEntries(entries(storage)));
    expect(stored.includes("What is my salary?")).toBe(saved);
    expect(stored.includes("78,000 EUR")).toBe(saved);
  });

  it("givenABrowserChatOfAnAirlockThatNowKeepsConversations_whenAnswered_thenTheNewAnswerIsNotWritten", async () => {
    // Arrange
    const storage = memoryStorage();
    const { activeChatStore, chatFor, chatsOwner, saveMessages, upsertChat } =
      await freshModule(storage);
    chatsOwner("elena");
    upsertChat(chat("salary", 1));
    activeChatStore.set("salary");
    const id = chatFor("And my bonus?", hr, "airlock");
    // Act
    saveMessages(id, answered("And my bonus?", "Your bonus is 4,000 EUR."), "airlock");
    // Assert
    expect(id).toBe("salary");
    expect(JSON.stringify(Object.fromEntries(entries(storage)))).not.toContain("4,000 EUR");
  });

  it("givenAnOpenChat_whenAMessageIsSent_thenItGoesToThatChat", async () => {
    // Arrange
    const { activeChatStore, chatFor, chatsStore, upsertChat } = await freshModule();
    upsertChat(chat("salary", 1));
    activeChatStore.set("salary");
    // Act
    const id = chatFor("And my bonus?", hr);
    // Assert
    expect(id).toBe("salary");
    expect(Object.keys(chatsStore.getSnapshot())).toEqual(["salary"]);
  });
});

describe("messagesOf", () => {
  it("givenAnAnswerLeftStreaming_whenTheChatOpens_thenItShowsAsStopped", async () => {
    // Arrange
    const { messagesOf } = await freshModule();
    const message = (id: string, status: Message["status"]): Message => ({
      id,
      role: "assistant",
      content: "",
      toolCalls: [],
      evidence: [],
      status,
    });
    const saved = {
      ...chat("a", 1),
      messages: [message("m1", "done"), message("m2", "streaming")],
    };
    // Act
    const opened = messagesOf(saved);
    // Assert
    expect(opened.map((m) => m.status)).toEqual(["done", "stopped"]);
  });
});
