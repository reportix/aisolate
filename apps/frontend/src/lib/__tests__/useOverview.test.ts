import { Unauthorized, Unreachable } from "@aisolate/ui";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { runtime } from "../env";
import { loadOverview, reloadOverview, subscribeOverview } from "../useOverview";
import { airlockOf, spaceOf } from "./airlock.fixture";
import { testConfig } from "./config.fixture";

const BUILD_SPACES = "http://backend.test/v1/build/spaces";

/** The fetch stub: `build` answers for the spaces built in; `spaces` and `airlocks` as JSON. */
function stubApi(build: () => Response, spaces: unknown[] = [], airlocks: unknown[] = []) {
  const fetch = vi.fn(async (url: string) => {
    if (url === BUILD_SPACES) return build();
    return Response.json(url.endsWith("/airlocks") ? airlocks : spaces);
  });
  vi.stubGlobal("fetch", fetch);
  return fetch;
}

describe("loadOverview", () => {
  beforeEach(() => runtime.set(testConfig({ backendUrl: "http://backend.test" })));
  afterEach(() => {
    vi.unstubAllGlobals();
    runtime.set(undefined);
  });

  it("givenAFreshCache_whenReloadOverview_thenTheNextLoadGoesToTheApi", async () => {
    // Arrange
    const fetch = vi.fn(async () => Response.json([]));
    vi.stubGlobal("fetch", fetch);
    reloadOverview();
    await loadOverview("token");
    await loadOverview("token");
    const before = fetch.mock.calls.length;

    // Act
    reloadOverview();
    await loadOverview("token");

    // Assert: one load is two calls, the spaces and the spaces the caller builds in
    expect(before).toBe(2);
    expect(fetch).toHaveBeenCalledTimes(4);
  });

  it("givenAnEmptyCache_whenTwoLoadsOverlap_thenEachOfTheLoadsCallsIsMadeOnce", async () => {
    // Arrange
    const fetch = vi.fn(async () => Response.json([]));
    vi.stubGlobal("fetch", fetch);
    reloadOverview();

    // Act
    await Promise.all([loadOverview("token"), loadOverview("token")]);

    // Assert: each of the load's two calls made once
    const urls = fetch.mock.calls.map((c) => (c as unknown as [string])[0]);
    expect(urls.sort()).toEqual([
      "http://backend.test/v1/build/spaces",
      "http://backend.test/v1/spaces",
    ]);
  });

  it("givenABuilderWhoIsNoDeveloper_whenLoaded_thenNoSpaceButTheSpacesTheyBuildIn", async () => {
    // Arrange: the spaces list shows a builder nothing; the building pages' list is theirs
    const acme = { id: "acme", name: "Acme", description: "", caller_role: "builder" };
    const fetch = vi.fn(async (url: string) =>
      Response.json(url.endsWith("/v1/build/spaces") ? [acme] : []),
    );
    vi.stubGlobal("fetch", fetch);
    reloadOverview();

    // Act
    const overview = await loadOverview("token");

    // Assert
    expect(overview.spaces).toEqual([]);
    expect(overview.buildSpaces).toEqual([acme]);
  });

  it("givenBuildSpacesFails_whenLoaded_thenTheSpacesAndAirlocksStillLoad", async () => {
    // Arrange: a backend older than this UI has no such route; the call only decides the Build row
    const space = spaceOf();
    const airlock = airlockOf();
    stubApi(() => new Response(null, { status: 404 }), [space], [airlock]);
    reloadOverview();

    // Act
    const overview = await loadOverview("token");

    // Assert: what the overview held before builders, and no spaces to build in
    expect(overview.spaces).toEqual([space]);
    expect(overview.airlocks).toEqual([airlock]);
    expect(overview.buildSpaces).toBeNull();
  });

  it.each([
    ["Unauthorized", 401, Unauthorized],
    ["Unreachable", 503, Unreachable],
  ])("givenBuildSpaces%s_whenLoaded_thenTheLoadFailsAsAnyCallWould", async (_, status, failure) => {
    // Arrange: a 401 restarts the sign-in and an unreachable backend takes the UI over, so the
    // overview must not stand without them
    stubApi(() => new Response(null, { status }), [spaceOf()]);
    reloadOverview();

    // Act
    const load = loadOverview("token");

    // Assert
    await expect(load).rejects.toBeInstanceOf(failure);
  });
});

describe("reloadOverview", () => {
  it("givenAMountedAndAnUnsubscribedListener_whenReloadOverview_thenOnlyTheMountedOneNotified", () => {
    // Arrange
    const mounted = vi.fn();
    const gone = vi.fn();
    const unsubscribe = subscribeOverview(mounted);
    subscribeOverview(gone)();

    // Act
    reloadOverview();

    // Assert
    expect(mounted).toHaveBeenCalledTimes(1);
    expect(gone).not.toHaveBeenCalled();
    unsubscribe();
  });
});
