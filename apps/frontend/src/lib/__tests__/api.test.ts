import { ApiError, Unauthorized, Unreachable } from "@aisolate/ui";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  STALE,
  api,
  clusterReasonOfLastWrite,
  clusterTookLastWrite,
  onApiError,
  orNullWhenRefused,
} from "../api";
import { forgetAndLogin } from "../auth";
import { reportDown } from "../connection";
import type { ExportFormat } from "../audit";
import { DRAFTS_KEPT_OUT, notTakenNotice } from "../build";
import { NOT_APPLIED } from "../notice";
import type { OpeningForm } from "../openings";
import type {
  AirlockForm,
  BuildForm,
  DataSourceInput,
  Lending,
  SpaceForm,
  ToolServerInput,
  VersionInput,
} from "../types";
import { emptyVersionForm } from "../version";
import { runtime } from "../env";
import { testConfig } from "./config.fixture";
import { approved } from "./openings.fixture";

// The sign-in itself needs a browser; only whether a 401 starts it matters here.
vi.mock("../auth", () => ({ forgetAndLogin: vi.fn(async () => {}) }));
vi.mock("../connection", () => ({ reportDown: vi.fn() }));

const GRANITE = {
  id: "granite",
  provider: "ollama",
  url: "http://ollama:11434",
  model: "granite4.1:8b",
};

/** An OpenAI-compatible model whose API key's Secret is stored: no key typed. */
const GPT = {
  id: "gpt",
  provider: "openai",
  url: "https://api.openai.com/v1",
  model: "gpt-4o-mini",
  secret_ref: "aisolate-llm-gpt-a1b2c3",
};

const BEDROCK_URL = "https://bedrock-runtime.eu-central-1.amazonaws.com";

/** A row whose Secret is stored: no credentials typed. */
const stored: DataSourceInput = {
  id: "acme_hr",
  url: "jdbc:postgresql://acme-db:5432/acme_hr",
  secret_ref: "hr-acme-hr-assistant-v1-ds-acme-hr-x7k2qa",
  username: "",
  password: "",
};

const space: SpaceForm = {
  id: "hr-acme",
  name: "HR Acme",
  description: "",
  developers: ["eric@example.com"],
  builders: ["nora@example.com"],
  roles: ["staff"],
  llms: [GRANITE],
  data_sources: [],
};

const airlock: AirlockForm = {
  id: "hr-assistant",
  name: "HR assistant",
  description: "",
  roles: ["hr-staff", "hr-lead"],
  callers: ["acme-chat"],
  clients: [],
  tool_callers: [],
  conversations: { keep: false, retention_days: null },
  lending: null,
  llms: [],
  data_sources: [],
  tool_servers: [],
};

/** A version as its page read it: its own model keyless, its Secret's name blank. */
const version: VersionInput = {
  ...emptyVersionForm(),
  version: "v1",
  description: "First version.",
  llm: "granite",
  llms: [{ ...GRANITE, secret_ref: "" }],
};

const BASE = "http://backend.test/v1/spaces/hr-acme";
const READ_AT = "2026-10-17T09:30:00.123456Z";

/** The fetch stub's one call: its URL and init. */
function stubFetch(response: () => Response = () => Response.json({})) {
  const fetch = vi.fn(async () => response());
  vi.stubGlobal("fetch", fetch);
  return () => fetch.mock.calls[0] as unknown as [string, RequestInit];
}

beforeEach(() => runtime.set(testConfig({ backendUrl: "http://backend.test" })));
afterEach(() => {
  vi.unstubAllGlobals();
  runtime.set(undefined);
});

