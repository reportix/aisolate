import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { emptySpaceForm, spaceFormOf, writeOwner } from "../scope";
import { airlockOf, spaceOf } from "./airlock.fixture";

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
  beforeEach(() => vi.stubEnv("NEXT_PUBLIC_AISOLATE_URL", "http://backend.test"));
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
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
      llms: [],
      data_sources: [],
    });
  });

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
