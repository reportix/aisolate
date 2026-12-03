import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { VersionCounts } from "../VersionCounts";

describe("VersionCounts", () => {
  it("given_counts_when_rendered_then_exchanges_dont_know_and_verdicts_and_no_text", () => {
    // Arrange
    const counts = {
      exchanges: 1840,
      dont_know: 12,
      verifications: { pass: 1700, warn: 9, fail: 3 },
    };

    // Act
    const html = renderToStaticMarkup(
      createElement(VersionCounts, { version: "trial", counts, onClose: () => undefined }),
    );

    // Assert: each count by its words, numbers alone; nothing anybody asked or was answered
    const rows = [...html.matchAll(/<dt[^>]*>([^<]+)<\/dt><dd[^>]*>([^<]+)<\/dd>/g)].map((m) => [
      m[1],
      m[2],
    ]);
    expect(rows).toEqual([
      ["Exchanges", "1,840"],
      ["Don&#x27;t know", "12"],
      ["Verifications passed", "1,700"],
      ["Verifications warned", "9"],
      ["Verifications failed", "3"],
    ]);
    expect(html).not.toMatch(/question|answer|prompt/i);
  });

  it("given_counts_not_loaded_when_rendered_then_no_number_yet", () => {
    // Arrange / Act
    const html = renderToStaticMarkup(
      createElement(VersionCounts, { version: "trial", counts: null, onClose: () => undefined }),
    );

    // Assert
    expect(html).not.toMatch(/<dd/);
  });

  it.each([
    [false, true],
    [true, false],
  ])(
    "given_counts_not_there_and_failed_%s_when_rendered_then_loading_shown_%s",
    (failed, loading) => {
      // Arrange / Act: a read that failed has its banner above; nothing is loading any more
      const html = renderToStaticMarkup(
        createElement(VersionCounts, {
          version: "trial",
          counts: null,
          failed,
          onClose: () => undefined,
        }),
      );

      // Assert
      expect(html.includes("animate-pulse")).toBe(loading);
    },
  );
});