describe("call", () => {
  it.each([
    ["TheBackendIsDown", true, "server"],
    ["TheDeviceIsOffline", false, "offline"],
  ])("given%s_whenACallIsMade_thenUnreachableNotTheBrowsersMessage", async (_, onLine, kind) => {
    // Arrange
    vi.stubGlobal("fetch", () => Promise.reject(new TypeError("Failed to fetch")));
    vi.stubGlobal("navigator", { onLine });

    // Act
    const e = (await api.spaces.list("token").catch((x: unknown) => x)) as Unreachable;

    // Assert
    expect(e).toBeInstanceOf(Unreachable);
    expect(e.kind).toBe(kind);
    expect(e.message).not.toContain("fetch");
  });

  it.each([
    [
      "ASpaceUpdate",
      () => api.spaces.update("token", space, READ_AT),
      "PUT",
      "/spaces/hr-acme",
      space,
    ],
    [
      "AnAirlockUpdate",
      () => api.airlocks.update("token", "hr-acme", airlock, READ_AT),
      "PUT",
      "/spaces/hr-acme/airlocks/hr-assistant",
      airlock,
    ],
    [
      "AnAirlockGet",
      () => api.airlocks.get("token", "hr-acme", "hr-assistant"),
      "GET",
      "/spaces/hr-acme/airlocks/hr-assistant",
      undefined,
    ],
    [
      "ALendingRead",
      () => api.lending.get("token", "hr-acme", "hr-assistant"),
      "GET",
      "/spaces/hr-acme/airlocks/hr-assistant/lending",
      undefined,
    ],
    [
      "ALendingRecordRead",
      () => api.lending.events("token", "hr-acme", "hr-assistant"),
      "GET",
      "/spaces/hr-acme/airlocks/hr-assistant/lending/events",
      undefined,
    ],
    [
      "ALendingRecordPageBeforeARow",
      () => api.lending.events("token", "hr-acme", "hr-assistant", 42),
      "GET",
      "/spaces/hr-acme/airlocks/hr-assistant/lending/events?before=42",
      undefined,
    ],
    [
      "AVersionList",
      () => api.versions.list("token", "hr-acme", "hr-assistant"),
      "GET",
      "/spaces/hr-acme/airlocks/hr-assistant/versions",
      undefined,
    ],
    [
      "AVersionGet",
      () => api.versions.get("token", "hr-acme", "hr-assistant", "v1"),
      "GET",
      "/spaces/hr-acme/airlocks/hr-assistant/versions/v1",
      undefined,
    ],
    [
      "AVersionCreate",
      () => api.versions.create("token", "hr-acme", "hr-assistant", version),
      "POST",
      "/spaces/hr-acme/airlocks/hr-assistant/versions",
      { ...version, llms: [GRANITE] },
    ],
    [
      "AVersionUpdate",
      () => api.versions.update("token", "hr-acme", "hr-assistant", version, READ_AT),
      "PUT",
      "/spaces/hr-acme/airlocks/hr-assistant/versions/v1",
      { ...version, llms: [GRANITE] },
    ],
    [
      "ADataErrorRead",
      () => api.audit.dataError("token", "hr-acme", "hr-assistant"),
      "GET",
      "/audit/data-error?space=hr-acme&airlock=hr-assistant",
      undefined,
    ],
    [
      "ADataErrorReadOfAVersion",
      () => api.audit.dataError("token", "hr-acme", "hr-assistant", "v1"),
      "GET",
      "/audit/data-error?space=hr-acme&airlock=hr-assistant&version=v1",
      undefined,
    ],
    ["AnLlmList", () => api.llms.list("token"), "GET", "/llms", undefined],
    ["AnLlmCreate", () => api.llms.create("token", GRANITE), "POST", "/llms", GRANITE],
    [
      "AnLlmEdit",
      () => api.llms.update("token", GRANITE, READ_AT),
      "PUT",
      "/llms/granite",
      GRANITE,
    ],
    [
      "AnLlmCreateWithATypedKey",
      () => api.llms.create("token", { ...GPT, secret_ref: "", api_key: " sk-test " }),
      "POST",
      "/llms",
      { id: "gpt", provider: "openai", url: GPT.url, model: GPT.model, api_key: "sk-test" },
    ],
    [
      "AnLlmEditKeepingItsKey",
      () => api.llms.update("token", { ...GPT, api_key: "" }, READ_AT),
      "PUT",
      "/llms/gpt",
      GPT,
    ],
    [
      "ABedrockCreateWithItsKeys",
      () =>
        api.llms.create("token", {
          id: "claude",
          provider: "bedrock",
          url: BEDROCK_URL,
          model: "eu.anthropic.claude-haiku-5-5",
          secret_ref: "",
          access_key_id: " AKIAIOSFODNN7EXAMPLE ",
          secret_access_key: " wJalrXUtnFEMI/K7MDENG ",
          api_key: "sk-never",
        }),
      "POST",
      "/llms",
      {
        id: "claude",
        provider: "bedrock",
        url: BEDROCK_URL,
        model: "eu.anthropic.claude-haiku-5-5",
        access_key_id: "AKIAIOSFODNN7EXAMPLE",
        secret_access_key: "wJalrXUtnFEMI/K7MDENG",
      },
    ],
    [
      "ABedrockEditKeepingItsKeys",
      () =>
        api.llms.update(
          "token",
          {
            id: "claude",
            provider: "bedrock",
            url: BEDROCK_URL,
            model: "eu.anthropic.claude-haiku-5-5",
            secret_ref: "aisolate-llm-claude-a1b2c3",
            access_key_id: "",
            secret_access_key: "",
          },
          READ_AT,
        ),
      "PUT",
      "/llms/claude",
      {
        id: "claude",
        provider: "bedrock",
        url: BEDROCK_URL,
        model: "eu.anthropic.claude-haiku-5-5",
        secret_ref: "aisolate-llm-claude-a1b2c3",
      },
    ],
    [
      "AnLlmDelete",
      () => api.llms.remove("token", "granite"),
      "DELETE",
      "/llms/granite",
      undefined,
    ],
    [
      "ADataSourceCreate",
      () => api.dataSources.create("token", { ...stored, secret_ref: "", password: "secret" }),
      "POST",
      "/data-sources",
      { id: stored.id, url: stored.url, password: "secret" },
    ],
    [
      "ADataSourceEditKeepingItsSecret",
      () => api.dataSources.update("token", stored, READ_AT),
      "PUT",
      "/data-sources/acme_hr",
      { id: stored.id, url: stored.url, secret_ref: stored.secret_ref },
    ],
    [
      "ADataSourceDelete",
      () => api.dataSources.remove("token", "acme_hr"),
      "DELETE",
      "/data-sources/acme_hr",
      undefined,
    ],
  ])(
    "given%s_whenCalled_thenItsMethodPathBodyAndWhatASaveWasReadAt",
    async (_, send, method, path, body) => {
      // Arrange
      const call = stubFetch(() =>
        method === "DELETE" ? new Response(null, { status: 204 }) : Response.json({}),
      );

      // Act
      await send();

      // Assert: a save names what it was read at, so the backend refuses it when another came between
      const [sent, init] = call();
      expect(sent).toBe(`http://backend.test/v1${path}`);
      expect(init.method).toBe(method);
      expect((init.headers as Record<string, string>)["If-Match"]).toBe(
        method === "PUT" ? `"${READ_AT}"` : undefined,
      );
      expect(init.body === undefined ? undefined : JSON.parse(init.body as string)).toStrictEqual(
        body,
      );
    },
  );

  it("givenAToken_whenACallIsMade_thenItIsSentAsABearer", async () => {
    // Arrange
    const call = stubFetch();

    // Act
    await api.spaces.list("token");

    // Assert
    const [, init] = call();
    expect((init.headers as Record<string, string>).Authorization).toBe("Bearer token");
  });

  it.each([
    ["Applied", true, { "AIsolate-Cluster": "applied" }],
    ["NotApplied", false, { "AIsolate-Cluster": "not applied" }],
    ["Absent", true, {}],
  ])("givenTheClusterAnswer%s_whenSaved_thenTookLastWriteIs%s", async (_, took, headers) => {
    // Arrange
    stubFetch(() => Response.json({}, { headers }));

    // Act
    await api.spaces.update("token", space, READ_AT);

    // Assert
    expect(clusterTookLastWrite()).toBe(took);
  });

  it.each([
    ["Space", () => api.spaces.create("token", space), "http://backend.test/v1/spaces", space],
    [
      "Airlock",
      () => api.airlocks.create("token", "hr-acme", airlock),
      `${BASE}/airlocks`,
      airlock,
    ],
  ])("givenANew%s_whenCreated_thenPostedAsJsonWithoutId", async (_, send, url, form) => {
    // Arrange
    const call = stubFetch();

    // Act
    await send();

    // Assert: the backend makes the id from the name
    const [sent, init] = call();
    expect(sent).toBe(url);
    expect(init.method).toBe("POST");
    expect((init.headers as Record<string, string>)["Content-Type"]).toBe("application/json");
    const body = JSON.parse(init.body as string) as Record<string, unknown>;
    expect(body).not.toHaveProperty("id");
    expect(body).toEqual({ ...form, id: undefined });
  });
});

