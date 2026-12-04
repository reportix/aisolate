import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { spaceOf, versionOf } from "@/lib/__tests__/airlock.fixture";
import type { AirlockVersion, Code, Space } from "@/lib/types";
import { OpenForBuilding } from "../OpenForBuilding";

/** What `aisolate deploy` brought: one tool and no handler. */
const CODE: Code = {
  digest: "sha256:4f1c",
  size: 2048,
  language: "python",
  tools: [{ name: "contracts", description: "", plugin: "hr", data_source: "hr" }],
  handlers: [],
};

const header = (version: AirlockVersion, space: Space = spaceOf()) =>
  renderToStaticMarkup(
    createElement(OpenForBuilding, { space, version, busy: false, onChange: () => undefined }),
  );

describe("OpenForBuilding", () => {
  it.each<[string, Partial<AirlockVersion>, "shown" | "hidden"]>([
    ["a_version_with_code", { jar: CODE }, "shown"],
    // The backend refuses to open either, so neither is offered.
    ["a_version_without_code", { jar: null }, "hidden"],
    [
      "a_built_version",
      { jar: CODE, built_from: "v1", built_by: "nora@example.com", state: "draft" },
      "hidden",
    ],
  ])("given_%s_when_version_header_rendered_then_the_switch_is_%s", (_, over, expected) => {
    // Arrange
    const version = versionOf(over);

    // Act
    const html = header(version);

    // Assert
    expect(html.includes('role="switch"')).toBe(expected === "shown");
    expect(html.includes("Open for building")).toBe(expected === "shown");
  });

  it.each([
    [false, "false"],
    [true, "true"],
  ])(
    "given_a_version_opened_%s_when_version_header_rendered_then_the_switch_says_so",
    (opened, checked) => {
      // Arrange
      const version = versionOf({ jar: CODE, opened });

      // Act
      const html = header(version);

      // Assert
      expect(html).toContain(`aria-checked="${checked}"`);
      // What opening offers, truly: builders choose among every model the airlock sees, never
      // this version's own
      expect(html).toContain(
        "Builders of this space can build versions from this one: from its prompt and the tools it lists, with any model this airlock sees (those defined for all of AIsolate, on the space and on the airlock), never one this version defines for itself.",
      );
      expect(html).not.toContain("its model");
    },
  );

  it("given_a_viewer_who_may_not_change_the_airlock_when_version_header_rendered_then_no_switch", () => {
    // Arrange: the backend lets the space's developers and the admin open a version
    const version = versionOf({ jar: CODE });

    // Act
    const html = header(version, spaceOf({ caller_role: null }));

    // Assert
    expect(html).toBe("");
  });
});
