import { ApiError, Unauthorized } from "@/ui";
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  deleteConversation,
  historyBase,
  listAirlocks,
  listConversations,
  readConversation,
  streamChat,
} from "../api";
import { endsSession } from "../aisolateAuth";
import type { KeptExchange } from "../history";
import type { StreamEvent } from "../types";

const SETTINGS = { aisolateUrl: "http://localhost:8080", airlockId: "acme-hr", version: "v1" };

const sse = (text: string) =>
  new Response(text, { status: 200, headers: { "Content-Type": "text/event-stream" } });
const ENDPOINT = "http://localhost:8080/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/chat";
const AIRLOCKS = [
  {
    id: "acme-hr",
    name: "HR",
    description: "Pay and documents.",
    conversations: true,
    versions: [
      {
        version: "v1",
        description: "Pay from the tools.",
        endpoint: ENDPOINT,
        tools: ["read_records", "aggregate_records"],
      },
    ],
  },
  {
    id: "drafts",
    name: "Drafts",
    description: "",
    conversations: false,
    versions: [
      {
        version: "v1",
        description: "",
        endpoint: ENDPOINT.replace("/acme-hr/", "/drafts/"),
        tools: [],
      },
    ],
  },
];
const listing = () =>
  new Response(JSON.stringify(AIRLOCKS), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  });
const CONVERSATION = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10";
/** Where the person's conversations with acme-hr are read, beside its chat endpoint. */
const BASE = "http://localhost:8080/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/conversations";
const ok = (body: unknown) =>
  new Response(JSON.stringify(body), {
    status: 200,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });
const exchange = (position: number): KeptExchange => ({
  position,
  at: "2026-12-03T10:15:30.123Z",
  version: "v1",
  trace_id: null,
  unreadable: false,
  question: `Question ${position}`,
  answer: null,
});
const PAGE = {
  conversations: [
    {
      id: CONVERSATION,
      title: "What is my notice period?",
      created_at: "2026-12-03T10:15:31.002Z",
      last_exchange_at: "2026-12-03T10:16:05.441Z",
      exchanges: 2,
    },
  ],
  next_cursor: null,
};