describe("api.build", () => {
  const BUILT = "/spaces/hr-acme/build/versions/hr-assistant/v2";
  const draft: BuildForm = {
    airlock_id: "hr-assistant",
    from: "v1",
    version: "v2",
    description: "Shorter answers.",
    llm: "granite",
    prompt: "Answer in two sentences.",
    tools: ["find_contract"],
    testers: ["eric@example.com"],
  };

  it.each([
    ["spaces", () => api.build.spaces("token"), "GET", "/build/spaces", undefined, undefined],
    [
      "opened",
      () => api.build.opened("token", "hr-acme"),
      "GET",
      "/spaces/hr-acme/build/opened",
      undefined,
      undefined,
    ],
    [
      "list",
      () => api.build.list("token", "hr-acme"),
      "GET",
      "/spaces/hr-acme/build/versions",
      undefined,
      undefined,
    ],
    [
      "list_of_an_airlock_in_a_state",
      () => api.build.list("token", "hr-acme", { airlock: "hr-assistant", state: "draft" }),
      "GET",
      "/spaces/hr-acme/build/versions?airlock=hr-assistant&state=draft",
      undefined,
      undefined,
    ],
    [
      "get",
      () => api.build.get("token", "hr-acme", "hr-assistant", "v2"),
      "GET",
      BUILT,
      undefined,
      undefined,
    ],
    [
      "create",
      () => api.build.create("token", "hr-acme", draft),
      "POST",
      "/spaces/hr-acme/build/versions",
      draft,
      undefined,
    ],
    [
      "save",
      () => api.build.save("token", "hr-acme", draft, READ_AT),
      "PUT",
      BUILT,
      draft,
      READ_AT,
    ],
    [
      "ask",
      () => api.build.ask("token", "hr-acme", "hr-assistant", "v2", "Ready for the HR team."),
      "POST",
      `${BUILT}/ask`,
      { note: "Ready for the HR team." },
      undefined,
    ],
    [
      "stop",
      () => api.build.stop("token", "hr-acme", "hr-assistant", "v2"),
      "POST",
      `${BUILT}/stop`,
      undefined,
      undefined,
    ],
    [
      "restart",
      () => api.build.restart("token", "hr-acme", "hr-assistant", "v2"),
      "POST",
      `${BUILT}/restart`,
      undefined,
      undefined,
    ],
    [
      "withdraw",
      () => api.build.withdraw("token", "hr-acme", "hr-assistant", "v2"),
      "POST",
      `${BUILT}/withdraw`,
      undefined,
      undefined,
    ],
    // An approval names the save it approves: the backend refuses it once the builder saved since.
    [
      "approve",
      () => api.build.approve("token", "hr-acme", "hr-assistant", "v2", READ_AT),
      "POST",
      `${BUILT}/approve`,
      undefined,
      READ_AT,
    ],
    [
      "refuse",
      () => api.build.refuse("token", "hr-acme", "hr-assistant", "v2", "Name the contract types."),
      "POST",
      `${BUILT}/refuse`,
      { note: "Name the contract types." },
      undefined,
    ],
    [
      "counts",
      () => api.build.counts("token", "hr-acme", "hr-assistant", "v2"),
      "GET",
      `${BUILT}/counts`,
      undefined,
      undefined,
    ],
    [
      "events",
      () => api.build.events("token", "hr-acme"),
      "GET",
      "/spaces/hr-acme/build/events",
      undefined,
      undefined,
    ],
    [
      "events_of_a_version_before_a_row",
      () =>
        api.build.events("token", "hr-acme", {
          airlock: "hr-assistant",
          version: "v2",
          before: 1042,
        }),
      "GET",
      "/spaces/hr-acme/build/events?airlock=hr-assistant&version=v2&before=1042",
      undefined,
      undefined,
    ],
    [
      "setOpened",
      () => api.versions.setOpened("token", "hr-acme", "hr-assistant", "v1", true),
      "PUT",
      "/spaces/hr-acme/airlocks/hr-assistant/versions/v1/opened",
      { opened: true },
      undefined,
    ],
  ])(
    "given_%s_when_called_then_its_method_and_path",
    async (_, send, method, path, body, readAt) => {
      // Arrange
      const call = stubFetch();

      // Act
      await send();

      // Assert
      const [sent, init] = call();
      expect(sent).toBe(`http://backend.test/v1${path}`);
      expect(init.method).toBe(method);
      expect((init.headers as Record<string, string>)["If-Match"]).toBe(
        readAt === undefined ? undefined : `"${readAt}"`,
      );
      expect(init.body === undefined ? undefined : JSON.parse(init.body as string)).toStrictEqual(
        body,
      );
    },
  );

  it.each([
    [
      "KeptADraftOutForAReason",
      { "AIsolate-Cluster": "not applied", "AIsolate-Cluster-Reason": "definition-drops-draft" },
      false,
      "definition-drops-draft",
    ],
    ["NotAppliedWithoutAWord", { "AIsolate-Cluster": "not applied" }, false, null],
    ["Applied", { "AIsolate-Cluster": "applied" }, true, null],
  ])(
    "givenTheClusterAnswer%s_whenADraftIsSaved_thenWhetherAndWhyItTookTheLastWrite",
    async (_, headers, took, reason) => {
      // Arrange: the write before was kept out for a reason, which this one must not inherit
      stubFetch(() =>
        Response.json(
          {},
          {
            headers: {
              "AIsolate-Cluster": "not applied",
              "AIsolate-Cluster-Reason": "definition-drops-draft",
            },
          },
        ),
      );
      await api.build.stop("token", "hr-acme", "hr-assistant", "v2");
      stubFetch(() => Response.json({}, { headers }));

      // Act
      await api.build.save("token", "hr-acme", draft, READ_AT);

      // Assert
      expect(clusterTookLastWrite()).toBe(took);
      expect(clusterReasonOfLastWrite()).toBe(reason);
    },
  );
});

