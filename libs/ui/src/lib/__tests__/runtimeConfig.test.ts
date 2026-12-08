import { describe, expect, it, vi } from "vitest";
import { createRuntimeConfig } from "../runtimeConfig";

type Values = { backendUrl: string };

const answer = (status: number, body: unknown = { backendUrl: "https://api.example.com" }) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

describe("createRuntimeConfig", () => {
  it("givenNothingLoaded_whenRead_thenThrows", () => {
    // Arrange
    const config = createRuntimeConfig<Values>((json) => json as Values, vi.fn<typeof fetch>());
    // Act / Assert
    expect(() => config.get()).toThrow("The configuration was read before /api/config answered");
  });

  it("givenTheRoute_whenLoaded_thenParsedOnceWithNoStore", async () => {
    // Arrange
    const fetcher = vi.fn<typeof fetch>(async () => answer(200));
    const parsed: Values = { backendUrl: "parsed" };
    const parse = vi.fn<(json: unknown) => Values>(() => parsed);
    const config = createRuntimeConfig(parse, fetcher);
    // Act
    await Promise.all([config.load(), config.load()]);
    // Assert
    expect(fetcher).toHaveBeenCalledTimes(1);
    expect(fetcher).toHaveBeenCalledWith("/api/config", { cache: "no-store" });
    expect(parse).toHaveBeenCalledTimes(1);
    expect(parse).toHaveBeenCalledWith({ backendUrl: "https://api.example.com" });
    expect(config.get()).toBe(parsed);
  });

  it("givenAFailedFetch_whenLoadedAgain_thenItRetries", async () => {
    // Arrange
    const fetcher = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(answer(503, { title: "Service Unavailable" }))
      .mockResolvedValueOnce(answer(200));
    const config = createRuntimeConfig<Values>((json) => json as Values, fetcher);
    // Act
    const first = config.load();
    await expect(first).rejects.toThrow();
    const second = await config.load();
    // Assert
    expect(second).toEqual({ backendUrl: "https://api.example.com" });
    expect(config.get()).toEqual({ backendUrl: "https://api.example.com" });
    expect(fetcher).toHaveBeenCalledTimes(2);
  });

  it("givenAValueSet_whenRead_thenItAndNoFetch", async () => {
    // Arrange
    const fetcher = vi.fn<typeof fetch>();
    const config = createRuntimeConfig<Values>((json) => json as Values, fetcher);
    // Act
    config.set({ backendUrl: "set" });
    // Assert
    expect(config.get()).toEqual({ backendUrl: "set" });
    expect(await config.load()).toEqual({ backendUrl: "set" });
    expect(fetcher).not.toHaveBeenCalled();
    config.set(undefined);
    expect(() => config.get()).toThrow("The configuration was read before /api/config answered");
  });
});
