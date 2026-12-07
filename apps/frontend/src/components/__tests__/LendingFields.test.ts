import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import { versionOf } from "@/lib/__tests__/airlock.fixture";
import type { AirlockVersion, BuiltState, Lending, Move } from "@/lib/types";
import { emptyVersionForm } from "@/lib/version";
import {
  LendingFields,
  type LendingOption,
  draftOf,
  lendingOf,
  lendingVersionsOf,
} from "../LendingFields";

/** A chat version listing `tools`, a developer's unless `over` says otherwise. */
const chat = (version: string, tools: string[], over: Partial<AirlockVersion> = {}) =>
  versionOf({ version, form: { ...emptyVersionForm(), version, llm: "granite", tools }, ...over });

const built = (version: string, state: BuiltState) =>
  chat(version, ["read_contract_terms"], {
    built_from: "v1",
    built_by: "nora@example.com",
    state,
  });

/** Every kind of version an airlock has: the developers', a gateway, and built ones in each state. */
const VERSIONS: AirlockVersion[] = [
  // v1 borrows a tool itself: a borrowed tool is never lent onward.
  chat("v1", ["read_contract_terms", "read_payroll", "finance-planning/read_budget"]),
  chat("v10", ["read_leave"]),
  versionOf({
    version: "gw",
    form: {
      ...emptyVersionForm(),
      version: "gw",
      gateway: { models: ["granite"], on_behalf_of: [] },
    },
  }),
  built("trial", "draft"),
  built("review", "awaiting_approval"),
  built("pub", "published"),
  built("paused", "stopped"),
];

const OPTION: LendingOption = { versions: lendingVersionsOf(VERSIONS), moves: [] };

const CONTROL = {
  id: "field-lending",
  "aria-describedby": "field-lending-error field-lending-help",
  autoComplete: "off",
  onBlur: () => undefined,
  onInput: () => undefined,
};

const render = ({
  option = OPTION,
  stored = null as Lending | null,
  value,
  errors = [] as string[],
}: {
  option?: LendingOption;
  stored?: Lending | null;
  value: Lending;
  errors?: string[];
}) =>
  renderToStaticMarkup(
    createElement(LendingFields, {
      option,
      stored,
      value,
      onChange: vi.fn(),
      control: CONTROL,
      errors,
    }),
  ).replaceAll("&#x27;", "'");

const options = (html: string) =>
  [...(html.match(/<select[^>]*>.*?<\/select>/)?.[0] ?? "").matchAll(/<option value="([^"]*)"/g)]
    .map((m) => m[1])
    .filter(Boolean);
const checkboxes = (html: string) => html.match(/<input[^>]*type="checkbox"[^>]*>/g) ?? [];
const valueOf = (input: string) => /value="([^"]+)"/.exec(input)?.[1];
const ticks = (html: string) => checkboxes(html).map(valueOf);
const ticked = (html: string) =>
  checkboxes(html)
    .filter((input) => input.includes('checked=""'))
    .map(valueOf);

const WORKFORCE = { space: "finance", airlock: "workforce-cost" };
const PLANNER = { space: "ops", airlock: "planner" };

/** What the airlock lends now: v1's tools to two airlocks of other spaces. */
const STORED: Lending = {
  version: "v1",
  to: [
    { ...WORKFORCE, tools: ["read_contract_terms", "read_payroll"] },
    { ...PLANNER, tools: ["read_payroll"] },
  ],
};

describe("LendingFields' versions", () => {
  it("givenTheAirlocksVersions_whenRendered_thenTheChatVersionsThatAreNoDraftToChooseFrom", () => {
    // Arrange: a gateway runs no tool, a draft and one awaiting approval answer their testers
    // alone; a stopped one may be named, and lends nothing while it runs nothing
    const value = draftOf(null, OPTION.versions);

    // Act
    const html = render({ value });

    // Assert
    expect(options(html)).toEqual(["paused", "pub", "v1", "v10"]);
  });

  it.each([
    ["v1", ["read_contract_terms", "read_payroll"]],
    ["v10", ["read_leave"]],
  ])(
    "givenAnEntry_whenItsToolsAreChosen_thenOnlyTheChosenVersionsTools: %s",
    (version, offered) => {
      // Arrange
      const value: Lending = { version, to: [{ ...WORKFORCE, tools: [] }] };

      // Act
      const html = render({ value });

      // Assert: v1's borrowed finance-planning/read_budget is not offered, nor another version's
      expect(ticks(html)).toEqual(offered);
    },
  );

  it("givenAnEntryHoldingAToolTheVersionLacks_whenRendered_thenItStaysTickedAndSaysSo", () => {
    // Arrange: moved to v10, which does not list read_payroll; a tick that vanished would drop it
    const value: Lending = { version: "v10", to: [{ ...WORKFORCE, tools: ["read_payroll"] }] };

    // Act
    const html = render({ value });

    // Assert
    expect(ticks(html)).toEqual(["read_leave", "read_payroll"]);
    expect(ticked(html)).toEqual(["read_payroll"]);
    expect(html).toContain("not a tool of v10");
  });

  it("givenAStoredVersionThatCannotLend_whenRendered_thenItStaysChosenAndSaysSo", () => {
    // Arrange: trial is a draft now; the select must not show another version as chosen
    const stored: Lending = { version: "trial", to: [{ ...WORKFORCE, tools: ["read_payroll"] }] };

    // Act
    const html = render({ stored, value: draftOf(stored, OPTION.versions) });

    // Assert
    expect(options(html)).toEqual(["paused", "pub", "v1", "v10", "trial"]);
    expect(html).toMatch(/<option value="trial" selected="">trial \(cannot lend\)<\/option>/);
  });
});