// The cluster's reason is the space's: what a write it did not take says must hold for whoever
// wrote, and promise no retry where none mends it.
describe("what a write the cluster did not take says", () => {
  const writers: [string, () => Promise<unknown>][] = [
    ["ADeveloperSavingTheAirlock", () => api.airlocks.update("token", "hr-acme", airlock, READ_AT)],
    [
      "ADeveloperSavingAVersionOnItsPage",
      () => api.versions.update("token", "hr-acme", "hr-assistant", version, READ_AT),
    ],
    ["TheAdminSavingTheSpace", () => api.spaces.update("token", space, READ_AT)],
    [
      "AReviewerApproving",
      () => api.build.approve("token", "hr-acme", "hr-assistant", "v2", READ_AT),
    ],
    ["ABuilderStopping", () => api.build.stop("token", "hr-acme", "hr-assistant", "v2")],
    ["ABuilderWithdrawing", () => api.build.withdraw("token", "hr-acme", "hr-assistant", "v2")],
  ];

  it.each(writers)(
    "given%s_whenTheClusterKeepsTheSpacesDraftsOut_thenTheSpacesSentence",
    async (_, write) => {
      // Arrange
      stubFetch(() =>
        Response.json(
          {},
          {
            headers: {
              "AIsolate-Cluster": "not applied",
              "AIsolate-Cluster-Reason": "definition-drops-draft",
            },
          },
        ),
      );

      // Act
      await write();

      // Assert
      expect(notTakenNotice(clusterReasonOfLastWrite())).toBe(DRAFTS_KEPT_OUT);
    },
  );

  it.each(writers)(
    "given%s_whenTheClusterDidNotTakeItWithoutAWord_thenTheSentenceOfEveryPage",
    async (_, write) => {
      // Arrange
      stubFetch(() => Response.json({}, { headers: { "AIsolate-Cluster": "not applied" } }));

      // Act
      await write();

      // Assert
      expect(notTakenNotice(clusterReasonOfLastWrite())).toBe(NOT_APPLIED);
    },
  );
});

