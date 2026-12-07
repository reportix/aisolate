import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { BorrowedTools } from "../BorrowedTools";

const render = (props: Parameters<typeof BorrowedTools>[0]) =>
  renderToStaticMarkup(createElement(BorrowedTools, props));

describe("BorrowedTools", () => {
  it("givenAVersionThatBorrows_whenRendered_thenABorrowedToolsSectionWithItsAirlockLentNowAndItsErrors", () => {
    // Arrange
    const borrowed = [
      { name: "hr-contracts/read_headcount", airlock: "hr-contracts", lent: true },
      { name: "hr-contracts/read_salaries", airlock: "hr-contracts", lent: true },
      { name: "budget/read_budget", airlock: "budget", lent: false },
    ];
    const errors = [{ airlock: "hr-contracts", errors: { lender_unreachable: 3, limit: 1 } }];

    // Act
    const html = render({ borrowed, errors });

    // Assert
    for (const head of ["Tool", "From", "Lent now", "Tool errors in the last day"])
      expect(html).toContain(`>${head}<`);
    expect(html).toContain("Borrowed tools");
    expect(html).toContain(">read_headcount<");
    expect(html).toContain(">hr-contracts<");
    expect(html).toContain(">yes<");
    expect(html).toContain(">no<");
    // Counted per lending airlock, so shown per airlock: the same labels on each of its tools
    expect(html.match(/lending airlock unreachable: 3, call limit reached: 1/g)).toHaveLength(2);
    // Says nothing of why a tool is not lent
    expect(html).not.toMatch(/does not exist|no such|href=/);
  });

  it.each<[string, Parameters<typeof BorrowedTools>[0]["errors"], string]>([
    // None counted, which is not the same as none known: the backend could not read them
    ["NoErrors", [], "none"],
    ["ErrorsTheBackendCouldNotRead", null, "unknown"],
  ])("givenABorrowedToolWith%s_whenRendered_thenItsErrorsCellSaysSo", (_, errors, cell) => {
    // Arrange
    const borrowed = [{ name: "budget/read_budget", airlock: "budget", lent: true }];

    // Act
    const html = render({ borrowed, errors });

    // Assert
    expect(html).toContain(`>${cell}<`);
    expect(html).not.toContain(`>${cell === "none" ? "unknown" : "none"}<`);
  });

  it("givenAVersionThatBorrowsNothing_whenRendered_thenNoSection", () => {
    // Arrange / Act
    const html = render({ borrowed: [], errors: [] });

    // Assert
    expect(html).toBe("");
  });
});
