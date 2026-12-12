import { createElement, type ComponentProps } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { formFrom } from "@/lib/build";
import { builtOf, openedOf } from "@/lib/__tests__/airlock.fixture";
import { BuildEditor } from "../BuildEditor";

type Props = ComponentProps<typeof BuildEditor>;

const editor = (over: Partial<Props> = {}) =>
  renderToStaticMarkup(
    createElement(BuildEditor, {
      opened: openedOf(),
      initial: formFrom(openedOf(), "nora@example.com"),
      builder: "nora@example.com",
      label: "Save",
      errors: [],
      busy: false,
      onSubmit: () => undefined,
      onCancel: () => undefined,
      ...over,
    }),
  );

const options = (html: string) =>
  [...html.matchAll(/<option[^>]*value="([^"]*)"[^>]*>([^<]*)/g)].map((m) => [m[1], m[2]]);

describe("BuildEditor", () => {
  it("given_editor_when_rendered_then_models_by_id_and_name_and_no_url", () => {
    // Arrange
    const opened = openedOf();

    // Act
    const html = editor({ opened });

    // Assert: a builder is shown no model server, provider or credential
    expect(options(html)).toEqual([
      ["granite", "granite — granite4.1:8b"],
      ["gpt", "gpt — granite4.1:8b"],
    ]);
    expect(html).not.toContain("http");
  });

  it("given_editor_when_rendered_then_each_tool_with_description_and_data_source", () => {
    // Arrange
    const opened = openedOf();

    // Act
    const html = editor({ opened });

    // Assert
    expect(html).toMatch(/contracts[\s\S]*Finds the contract of an employee\.[\s\S]*reads hr/);
    expect(html).toMatch(
      /holidays[\s\S]*Counts the days of leave left\.[\s\S]*reads no data source/,
    );
    expect(html.match(/type="checkbox"/g)).toHaveLength(2);
  });

  it("givenABorrowedToolOffered_whenRendered_thenItSaysWhichAirlockLendsIt", () => {
    // Arrange: a borrowed name comes with no description and a lender, never whether it is lent
    const opened = openedOf({
      tools: [
        ...openedOf().tools,
        {
          name: "hr-contracts/read_headcount",
          description: "",
          data_source: null,
          lender: "hr-contracts",
          outside: false,
        },
      ],
    });

    // Act
    const html = editor({ opened });

    // Assert
    expect(html).toMatch(/hr-contracts\/read_headcount[\s\S]*lent by the airlock hr-contracts/);
    expect(html).not.toMatch(/not lent|is lent now/i);
    expect(html.match(/lent by the airlock/g)).toHaveLength(1);
  });

  it("given_a_tool_lent_by_a_connector_when_shown_then_marked", () => {
    // Arrange
    const opened = openedOf({
      tools: [
        {
          name: "records/read_archive",
          description: "",
          data_source: null,
          lender: "records",
          outside: true,
        },
        {
          name: "hr-contracts/read_headcount",
          description: "",
          data_source: null,
          lender: "hr-contracts",
          outside: false,
        },
      ],
    });

    // Act
    const html = editor({ opened });

    // Assert: said of the one alone
    expect(html).toContain("lent by the airlock records, an outside tool server");
    expect(html.match(/an outside tool server/g)).toHaveLength(1);
    expect(html).toContain("lent by the airlock hr-contracts<");
  });

  it("given_prompt_over_the_limit_when_rendered_then_the_count_and_the_limit_shown", () => {
    // Arrange
    const initial = { ...formFrom(openedOf(), "nora@example.com"), prompt: "a".repeat(8001) };

    // Act
    const html = editor({ initial });

    // Assert
    expect(html).toContain("8001 / 8000");
  });

  it("given_description_over_the_limit_when_rendered_then_the_count_and_the_limit_shown", () => {
    // Arrange
    const initial = { ...formFrom(openedOf(), "nora@example.com"), description: "a".repeat(2001) };

    // Act
    const html = editor({ initial });

    // Assert: as the prompt's
    expect(html).toContain("2001 / 2000");
  });

  it("given_existing_draft_when_rendered_then_name_is_fixed", () => {
    // Arrange
    const initial = { ...formFrom(openedOf(), "nora@example.com"), version: "trial" };

    // Act
    const html = editor({ initial, existing: true });

    // Assert
    const name = html.match(/<input[^>]*value="trial"[^>]*>/)?.[0] ?? "";
    expect(name.toLowerCase()).toContain("readonly");
  });

  it("given_new_version_when_rendered_then_name_can_be_typed", () => {
    // Arrange
    const initial = formFrom(openedOf(), "nora@example.com");

    // Act
    const html = editor({ initial });

    // Assert
    const name = html.match(/<input[^>]*id="field-name"[^>]*>/)?.[0] ?? "";
    expect(name.toLowerCase()).not.toContain("readonly");
  });

  it("given_opened_version_whose_model_is_its_own_when_rendered_then_a_model_to_pick", () => {
    // Arrange
    const initial = formFrom(openedOf({ llm: "" }), "nora@example.com");

    // Act
    const html = editor({ initial });

    // Assert: nothing picked for the builder; the first option asks
    expect(options(html)[0]).toEqual(["", "Pick a model"]);
    expect(html).toMatch(/<option[^>]*value=""[^>]*selected/);
  });

  it("given_invalid_draft_whose_model_is_not_offered_when_rendered_then_its_id_marked_beside_the_reason", () => {
    // Arrange: a model removed since, or one the opened version defines itself
    const version = builtOf({ llm: "qwen", invalid_reason: "llm: qwen is v1's own model" });
    const initial = { ...formFrom(version.opened, "nora@example.com"), llm: version.llm };

    // Act
    const html = editor({ initial, existing: true, invalidReason: version.invalid_reason });

    // Assert
    expect(options(html)).toContainEqual(["qwen", "qwen — not offered any more"]);
    expect(html).toContain("llm: qwen is v1&#x27;s own model");
  });

  it("given_invalid_draft_with_a_tool_not_offered_when_rendered_then_it_can_be_unticked", () => {
    // Arrange: the opened version no longer lists it
    const initial = {
      ...formFrom(openedOf(), "nora@example.com"),
      tools: ["contracts", "payslips"],
    };

    // Act
    const html = editor({ initial, existing: true });

    // Assert
    expect(html).toMatch(/payslips[\s\S]*not offered any more/);
    expect(html.match(/type="checkbox"/g)).toHaveLength(3);
  });

  // A builder is a tester of their own draft, and is still refused by it when its airlock does not
  // admit them: no role it lists, or no account where the chat signs in. The help must not say
  // otherwise.
  it("given_editor_when_rendered_then_the_testers_help_says_the_builder_too_needs_the_airlock", () => {
    // Arrange / Act
    const html = editor();

    // Assert
    expect(html).not.toContain("You always may");
    expect(html).toContain(
      "Each of them, you included, asks it only with a role its airlock admits, signed in where the chat signs in.",
    );
  });

  it("given_testers_when_rendered_then_the_builder_shown_apart_and_the_others_one_a_line", () => {
    // Arrange
    const initial = {
      ...formFrom(openedOf(), "nora@example.com"),
      testers: ["nora@example.com", "eric@example.com", "ivy@example.com"],
    };

    // Act
    const html = editor({ initial });

    // Assert: the builder cannot be typed away; the others are the textarea's lines
    expect(html).toContain("nora@example.com");
    const others = html.match(/<textarea[^>]*id="field-testers"[^>]*>([^<]*)<\/textarea>/)?.[1];
    expect(others).toBe("eric@example.com\nivy@example.com");
  });

  // A select with nothing in it leaves a builder stuck without a word.
  it("given_no_model_offered_when_rendered_then_it_says_so_and_who_can_change_it", () => {
    // Arrange: the airlock, its space and AIsolate define none but the opened version's own
    const opened = openedOf({ llm: "", models: [] });

    // Act
    const html = editor({ opened, initial: formFrom(opened, "nora@example.com") });

    // Assert
    expect(html).not.toContain("<select");
    expect(html).toContain(
      "No model is offered: a developer of the space defines one on the airlock or the space, or the admin one for all of AIsolate.",
    );
  });
});