describe("an airlock's lending", () => {
  it("givenALending_whenTheAirlockIsSaved_thenItIsInTheBody", async () => {
    // Arrange: the PUT reads a body without it as lending nothing
    const call = stubFetch();
    const lending: Lending = {
      version: "v2",
      to: [{ space: "finance", airlock: "workforce-cost", tools: ["read_contract_terms"] }],
    };

    // Act
    await api.airlocks.update("token", "hr-acme", { ...airlock, lending }, READ_AT);

    // Assert
    const [, init] = call();
    expect(JSON.parse(init.body as string).lending).toStrictEqual(lending);
  });
});

describe("an airlock's tool servers", () => {
  /** A row whose client's secret a stored Secret holds: none typed. */
  const STORED: ToolServerInput = {
    id: "archive",
    url: "https://archive.internal.example/mcp",
    audience: "archive-api",
    client_id: "aisolate",
    secret_ref: "hr-acme-hr-assistant-ts-archive-k3x9pa",
  };
  // A stand-in, never a secret of any identity provider.
  const TYPED = "typed-once-stand-in";

  /** The row as the airlock's save sends it. */
  async function sent(row: ToolServerInput) {
    const call = stubFetch();
    await api.airlocks.update("token", "hr-acme", { ...airlock, tool_servers: [row] }, READ_AT);
    const [, init] = call();
    return (JSON.parse(init.body as string) as AirlockForm).tool_servers[0];
  }

  it("given_a_typed_secret_when_sent_then_it_alone_and_no_secret_ref", async () => {
    // Arrange: the Secret it replaces is still named on the row
    const typed = { ...STORED, client_secret: TYPED };

    // Act
    const body = await sent(typed);

    // Assert: a typed secret makes a new Secret; naming the old one beside it would keep that
    expect(body).toStrictEqual({
      id: "archive",
      url: STORED.url,
      audience: "archive-api",
      client_id: "aisolate",
      client_secret: TYPED,
    });
  });

  it.each<[string, string | undefined]>([
    ["none", undefined],
    ["empty", ""],
    ["blank", "  "],
  ])("given_no_typed_secret_when_sent_then_the_secret_ref: %s", async (_, typed) => {
    // Arrange: the field left as it was, or holding only spaces, which the backend reads as none
    const row = { ...STORED, client_secret: typed };

    // Act
    const body = await sent(row);

    // Assert: strict, so no `client_secret` key travels, not even an empty one
    expect(body).toStrictEqual({
      id: "archive",
      url: STORED.url,
      audience: "archive-api",
      client_id: "aisolate",
      secret_ref: STORED.secret_ref,
    });
  });

  it.each<[string, string | null]>([
    ["empty", ""],
    ["blank", "  "],
    ["none", null],
  ])("given_a_blank_client_id_when_sent_then_null: %s", async (_, clientId) => {
    // Arrange: a blank text of a form is none, and the client of the exchange AIsolate's own
    const row = { ...STORED, client_id: clientId };

    // Act
    const body = await sent(row);

    // Assert: null itself, not a missing key
    expect(body).toHaveProperty("client_id", null);
  });
});

