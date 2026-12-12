import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  airlockFormOf,
  conversationsOf,
  emptyAirlockForm,
  emptySpaceForm,
  spaceFormOf,
  toolsOpenLine,
  writeOwner,
  type Part,
} from "../scope";
import type { Lending, ToolServer } from "../types";
import { runtime } from "../env";
import { airlockOf, spaceOf } from "./airlock.fixture";
import { testConfig } from "./config.fixture";

const SPACE = spaceOf({
  caller_role: "admin",
  builders: ["nora@example.com"],
  llms: [{ id: "granite", provider: "ollama", url: "http://ollama:11434", model: "granite4.1:8b" }],
});

describe("a space's form", () => {
  it("given_space_form_when_emptied_or_read_then_it_has_builders", () => {
    // Arrange: SPACE lists a builder. A save that sends [] takes every builder off a space, so
    // each tab's save must send back the list it read

    // Act
    const empty = emptySpaceForm();
    const read = spaceFormOf(SPACE);

    // Assert
    expect(empty.builders).toEqual([]);
    expect(read.builders).toEqual(["nora@example.com"]);
  });
});

const AIRLOCK = airlockOf({
  roles: ["hr-staff"],
  callers: ["acme-chat"],
  clients: ["acme-batch"],
});

describe("writeOwner", () => {
  beforeEach(() => runtime.set(testConfig({ backendUrl: "http://backend.test" })));
  afterEach(() => {
    vi.unstubAllGlobals();
    runtime.set(undefined);
  });

  it("givenAnAirlockRouteWhoseAirlockHasNotLoaded_whenWrite_thenRefusedAndTheSpaceUntouched", async () => {
    // Arrange: the space arrived, the airlock not yet
    const fetch = vi.fn(async () => Response.json(SPACE));
    vi.stubGlobal("fetch", fetch);
    const route = { spaceId: "acme", airlockId: "hr", space: SPACE, airlock: null };

    // Act
    const written = writeOwner("token", route, { roles: [] });

    // Assert
    await expect(written).rejects.toThrow("The airlock has not loaded yet");
    expect(fetch).not.toHaveBeenCalled();
  });

  it("givenAnAirlockRouteWithMachineClients_whenWriteItsRoles_thenTheClientsGoBackUntouched", async () => {
    // Arrange: the clients came from a project file; the UI has no editor for them
    const fetch = vi.fn(async () => Response.json(AIRLOCK));
    vi.stubGlobal("fetch", fetch);
    const route = { spaceId: "acme", airlockId: "hr", space: SPACE, airlock: AIRLOCK };

    // Act
    await writeOwner("token", route, { roles: ["hr-lead"] });

    // Assert: the PUT replaces the list, so leaving it out would drop acme-batch
    const [url, init] = fetch.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("http://backend.test/v1/spaces/acme/airlocks/hr");
    expect(JSON.parse(init.body as string)).toStrictEqual({
      id: "hr",
      name: "HR",
      description: "",
      roles: ["hr-lead"],
      callers: ["acme-chat"],
      clients: ["acme-batch"],
      tool_callers: [],
      conversations: { keep: false, retention_days: null },
      lending: null,
      llms: [],
      data_sources: [],
      tool_servers: [],
    });
  });

  it("givenAnAirlockThatKeepsConversations_whenWriteItsRoles_thenTheSettingGoesBackUntouched", async () => {
    // Arrange: a deploy set it; the PUT replaces the form whole and a missing key reads as keeping none
    const keeping = airlockOf({ conversations: { keep: true, retention_days: 14 } });
    const fetch = vi.fn(async () => Response.json(keeping));
    vi.stubGlobal("fetch", fetch);
    const route = { spaceId: "acme", airlockId: "hr", space: SPACE, airlock: keeping };

    // Act
    await writeOwner("token", route, { roles: ["hr-lead"] });

    // Assert
    const [, init] = fetch.mock.calls[0] as unknown as [string, RequestInit];
    expect(JSON.parse(init.body as string).conversations).toStrictEqual({
      keep: true,
      retention_days: 14,
    });
  });

  it("givenAnAirlockWithToolCallers_whenWriteItsRoles_thenTheToolCallersGoBackUnchanged", async () => {
    // Arrange: a deploy set them; a PUT without the key empties the list
    const open = airlockOf({ tool_callers: ["agents"] });
    const fetch = vi.fn(async () => Response.json(open));
    vi.stubGlobal("fetch", fetch);
    const route = { spaceId: "acme", airlockId: "hr", space: SPACE, airlock: open };

    // Act
    await writeOwner("token", route, { roles: ["hr-lead"] });

    // Assert
    const [, init] = fetch.mock.calls[0] as unknown as [string, RequestInit];
    expect(JSON.parse(init.body as string).tool_callers).toStrictEqual(["agents"]);
  });

  // The PUT reads a form without `lending`, or with null, as lending nothing: every tool this
  // airlock lends to another team would be withdrawn by a save that only meant to rename it. This
  // is the test that fails when a save stops carrying the block back.
  const LENDING: Lending = {
    version: "v2",
    to: [
      { space: "finance", airlock: "workforce-cost", tools: ["read_contract_terms"] },
      { space: "ops", airlock: "planner", tools: ["read_contract_terms", "read_leave"] },
    ],
  };
  it.each<[string, Part]>([
    ["models", { llms: [SPACE.llms[0]] }],
    [
      "data sources",
      { data_sources: [{ id: "hr", url: "jdbc:postgresql://db/hr", secret_ref: "" }] },
    ],
    // The airlock's Edit, which saves through writeOwner too: what IdentityForm sends there
    // without the lending fields. Whether it sends no `lending` is IdentityForm.test.ts'.
    [
      "name",
      {
        name: "HR contracts",
        description: "Answers on contracts.",
        roles: ["hr-lead"],
        tool_callers: ["agents"],
        conversations: { keep: true, retention_days: 30 },
      },
    ],
  ])(
    "givenAnAirlockThatLends_whenItsModelsDataSourcesOrNameAreSaved_thenTheLendingGoesBackUnchanged: %s",
    async (_, part) => {
      // Arrange
      const lends = airlockOf({ lending: LENDING });
      const fetch = vi.fn(async () => Response.json(lends));
      vi.stubGlobal("fetch", fetch);
      const route = { spaceId: "acme", airlockId: "hr", space: SPACE, airlock: lends };

      // Act
      await writeOwner("token", route, part);

      // Assert
      const [, init] = fetch.mock.calls[0] as unknown as [string, RequestInit];
      expect(JSON.parse(init.body as string).lending).toStrictEqual(LENDING);
    },
  );

  // The PUT reads a form without `tool_servers`, or with null, as having none: a save from any tab
  // would take every tool server off the airlock, and a connector's with it. Each row goes back as
  // read, naming its Secret and typing no secret, so the backend keeps the Secret and writes no
  // credential event.
  const TOOL_SERVERS: ToolServer[] = [
    {
      id: "archive",
      url: "https://archive.internal.example/mcp",
      audience: "archive-api",
      client_id: "aisolate",
      secret_ref: "acme-hr-ts-archive-k3x9pa",
    },
    {
      id: "minutes",
      url: "http://minutes.records.svc:8080/mcp",
      audience: "minutes-api",
      client_id: null,
      secret_ref: "acme-hr-ts-minutes-p2m8qd",
    },
  ];
  it.each<[string, Part]>([
    // The Models and Data sources tabs, each saving its own list.
    ["the models", { llms: [SPACE.llms[0]] }],
    [
      "the data sources",
      { data_sources: [{ id: "hr", url: "jdbc:postgresql://db/hr", secret_ref: "" }] },
    ],
    // The Overview's Edit, the conversations among its fields, and the lending fields in it.
    ["the roles", { roles: ["hr-lead"] }],
    ["the conversations", { conversations: { keep: true, retention_days: 30 } }],
    ["the lending", { lending: LENDING }],
  ])(
    "given_an_airlock_with_tool_servers_when_any_part_is_saved_then_they_go_back_as_read: %s",
    async (_, part) => {
      // Arrange
      const serves = airlockOf({ tool_servers: TOOL_SERVERS });
      const fetch = vi.fn(async () => Response.json(serves));
      vi.stubGlobal("fetch", fetch);
      const route = { spaceId: "acme", airlockId: "hr", space: SPACE, airlock: serves };

      // Act
      await writeOwner("token", route, part);

      // Assert: strict, so no `client_secret` key travels, not even an empty one
      const [, init] = fetch.mock.calls[0] as unknown as [string, RequestInit];
      expect(JSON.parse(init.body as string).tool_servers).toStrictEqual(TOOL_SERVERS);
    },
  );

  it("givenASpaceRoute_whenWriteItsLlms_thenTheWholeSpaceGoesBackWithTheLlmsReplaced", async () => {
    // Arrange
    const fetch = vi.fn(async () => Response.json(SPACE));
    vi.stubGlobal("fetch", fetch);
    const route = { spaceId: "acme", space: SPACE, airlock: null };
    const nomic = {
      id: "nomic",
      provider: "ollama",
      url: "http://ollama:11434",
      model: "nomic-embed-text",
    };

    // Act
    await writeOwner("token", route, { llms: [nomic] });

    // Assert: the server's own fields stay home
    const [url, init] = fetch.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("http://backend.test/v1/spaces/acme");
    expect(JSON.parse(init.body as string)).toStrictEqual({
      id: "acme",
      name: "Acme",
      description: "",
      developers: SPACE.developers,
      builders: ["nora@example.com"],
      roles: SPACE.roles,
      llms: [nomic],
      data_sources: [],
    });
  });
});

