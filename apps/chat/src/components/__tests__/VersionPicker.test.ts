import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { AirlockVersion } from "@/lib/api";
import { VersionPicker } from "../VersionPicker";

const version = (name: string): AirlockVersion => ({
  version: name,
  description: "",
  endpoint: "",
  tools: [],
});

const render = (versions: AirlockVersion[], selected: string) =>
  renderToStaticMarkup(createElement(VersionPicker, { versions, selected, onPick: () => {} }));

describe("VersionPicker", () => {
  it("given_one_version_that_answers_when_rendered_then_no_choice_to_make", () => {
    // Arrange / Act: the airlock pill names a lone version
    const html = render([version("v1")], "v1");

    // Assert
    expect(html).toBe("");
  });

  // An open chat whose version is gone keeps it until the person picks another: with one left,
  // that one is still a choice they make, never taken for them.
  it("given_the_chats_version_gone_and_one_other_left_when_rendered_then_a_choice_to_make", () => {
    // Arrange / Act
    const html = render([version("v1")], "trial");

    // Assert
    expect(html).toContain("Choose a version");
  });

  it("given_an_airlock_that_runs_no_version_when_rendered_then_nothing_to_choose", () => {
    // Arrange / Act
    const html = render([], "trial");

    // Assert
    expect(html).toBe("");
  });
});