describe("orNullWhenRefused", () => {
  it.each<[string, Error, "null" | "rejected"]>([
    ["ARefusal", new ApiError(403, "Forbidden"), "null"],
    ["AServerError", new ApiError(500, "Internal Server Error"), "null"],
    // These two are ApiErrors too, and onApiError's to route: to sign-in and to the down page
    ["ALostSignIn", new Unauthorized(), "rejected"],
    ["AnOutage", new Unreachable("server"), "rejected"],
    ["AnUnexpectedTypeError", new TypeError("boom"), "null"],
    ["ABodyThatIsNotJson", new SyntaxError("Unexpected token <"), "null"],
  ])("given%s_whenRead_thenNullExceptForALostSignInAndAnOutage", async (_, failure, outcome) => {
    // Arrange
    const read = Promise.reject(failure);

    // Act
    const result = orNullWhenRefused(read).then(
      (value) => ({ value }),
      (error: unknown) => ({ error }),
    );

    // Assert
    expect(await result).toStrictEqual(outcome === "null" ? { value: null } : { error: failure });
  });

  it("givenARead_whenItAnswers_thenItsAnswer", async () => {
    // Arrange / Act
    const result = await orNullWhenRefused(Promise.resolve({ moves: [] }));

    // Assert
    expect(result).toStrictEqual({ moves: [] });
  });
});

describe("a space's models", () => {
  it("givenARowTheBodyChanges_whenASpaceIsSaved_thenItsModelsGoThroughTheRowBody", async () => {
    // Arrange: this case alone pins that a typed key never travels with the Secret it replaces
    // (llmBody's `else if (row.secret_ref)`): the other branches are pinned above, so do not cut
    // it as a duplicate
    const form: SpaceForm = { ...space, llms: [{ ...GPT, api_key: "sk-new" }] };
    const call = stubFetch();

    // Act
    await api.spaces.update("token", form, READ_AT);

    // Assert
    const [, init] = call();
    const body = JSON.parse(init.body as string) as SpaceForm;
    expect(body.llms).toStrictEqual([
      { id: "gpt", provider: "openai", url: GPT.url, model: GPT.model, api_key: "sk-new" },
    ]);
  });
});

describe("api.openings", () => {
  const OPENINGS = "/audit/openings";
  const form: OpeningForm = {
    key_id: "pk_00000000000000a1",
    from: "2026-10-01",
    to: "2026-10-31",
    space: "acme",
    airlock: "",
    reason: "The October inquiry into the salary answers.",
  };

  it.each<[string, () => Promise<unknown>, string, string, unknown]>([
    ["list", () => api.openings.list("token"), "GET", OPENINGS, undefined],
    [
      "list_waiting_requests_from_a_cursor",
      () =>
        api.openings.list("token", {
          view: "waiting",
          state: "requested",
          cursor: "40",
          limit: 20,
        }),
      "GET",
      `${OPENINGS}?view=waiting&state=requested&cursor=40&limit=20`,
      undefined,
    ],
    [
      "list_of_the_first_page",
      () => api.openings.list("token", { view: "mine", cursor: null }),
      "GET",
      `${OPENINGS}?view=mine`,
      undefined,
    ],
    ["get", () => api.openings.get("token", 12), "GET", `${OPENINGS}/12`, undefined],
    // A page's id comes from its path, as text.
    ["get_by_its_path", () => api.openings.get("token", "12"), "GET", `${OPENINGS}/12`, undefined],
    ["request", () => api.openings.request("token", form), "POST", OPENINGS, form],
    [
      "approve",
      () => api.openings.approve("token", 12, "For the October inquiry."),
      "POST",
      `${OPENINGS}/12/approve`,
      { note: "For the October inquiry." },
    ],
    [
      "approve_without_a_note",
      () => api.openings.approve("token", 12, ""),
      "POST",
      `${OPENINGS}/12/approve`,
      { note: "" },
    ],
    [
      "deny",
      () => api.openings.deny("token", 12, "A week is enough for the inquiry."),
      "POST",
      `${OPENINGS}/12/deny`,
      { note: "A week is enough for the inquiry." },
    ],
    [
      "withdraw",
      () => api.openings.withdraw("token", 12),
      "POST",
      `${OPENINGS}/12/withdraw`,
      undefined,
    ],
    ["close", () => api.openings.close("token", 12), "POST", `${OPENINGS}/12/close`, undefined],
    ["events", () => api.openings.events("token"), "GET", `${OPENINGS}/events`, undefined],
    [
      "events_of_one_opening_before_an_event",
      () => api.openings.events("token", { opening: 12, before: "900" }),
      "GET",
      `${OPENINGS}/events?opening=12&before=900`,
      undefined,
    ],
    ["verify", () => api.openings.verify("token"), "GET", `${OPENINGS}/verify`, undefined],
  ])("given_%s_when_called_then_its_method_path_and_body", async (_, send, method, path, body) => {
    // Arrange
    const call = stubFetch();

    // Act
    await send();

    // Assert
    const [sent, init] = call();
    expect(sent).toBe(`http://backend.test/v1${path}`);
    expect(init.method).toBe(method);
    expect(init.body === undefined ? undefined : JSON.parse(init.body as string)).toStrictEqual(
      body,
    );
  });
});

