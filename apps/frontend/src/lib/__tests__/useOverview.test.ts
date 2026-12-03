import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { loadOverview, reloadOverview, subscribeOverview } from "../useOverview";

describe("loadOverview", () => {
  beforeEach(() => vi.stubEnv("NEXT_PUBLIC_AISOLATE_URL", "http://backend.test"));
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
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

  it("givenAnEmptyCache_whenTwoLoadsOverlap_thenTheApiIsCalledOnce", async () => {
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
