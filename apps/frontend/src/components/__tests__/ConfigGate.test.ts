import { createElement, type ReactNode } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it, vi } from "vitest";
import { userManager } from "@/lib/auth";
import { runtime } from "@/lib/env";
import { AuthGate } from "../AuthGate";
import { ConfigGate } from "../ConfigGate";

const refusal = (act: () => unknown) => {
  try {
    act();
  } catch (e) {
    return e as Error;
  }
  throw new Error("expected a refusal");
};

describe("ConfigGate", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("givenNoConfig_whenTheSignInGateIsInside_thenNoSignInStarts", () => {
    // Arrange: a browser, so a throw can only come from the empty store; nothing earlier in this
    // file built the sign-in manager, which userManager() keeps once built
    runtime.set(undefined);
    vi.stubGlobal("window", { location: { origin: "http://ui.test", pathname: "/", search: "" } });
    // AuthGate's child is a function of the user, which createElement's children are not typed as.
    const page = (() => "the overview") as unknown as ReactNode;
    const signInGate = createElement(AuthGate, null, page);

    // Act
    const html = renderToStaticMarkup(createElement(ConfigGate, null, signInGate));
    const building = refusal(() => userManager());

    // Assert
    expect(html).toContain("Loading…");
    expect(html).not.toContain("Signing in…");
    expect(building.message).toBe("The configuration was read before /api/config answered");
  });
});