describe("streamChat", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("givenAirlockInSettings_whenStreamChat_thenPostsToItsEndpointWithBearerAndEventStream", async () => {
    // Arrange
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(listing())
      .mockResolvedValueOnce(sse('data:{"type":"done","evidence_ids":[],"grounded":true}\n\n'));
    vi.stubGlobal("fetch", fetchMock);
    const events: StreamEvent[] = [];
    const controller = new AbortController();
    // Act
    await streamChat(
      "What is my salary?",
      "t1",
      controller.signal,
      (e) => events.push(e),
      SETTINGS,
    );
    // Assert
    expect(fetchMock.mock.calls[0][0]).toBe("http://localhost:8080/v1/airlocks");
    const [url, init] = fetchMock.mock.calls[1] as unknown as [string, RequestInit];
    expect(url).toBe(ENDPOINT);
    expect(init.method).toBe("POST");
    expect(init.headers).toEqual({
      Authorization: "Bearer t1",
      "Content-Type": "application/json",
      Accept: "text/event-stream",
    });
    expect(init.body).toBe(JSON.stringify({ message: "What is my salary?" }));
    expect(events.map((e) => e.type)).toEqual(["done"]);
    controller.abort();
    expect(init.signal?.aborted).toBe(true);
  });

  it.each([
    {
      name: "givenAChatOfAnAirlockThatKeepsConversations_whenStreamChat_thenTheBodyNamesTheChat",
      conversation: CONVERSATION,
      body: { message: "And last year?", conversation: CONVERSATION },
    },
    {
      name: "givenAChatOfAnAirlockThatKeepsNone_whenStreamChat_thenTheBodyNamesNoChat",
      conversation: undefined,
      body: { message: "And last year?" },
    },
  ])("$name", async ({ conversation, body }) => {
    // Arrange
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(listing())
      .mockResolvedValueOnce(sse('data:{"type":"done","evidence_ids":[],"grounded":false}\n\n'));
    vi.stubGlobal("fetch", fetchMock);
    // Act
    await streamChat(
      "And last year?",
      "t1",
      new AbortController().signal,
      () => {},
      SETTINGS,
      conversation,
    );
    // Assert
    const [, init] = fetchMock.mock.calls[1] as unknown as [string, RequestInit];
    expect(init.body).toBe(JSON.stringify(body));
  });

  it("givenAStreamSilentForTwoMinutes_whenTheWatchdogFires_thenTheTurnFailsAndTheRequestIsAborted", async () => {
    // Arrange
    vi.useFakeTimers();
    const silent = new Response(new ReadableStream(), { status: 200 });
    const fetchMock = vi.fn().mockResolvedValueOnce(listing()).mockResolvedValueOnce(silent);
    vi.stubGlobal("fetch", fetchMock);
    const turn = streamChat("hi", "t1", new AbortController().signal, () => {}, SETTINGS);
    const failed = expect(turn).rejects.toThrow("The assistant stopped responding");
    // Act
    await vi.advanceTimersByTimeAsync(120_000);
    // Assert
    await failed;
    const [, init] = fetchMock.mock.calls[1] as unknown as [string, RequestInit];
    expect(init.signal?.aborted).toBe(true);
  });

  it("givenEndpointOnAnotherHost_whenStreamChat_thenTheTokenIsNotSentThere", async () => {
    // Arrange
    const foreign = new Response(
      JSON.stringify([
        {
          id: "acme-hr",
          name: "HR",
          description: "",
          conversations: true,
          versions: [
            { version: "v1", description: "", endpoint: "https://evil.test/chat", tools: [] },
          ],
        },
      ]),
      { status: 200 },
    );
    const fetchMock = vi.fn().mockResolvedValueOnce(foreign);
    vi.stubGlobal("fetch", fetchMock);
    // Act
    const act = streamChat("hi", "t1", new AbortController().signal, () => {}, SETTINGS);
    // Assert
    await expect(act).rejects.toMatchObject({ status: 502 });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it.each([
    {
      name: "givenAirlockNotListedForTheUser_whenStreamChat_thenRejectsWith404",
      airlockId: "founders-finance",
      version: "v1",
    },
    {
      name: "givenVersionNotListedForTheUser_whenStreamChat_thenRejectsWith404",
      airlockId: "acme-hr",
      version: "v2",
    },
  ])("$name", async ({ airlockId, version }) => {
    // Arrange
    vi.stubGlobal("fetch", vi.fn().mockResolvedValueOnce(listing()));
    // Act
    const act = streamChat("hi", "t1", new AbortController().signal, () => {}, {
      aisolateUrl: "http://localhost:8080",
      airlockId,
      version,
    });
    // Assert
    await expect(act).rejects.toMatchObject({ status: 404 });
  });

  it("givenA401_whenStreamChat_thenRejectsWithUnauthorized", async () => {
    // Arrange
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => new Response(null, { status: 401 })),
    );
    // Act
    const act = streamChat("hi", "expired", new AbortController().signal, () => {}, {
      aisolateUrl: "http://aisolate.test",
      airlockId: "hr-app-1",
      version: "v1",
    });
    // Assert
    await expect(act).rejects.toBeInstanceOf(Unauthorized);
  });

  it("givenA403Problem_whenStreamChat_thenRejectsWithAnApiErrorCarryingItsDetail", async () => {
    // Arrange
    vi.stubGlobal(
      "fetch",
      vi.fn(
        async () =>
          new Response(JSON.stringify({ status: 403, detail: "Role not allowed" }), {
            status: 403,
            headers: { "Content-Type": "application/problem+json" },
          }),
      ),
    );
    // Act
    const act = streamChat("hi", "t1", new AbortController().signal, () => {}, {
      aisolateUrl: "http://aisolate.test",
      airlockId: "hr-app-1",
      version: "v1",
    });
    // Assert
    await expect(act).rejects.toMatchObject({
      status: 403,
      message: "Role not allowed",
    });
  });
});

