import { describe, expect, it } from "vitest";
import { differences } from "../differences";
import { builtOf, openedOf } from "./airlock.fixture";

describe("differences", () => {
  it("given_built_version_with_another_prompt_when_compared_then_both_prompts_and_changed", () => {
    // Arrange: trial asks v1's model to answer briefly too
    const built = builtOf({ prompt: "Answer from the contracts alone, briefly." });

    // Act
    const { prompt } = differences(built);

    // Assert
    expect(prompt).toEqual({
      opened: "Answer from the contracts alone.",
      built: "Answer from the contracts alone, briefly.",
      changed: true,
    });
  });

  it("given_built_version_with_the_same_prompt_when_compared_then_not_changed", () => {
    // Arrange
    const built = builtOf({ prompt: "Answer from the contracts alone." });

    // Act
    const { prompt } = differences(built);

    // Assert
    expect(prompt.changed).toBe(false);
  });

  it("given_built_version_with_the_same_model_when_compared_then_not_changed", () => {
    // Arrange: v1 answers with granite, and so does trial
    const built = builtOf({ llm: "granite" });

    // Act
    const { model } = differences(built);

    // Assert
    expect(model).toEqual({ opened: "granite", built: "granite", changed: false });
  });

  it("given_built_version_with_another_model_when_compared_then_both_and_changed", () => {
    // Arrange
    const built = builtOf({ llm: "gpt" });

    // Act
    const { model } = differences(built);

    // Assert
    expect(model).toEqual({ opened: "granite", built: "gpt", changed: true });
  });

  it("given_opened_version_whose_model_is_its_own_when_compared_then_changed", () => {
    // Arrange: the backend sends "" for a model v1 defines itself, which no built version can pick
    const built = builtOf({ llm: "granite", opened: openedOf({ llm: "" }) });

    // Act
    const { model } = differences(built);

    // Assert
    expect(model).toEqual({ opened: "", built: "granite", changed: true });
  });

  it("given_built_version_with_one_tool_left_out_when_compared_then_kept_and_dropped", () => {
    // Arrange: v1 lists contracts and holidays; trial keeps contracts alone
    const built = builtOf({ tools: ["contracts"] });

    // Act
    const { tools } = differences(built);

    // Assert
    expect(tools).toEqual({ kept: ["contracts"], dropped: ["holidays"] });
  });

  it("given_built_version_with_a_tool_its_opened_version_no_longer_lists_when_compared_then_kept_after_those_it_lists", () => {
    // Arrange: a deploy of v1 took payslips away (it makes trial Invalid), and trial chose it first
    const built = builtOf({ tools: ["payslips", "holidays", "contracts"] });

    // Act
    const { tools } = differences(built);

    // Assert: in v1's order, then the one it no longer lists
    expect(tools).toEqual({ kept: ["contracts", "holidays", "payslips"], dropped: [] });
  });
});