describe("the audit read within an opening", () => {
  const LINES = "opening=12&key_id=pk_00000000000000a1&from=2026-10-01&to=2026-10-31";

  it.each<[string, () => Promise<unknown>, string]>([
    ["AnEventWithoutAnOpening", () => api.audit.event("token", "1043"), "/audit/events/1043"],
    [
      "AnEventWithinAnOpening",
      () => api.audit.event("token", "1043", 12),
      "/audit/events/1043?opening=12",
    ],
    ["TheOpeningsLines", () => api.audit.lines("token", approved), `/audit/events?${LINES}`],
    [
      "TheOpeningsLinesFromACursor",
      () => api.audit.lines("token", approved, "1040"),
      `/audit/events?${LINES}&cursor=1040`,
    ],
    [
      "TheOpeningsLinesOfOneAirlock",
      () => api.audit.lines("token", { ...approved, space: "acme", airlock: "hr" }),
      `/audit/events?${LINES}&space=acme&airlock=hr`,
    ],
  ])("given%s_whenRead_thenItsAddress", async (_, send, path) => {
    // Arrange
    const call = stubFetch();

    // Act
    await send();

    // Assert
    const [sent, init] = call();
    expect(sent).toBe(`http://backend.test/v1${path}`);
    expect(init.method).toBe("GET");
  });
});

describe("audit export", () => {
  it.each<[string, () => Promise<unknown>, string]>([
    [
      "AnEventWithinAnOpening",
      () => api.audit.exportEvent("token", "15", "pdf", 12),
      "/audit/events/15/export?format=pdf&opening=12",
    ],
    [
      "AnOpeningsLines",
      () => api.audit.exportLines("token", approved, "xbrl"),
      "/audit/export?format=xbrl&opening=12&key_id=pk_00000000000000a1&from=2026-10-01&to=2026-10-31",
    ],
    [
      "AnOpeningsLinesOfOneAirlock",
      () => api.audit.exportLines("token", { ...approved, space: "acme", airlock: "hr" }, "json"),
      "/audit/export?format=json&opening=12&key_id=pk_00000000000000a1&from=2026-10-01&to=2026-10-31&space=acme&airlock=hr",
    ],
  ])("given%s_whenExported_thenItsAddressNamesTheOpening", async (_, send, path) => {
    // Arrange
    const call = stubFetch(() => new Response("file"));

    // Act
    await send();

    // Assert
    const [sent, init] = call();
    expect(sent).toBe(`http://backend.test/v1${path}`);
    expect((init.headers as Record<string, string>).Accept).toBe("*/*");
  });

  it.each<[ExportFormat, string | null, string]>([
    ["xbrl", 'attachment; filename="aisolate-audit-event-15.xbrl"', "aisolate-audit-event-15.xbrl"],
    ["pdf", 'attachment; filename="aisolate-audit-event-15.pdf"', "aisolate-audit-event-15.pdf"],
    // A backend on another origin that does not expose the header
    ["json", null, "aisolate-audit.json"],
  ])(
    "given%s_whenAnEventIsExported_thenItsOwnAddressAndTheFileTheBackendNames",
    async (format, disposition, filename) => {
      // Arrange
      const call = stubFetch(
        () =>
          new Response("file", {
            headers: disposition ? { "Content-Disposition": disposition } : {},
          }),
      );

      // Act
      const file = await api.audit.exportEvent("token", "15", format);

      // Assert
      const [sent] = call();
      expect(sent).toBe(`http://backend.test/v1/audit/events/15/export?format=${format}`);
      expect(file.filename).toBe(filename);
      expect(await file.blob.text()).toBe("file");
    },
  );
});