describe("listAirlocks", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("givenListing_whenListAirlocks_thenEveryAirlockItsTokenAdmitsInAIsolatesOrder", async () => {
    // Arrange
    vi.stubGlobal("fetch", vi.fn().mockResolvedValueOnce(listing()));
    // Act
    const airlocks = await listAirlocks("t1", "http://localhost:8080");
    // Assert
    expect(airlocks).toEqual(AIRLOCKS);
  });

  /** An airlock's versions as discovery lists them: a gateway's endpoint is its OpenAI base URL. */
  const chat = (version: string) => ({
    version,
    description: "",
    kind: "chat",
    endpoint: ENDPOINT.replace("/v1/chat", `/${version}/chat`),
    tools: [],
  });
  const gateway = (version: string) => ({
    version,
    description: "",
    kind: "gateway",
    endpoint: ENDPOINT.replace("/v1/chat", `/${version}/openai/v1`),
    models: ["qwen"],
  });
  const MIXED = {
    id: "mixed",
    name: "Mixed",
    description: "",
    versions: [chat("v1"), gateway("models")],
  };
  /** Discovery answers `body`; the mock, to count what was fetched. */
  const listed = (body: unknown) => {
    const fetchMock = vi.fn().mockResolvedValueOnce(Response.json(body));
    vi.stubGlobal("fetch", fetchMock);
    return fetchMock;
  };

  it("givenAnAirlockWithAChatVersionAndAGateway_whenListAirlocks_thenTheChatVersionAlone", async () => {
    // Arrange
    listed([MIXED]);
    // Act
    const airlocks = await listAirlocks("t1", "http://localhost:8080");
    // Assert
    expect(airlocks.map((a) => [a.id, a.versions.map((v) => v.version)])).toEqual([
      ["mixed", ["v1"]],
    ]);
  });

  it("givenAnAirlockWhoseVersionsAreAllGateways_whenListAirlocks_thenLeftOut", async () => {
    // Arrange
    listed([
      { id: "models", name: "Models", description: "", versions: [gateway("v1"), gateway("v2")] },
      AIRLOCKS[0],
    ]);
    // Act
    const airlocks = await listAirlocks("t1", "http://localhost:8080");
    // Assert
    expect(airlocks.map((a) => a.id)).toEqual(["acme-hr"]);
  });

  it("givenAVersionWithoutKind_whenListAirlocks_thenAChatVersion", async () => {
    // Arrange: an older AIsolate names no kind; every version it lists is a chat version
    listed(AIRLOCKS);
    // Act
    const airlocks = await listAirlocks("t1", "http://localhost:8080");
    // Assert
    expect(airlocks.map((a) => a.versions.length)).toEqual([1, 1]);
  });

  it("givenAnAirlockThatRunsNoVersion_whenListAirlocks_thenStillListed", async () => {
    // Arrange: it had no gateway to take away
    listed([{ id: "empty", name: "Empty", description: "", versions: [] }]);
    // Act
    const airlocks = await listAirlocks("t1", "http://localhost:8080");
    // Assert
    expect(airlocks.map((a) => a.id)).toEqual(["empty"]);
  });

  it("givenAGatewayInTheSettings_whenStreamChat_thenNotAvailableAndNothingPosted", async () => {
    // Arrange: a chat once pointed at a version that became a gateway
    const fetchMock = listed([MIXED]);
    // Act
    const act = streamChat("hi", "t1", new AbortController().signal, () => {}, {
      aisolateUrl: "http://localhost:8080",
      airlockId: "mixed",
      version: "models",
    });
    // Assert
    await expect(act).rejects.toMatchObject({ status: 404 });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});

describe("historyBase", () => {
  const version = AIRLOCKS[0].versions[0];

  it("givenAVersionOnAIsolate_whenHistoryBase_thenItsChatEndpointEndsInConversations", () => {
    // Act
    const base = historyBase(version, "http://localhost:8080");
    // Assert
    expect(base).toBe(BASE);
  });

  it.each([
    {
      name: "givenAnEndpointOnAnotherHost_whenHistoryBase_thenItIsRefusedAsStreamChatRefusesIt",
      endpoint: "https://evil.test/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/chat",
    },
    {
      name: "givenAnEndpointThatIsNoChat_whenHistoryBase_thenItIsRefusedAsStreamChatRefusesIt",
      endpoint: "http://localhost:8080/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/ask",
    },
  ])("$name", ({ endpoint }) => {
    // Act
    const act = () => historyBase({ ...version, endpoint }, "http://localhost:8080");
    // Assert
    expect(act).toThrow(expect.objectContaining({ status: 502 }));
  });
});

describe("the history requests", () => {
  afterEach(() => vi.unstubAllGlobals());

  it.each([
    {
      name: "givenAList_whenSent_thenItGoesToItsUrlWithItsMethodTheBearerAndNoBody",
      act: () => listConversations("t1", BASE),
      url: BASE,
      method: "GET",
      answer: () => ok(PAGE),
    },
    {
      name: "givenAListsNextPage_whenSent_thenItGoesToItsUrlWithItsMethodTheBearerAndNoBody",
      act: () => listConversations("t1", BASE, "MTc2NDc1Ng"),
      url: `${BASE}?cursor=MTc2NDc1Ng`,
      method: "GET",
      answer: () => ok(PAGE),
    },
    {
      name: "givenARead_whenSent_thenItGoesToItsUrlWithItsMethodTheBearerAndNoBody",
      act: () => readConversation("t1", BASE, CONVERSATION),
      url: `${BASE}/${CONVERSATION}`,
      method: "GET",
      answer: () => ok({ id: CONVERSATION, exchanges: [exchange(1)], next_cursor: null }),
    },
    {
      name: "givenADelete_whenSent_thenItGoesToItsUrlWithItsMethodTheBearerAndNoBody",
      act: () => deleteConversation("t1", BASE, CONVERSATION),
      url: `${BASE}/${CONVERSATION}`,
      method: "DELETE",
      answer: () => new Response(null, { status: 204 }),
    },
  ])("$name", async ({ act, url, method, answer }) => {
    // Arrange
    const fetchMock = vi.fn().mockResolvedValueOnce(answer());
    vi.stubGlobal("fetch", fetchMock);
    // Act
    await act();
    // Assert
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [sent, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(sent).toBe(url);
    expect(init.method).toBe(method);
    expect(init.headers).toMatchObject({ Authorization: "Bearer t1" });
    expect(init.body).toBeUndefined();
  });

  it("givenAList_whenListConversations_thenThePageAsTheAirlockAnswersIt", async () => {
    // Arrange
    vi.stubGlobal("fetch", vi.fn().mockResolvedValueOnce(ok(PAGE)));
    // Act
    const page = await listConversations("t1", BASE);
    // Assert
    expect(page).toEqual(PAGE);
  });

  it("givenAConversationOfTwoPages_whenReadConversation_thenItFollowsNextCursorUntilNull", async () => {
    // Arrange
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(
        ok({ id: CONVERSATION, exchanges: [exchange(1), exchange(2)], next_cursor: "2" }),
      )
      .mockResolvedValueOnce(ok({ id: CONVERSATION, exchanges: [exchange(3)], next_cursor: null }));
    vi.stubGlobal("fetch", fetchMock);
    // Act
    const exchanges = await readConversation("t1", BASE, CONVERSATION);
    // Assert
    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([
      `${BASE}/${CONVERSATION}`,
      `${BASE}/${CONVERSATION}?cursor=2`,
    ]);
    expect(exchanges.map((x) => x.position)).toEqual([1, 2, 3]);
  });

  it.each([
    { name: "givenConversationDeleted_whenDeleteConversation_thenItIsDone", status: 204 },
    { name: "givenNoSuchConversation_whenDeleteConversation_thenItIsDone", status: 404 },
  ])("$name", async ({ status }) => {
    // Arrange
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValueOnce(
        status === 204
          ? new Response(null, { status })
          : new Response(JSON.stringify({ status, detail: "Not Found" }), {
              status,
              headers: { "Content-Type": "application/problem+json" },
            }),
      ),
    );
    // Act
    const act = deleteConversation("t1", BASE, CONVERSATION);
    // Assert
    await expect(act).resolves.toBeUndefined();
  });

  it.each([
    {
      name: "givenAList_whenAnswered401_thenAFailureOfTheHistoryThatEndsNoSession",
      act: () => listConversations("t1", BASE),
    },
    {
      name: "givenARead_whenAnswered401_thenAFailureOfTheHistoryThatEndsNoSession",
      act: () => readConversation("t1", BASE, CONVERSATION),
    },
    {
      name: "givenADelete_whenAnswered401_thenAFailureOfTheHistoryThatEndsNoSession",
      act: () => deleteConversation("t1", BASE, CONVERSATION),
    },
  ])("$name", async ({ act }) => {
    // Arrange: a 401 is the pod's own (no valid token) or the backend refusing one the pod took,
    // for instance with its users' issuer set apart from the pods': neither ends the session, since
    // `accessToken` is what says whether a token can still be had
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => new Response(null, { status: 401 })),
    );
    // Act
    const failure = await act().then(
      () => undefined,
      (e: unknown) => e,
    );
    // Assert
    expect(failure).toBeInstanceOf(ApiError);
    expect(failure).toMatchObject({ status: 401 });
    expect(endsSession(failure)).toBe(false);
  });

  it.each([
    {
      name: "givenAPodThatNamesTheCursorItWasAskedWith_whenReadConversation_thenTheReadEnds",
      second: { exchanges: [exchange(3)], next_cursor: "2" },
      positions: [1, 2, 3],
    },
    {
      name: "givenAPageWithNoExchanges_whenReadConversation_thenTheReadEnds",
      second: { exchanges: [], next_cursor: "3" },
      positions: [1, 2],
    },
  ])("$name", async ({ second, positions }) => {
    // Arrange: a third request is a read that would never end
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(
        ok({ id: CONVERSATION, exchanges: [exchange(1), exchange(2)], next_cursor: "2" }),
      )
      .mockResolvedValueOnce(ok({ id: CONVERSATION, ...second }))
      .mockRejectedValue(new Error("asked a third time"));
    vi.stubGlobal("fetch", fetchMock);
    // Act
    const exchanges = await readConversation("t1", BASE, CONVERSATION);
    // Assert
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(exchanges.map((x) => x.position)).toEqual(positions);
  });
});
