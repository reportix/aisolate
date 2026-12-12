import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { BorrowedTools } from "../BorrowedTools";

const render = (props: Parameters<typeof BorrowedTools>[0]) =>
  renderToStaticMarkup(createElement(BorrowedTools, props));

describe("BorrowedTools", () => {
  it("givenTwoToolsOfOneLendingAirlock_whenRendered_thenItsErrorsOnceInTheErrorsTable", () => {
    // Arrange
    const borrowed = [
      { name: "hr-contracts/read_headcount", airlock: "hr-contracts", lent: true, outside: false },
      { name: "hr-contracts/read_salaries", airlock: "hr-contracts", lent: true, outside: false },
      { name: "budget/read_budget", airlock: "budget", lent: false, outside: false },
    ];
    const errors = [{ airlock: "hr-contracts", errors: { lender_unreachable: 3, limit: 1 } }];

    // Act
    const html = render({ borrowed, errors });

    // Assert
    for (const head of ["Tool", "From", "Lent now", "Lending airlock", "Errors"])
      expect(html).toContain(`>${head}<`);
    expect(html).toContain("Borrowed tools");
    expect(html).toContain("Tool errors in the last day");
    expect(html).toContain(">read_headcount<");
    // The From column, in the tools table alone: one cell for each tool
    const [tools, errorsTable] = html.split("Tool errors in the last day");
    expect(tools.match(/<td[^>]*>hr-contracts<\/td>/g)).toHaveLength(2);
    expect(tools.match(/<td[^>]*>budget<\/td>/g)).toHaveLength(1);
    expect(errorsTable.match(/<td[^>]*>hr-contracts<\/td>/g)).toHaveLength(1);
    expect(errorsTable.match(/<td[^>]*>budget<\/td>/g)).toHaveLength(1);
    expect(html).toContain(">yes<");
    expect(html).toContain(">no<");
    // Counted per lending airlock, so shown once per airlock, not on each of its tools
    expect(html.match(/lending airlock unreachable: 3, call limit reached: 1/g)).toHaveLength(1);
    // The airlock without errors has its own row beside the one that has
    expect(html.match(/>none</g)).toHaveLength(1);
    expect(html).not.toContain("not for each tool");
    // Says nothing of why a tool is not lent
    expect(html).not.toMatch(/does not exist|no such|href=/);
  });

  it.each<[string, Parameters<typeof BorrowedTools>[0]["errors"], string]>([
    // None counted, which is not the same as none known: the backend could not read them
    ["AnAirlockWithoutErrors", [], "none"],
    ["ErrorsTheBackendCouldNotRead", null, "unknown"],
  ])("given%s_whenRendered_thenItsRowSaysSo", (_, errors, cell) => {
    // Arrange
    const borrowed = [
      { name: "budget/read_budget", airlock: "budget", lent: true, outside: false },
      { name: "hr-contracts/read_salaries", airlock: "hr-contracts", lent: true, outside: false },
      { name: "hr-contracts/read_headcount", airlock: "hr-contracts", lent: true, outside: false },
    ];

    // Act
    const html = render({ borrowed, errors });

    // Assert: one row for each lending airlock, not for each of its three tools
    expect(html.match(new RegExp(`>${cell}<`, "g"))).toHaveLength(2);
    expect(html).not.toContain(`>${cell === "none" ? "unknown" : "none"}<`);
  });

  it("givenToolsOfTwoAirlocksInterleaved_whenRendered_thenRowsInTheOrderTheToolsFirstNameThem", () => {
    // Arrange
    const borrowed = [
      { name: "hr-contracts/a", airlock: "hr-contracts", lent: true, outside: false },
      { name: "budget/b", airlock: "budget", lent: true, outside: false },
      { name: "hr-contracts/c", airlock: "hr-contracts", lent: true, outside: false },
    ];

    // Act
    const html = render({ borrowed, errors: [] });

    // Assert
    const errorsTable = html.split("Tool errors in the last day")[1];
    expect(errorsTable.indexOf(">hr-contracts<")).toBeLessThan(errorsTable.indexOf(">budget<"));
    expect(errorsTable.match(/<tr/g)).toHaveLength(3);
  });

  it("givenAVersionThatBorrowsNothing_whenRendered_thenNoSection", () => {
    // Arrange / Act
    const html = render({ borrowed: [], errors: [] });

    // Assert
    expect(html).toBe("");
  });

  it("given_a_tool_lent_by_a_connector_when_shown_then_marked", () => {
    // Arrange
    const borrowed = [
      { name: "records/read_archive", airlock: "records", lent: true, outside: true },
    ];

    // Act
    const html = render({ borrowed, errors: [] });

    // Assert: the airlock, then the mark, muted, in the From cell
    expect(html).toMatch(/<td[^>]*>records<span[^>]*> \(outside tool server\)<\/span><\/td>/);
  });

  it("given_a_chat_lender_when_shown_then_not_marked", () => {
    // Arrange
    const borrowed = [{ name: "hr/read_headcount", airlock: "hr", lent: true, outside: false }];

    // Act
    const html = render({ borrowed, errors: [] });

    // Assert
    expect(html).not.toContain("outside tool server");
  });
});