describe("onApiError", () => {
  it("givenA401_whenHandled_thenAFreshSignInStartsAndNoBannerShows", () => {
    // Arrange
    const banner = vi.fn();

    // Act
    onApiError(new Unauthorized(), "Could not save", { banner });

    // Assert
    expect(forgetAndLogin).toHaveBeenCalledOnce();
    expect(banner).not.toHaveBeenCalled();
  });

  it("givenTheBackendUnreachable_whenHandled_thenTheUnavailableOverlayTakesOverAndNoBannerShows", () => {
    // Arrange
    const banner = vi.fn();

    // Act
    onApiError(new Unreachable("server"), "Could not save", { banner });

    // Assert
    expect(reportDown).toHaveBeenCalledWith("server");
    expect(banner).not.toHaveBeenCalled();
  });

  it.each([
    ["ASpaceOrAirlockSavedSince", 409, "updated_at: Saved by someone else since you opened it."],
    ["ARevisionSavedSince", 409, "revision: Saved by someone else since you opened it."],
    ["APreconditionFailed", 412, "If-Match: does not match"],
  ])("given%s_whenHandled_thenTheReloadBannerNotAFormError", (_, status, error) => {
    // Arrange
    const banner = vi.fn();
    const errors = vi.fn();

    // Act
    onApiError(new ApiError(status, "conflict", [error]), "Could not save", { banner, errors });

    // Assert
    expect(banner).toHaveBeenCalledWith(STALE);
    expect(errors).not.toHaveBeenCalled();
  });

  it("givenFieldErrorsAndAForm_whenHandled_thenTheyGoBackToTheFormNotTheBanner", () => {
    // Arrange
    const banner = vi.fn();
    const errors = vi.fn();

    // Act
    onApiError(new ApiError(400, "invalid form", ["name: required"]), "Could not save", {
      banner,
      errors,
    });

    // Assert
    expect(errors).toHaveBeenCalledWith(["name: required"]);
    expect(banner).not.toHaveBeenCalled();
  });
});

describe("credentials.reveal", () => {
  it("givenAStoredSecret_whenRevealed_thenItPostsToTheRevealPathWithTheToken", async () => {
    // Arrange
    const sent = stubFetch(() => Response.json({ values: { apiKey: "k" } }));

    // Act
    const answer = await api.credentials.reveal("token", "hr-ds-acme-hr-abc123");

    // Assert
    const [url, init] = sent();
    expect(url).toBe("http://backend.test/v1/credentials/hr-ds-acme-hr-abc123/reveal");
    expect(init.method).toBe("POST");
    expect((init.headers as Record<string, string>).Authorization).toBe("Bearer token");
    expect(init.body).toBeUndefined();
    expect(answer.values).toEqual({ apiKey: "k" });
  });

  it("givenARevealAnswerWithoutTheClusterHeader_thenTheClusterFlagIsUntouched", async () => {
    // Arrange
    stubFetch(() => Response.json({}, { headers: { "AIsolate-Cluster": "not applied" } }));
    await api.llms.remove("token", "gpt");
    stubFetch(() => Response.json({ values: {} }));

    // Act
    await api.credentials.reveal("token", "ref");

    // Assert
    expect(clusterTookLastWrite()).toBe(false);
  });
});

describe("airlocks.conversationStats", () => {
  it("givenAnAirlock_whenItsConversationStatsAreRead_thenItGetsTheStatsPathWithTheToken", async () => {
    // Arrange
    const stats = {
      retention_days: 30,
      conversations: 12,
      people: 4,
      exchanges: 230,
      oldest: null,
    };
    const sent = stubFetch(() => Response.json(stats));

    // Act
    const answer = await api.airlocks.conversationStats("token", "hr-acme", "hr-assistant");

    // Assert
    const [url, init] = sent();
    expect(url).toBe(
      "http://backend.test/v1/spaces/hr-acme/airlocks/hr-assistant/conversations/stats",
    );
    expect(init.method).toBe("GET");
    expect((init.headers as Record<string, string>).Authorization).toBe("Bearer token");
    expect(answer).toEqual(stats);
  });
});