describe("LendingFields' moves", () => {
  const MOVES: Move[] = [
    {
      version: "v10",
      lacks: [{ tool: "read_contract_terms", borrowers: [WORKFORCE] }],
      changed: [{ tool: "read_payroll", borrowers: [WORKFORCE, PLANNER] }],
    },
    { version: "pub", lacks: [], changed: [] },
  ];

  it("givenAnotherVersionChosen_whenRendered_thenWhatItLacksOrChangesAndWhoBorrows", () => {
    // Arrange
    const value: Lending = { ...STORED, version: "v10" };

    // Act
    const html = render({ option: { ...OPTION, moves: MOVES }, stored: STORED, value });

    // Assert
    expect(html).toContain("v10 lacks read_contract_terms, lent to finance/workforce-cost.");
    expect(html).toContain(
      "v10 has another input schema for read_payroll, lent to finance/workforce-cost, ops/planner.",
    );
  });

  it("givenTheLendingVersionChosen_whenRendered_thenNoMoveIsSaid", () => {
    // Arrange: the moves are the backend's for every other version, v10 among them

    // Act
    const html = render({ option: { ...OPTION, moves: MOVES }, stored: STORED, value: STORED });

    // Assert
    expect(html).not.toContain("lacks");
    expect(html).not.toContain("input schema");
  });
});

describe("what a save of the lending sends", () => {
  it("givenNoEntry_whenSubmitted_thenLendingNull", () => {
    // Arrange: every entry removed from a lending that lends
    const value: Lending = { version: "v1", to: [] };

    // Act
    const sent = lendingOf(value);
    const html = render({ stored: STORED, value });

    // Assert: null withdraws every entry, and the form says so before it is sent
    expect(sent).toBeNull();
    expect(html).toContain("Saving withdraws every tool this airlock lends.");
  });

  it.each([
    ["EveryEntryRemoved", [], "Saving withdraws every tool this airlock lends."],
    [
      "OneEntryRemoved",
      [STORED.to[0]],
      "Saving withdraws every tool this airlock lends to ops/planner.",
    ],
    ["NoEntryRemoved", STORED.to, null],
  ])("given%s_whenRendered_thenWhatTheSaveWithdrawsIsSaid", (_, to, said) => {
    // Arrange
    const value: Lending = { version: "v1", to };

    // Act
    const html = render({ stored: STORED, value });

    // Assert
    if (said) expect(html).toContain(said);
    else expect(html).not.toContain("Saving withdraws");
  });

  it("givenAnUntouchedLending_whenSubmitted_thenTheStoredBlockGoesBack", () => {
    // Arrange
    const value = draftOf(STORED, OPTION.versions);

    // Act
    const sent = lendingOf(value);

    // Assert
    expect(sent).toStrictEqual(STORED);
  });

  it("givenTypedIdsWithSpaces_whenSubmitted_thenTheyAreTrimmed", () => {
    // Arrange
    const value: Lending = {
      version: "v1",
      to: [{ space: " finance ", airlock: "workforce-cost ", tools: ["read_payroll"] }],
    };

    // Act
    const sent = lendingOf(value);

    // Assert
    expect(sent).toStrictEqual({
      version: "v1",
      to: [{ ...WORKFORCE, tools: ["read_payroll"] }],
    });
  });
});

describe("LendingFields' help", () => {
  it("givenTheFields_whenRendered_thenTheHelpSaysWhereTheRowsGoAndLinksTheLendingPage", () => {
    // Arrange / Act
    const html = render({ value: draftOf(null, OPTION.versions) });

    // Assert
    expect(html).toContain("another team's airlock, its handlers and its model");
    expect(html).toMatch(
      /<a href="[^"]*\/docs\/lending\.md" target="_blank" rel="noopener noreferrer"/,
    );
  });
});