describe("the airlock's form", () => {
  it("givenANewAirlock_whenEmptyAirlockForm_thenItKeepsNoConversations", () => {
    // Arrange: nothing

    // Act
    const form = emptyAirlockForm();

    // Assert
    expect(form.conversations).toStrictEqual({ keep: false, retention_days: null });
  });

  it("givenANewAirlock_whenEmptyAirlockForm_thenItLendsNothing", () => {
    // Arrange: nothing

    // Act
    const form = emptyAirlockForm();

    // Assert: a key, not a missing one, so airlockFormOf picks the airlock's block
    expect(form).toHaveProperty("lending", null);
  });

  it("givenAnAirlockThatKeepsConversations_whenAirlockFormOf_thenTheFormCarriesTheSetting", () => {
    // Arrange
    const keeping = airlockOf({ conversations: { keep: true, retention_days: null } });

    // Act
    const form = airlockFormOf(keeping);

    // Assert
    expect(form.conversations).toStrictEqual({ keep: true, retention_days: null });
  });
});

describe("conversationsOf", () => {
  it.each<[boolean, string, { keep: boolean; retention_days: number | null }]>([
    [false, "", { keep: false, retention_days: null }],
    [false, "30", { keep: false, retention_days: null }],
    [true, "", { keep: true, retention_days: null }],
    [true, "30", { keep: true, retention_days: 30 }],
    [true, " 7 ", { keep: true, retention_days: 7 }],
  ])("givenKeep_%j_andDays_%j_whenConversationsOf_thenSent_%j", (keep, days, expected) => {
    // Arrange: the table's checkbox and text

    // Act
    const sent = conversationsOf(keep, days);

    // Assert
    expect(sent).toStrictEqual(expected);
  });
});

describe("toolsOpenLine", () => {
  it("givenToolCallers_whenSaid_thenTheyAreNamedInOrder", () => {
    // Arrange / Act
    const said = toolsOpenLine(["agents", "reporting"]);

    // Assert
    expect(said).toBe("Its tools are open to agents, reporting");
  });
});

describe("emptyAirlockForm tool callers", () => {
  it("givenANewAirlock_whenEmptied_thenItsToolsStayClosed", () => {
    expect(emptyAirlockForm().tool_callers).toEqual([]);
  });
});
