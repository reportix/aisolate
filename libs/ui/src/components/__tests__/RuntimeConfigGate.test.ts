import { createElement, type ComponentProps } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import { createRuntimeConfig, type RuntimeConfig } from "../../lib/runtimeConfig";
import { GateView, RuntimeConfigGate } from "../RuntimeConfigGate";

type Values = { backendUrl: string };

const child = createElement("p", null, "the page itself");
const store = () => createRuntimeConfig<Values>((json) => json as Values, vi.fn<typeof fetch>());

// createElement passes the children; the prop types want them in the object.
const gate = (config: RuntimeConfig<Values>) =>
  renderToStaticMarkup(
    createElement(
      RuntimeConfigGate<Values>,
      { config } as ComponentProps<typeof RuntimeConfigGate<Values>>,
      child,
    ),
  );
const view = (status: ComponentProps<typeof GateView>["status"]) =>
  renderToStaticMarkup(
    createElement(GateView, { status } as ComponentProps<typeof GateView>, child),
  ).replaceAll("&#x27;", "'");

describe("RuntimeConfigGate", () => {
  it("givenNoConfig_whenRendered_thenLoadingAndNoChildren", () => {
    // Arrange
    const config = store();
    // Act
    const html = gate(config);
    // Assert
    expect(html).toContain("Loading…");
    expect(html).not.toContain("the page itself");
  });

  it("givenAConfig_whenRendered_thenTheChildren", () => {
    // Arrange
    const config = store();
    config.set({ backendUrl: "https://api.example.com" });
    // Act
    const html = gate(config);
    // Assert
    expect(html).toContain("the page itself");
    expect(html).not.toContain("Loading…");
  });
});

describe("GateView", () => {
  it("givenAFailedLoad_whenShown_thenABannerToTryAgain", () => {
    // Arrange / Act
    const html = view("failed");
    // Assert
    expect(html).toContain("Can't load this install's settings");
    expect(html).toContain("Try again");
    expect(html).not.toContain("the page itself");
  });
});
