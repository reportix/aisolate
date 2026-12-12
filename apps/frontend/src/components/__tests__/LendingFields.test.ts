import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { versionOf } from "@/lib/__tests__/airlock.fixture";
import { testConfig } from "@/lib/__tests__/config.fixture";
import { runtime } from "@/lib/env";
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
/** The text of the element with that id, its tags taken out. */
const textOf = (html: string, id: string) =>
  (new RegExp(`id="${id}"[^>]*>(.*?)</div>`).exec(html)?.[1] ?? "").replace(/<[^>]*>/g, "");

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

// The fields' help links the lending page in the install's source, one of its addresses.
beforeEach(() => runtime.set(testConfig()));
afterEach(() => runtime.set(undefined));

describe("lendingVersionsOf", () => {
  it("given_a_connector_among_the_versions_when_offered_then_it_with_its_tools_and_no_gateway_or_draft", () => {
    // Arrange: a connector lends the server's tools it lists, as a chat version that is no draft
    const connector = versionOf({
      version: "archive-v1",
      endpoint: null,
      form: {
        ...emptyVersionForm(),
        version: "archive-v1",
        connector: { tool_server: "archive" },
        tools: ["search_minutes", "read_minute"],
      },
    });

    // Act
    const offered = lendingVersionsOf([...VERSIONS, connector]);

    // Assert
    expect(offered).toEqual([
      { version: "archive-v1", tools: ["search_minutes", "read_minute"] },
      { version: "paused", tools: ["read_contract_terms"] },
      { version: "pub", tools: ["read_contract_terms"] },
      { version: "v1", tools: ["read_contract_terms", "read_payroll"] },
      { version: "v10", tools: ["read_leave"] },
    ]);
  });
});

describe("LendingFields' versions", () => {
  it("givenTheAirlocksVersions_whenRendered_thenTheChatVersionsThatAreNoDraftToChooseFrom", () => {
    // Arrange: a gateway runs no tool, a draft and one awaiting approval answer their testers
    // alone; a stopped one may be named, and lends nothing while it runs nothing
    const value = draftOf(null);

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

  it("givenAStoredVersionThatCannotLend_whenRendered_thenItStaysChosenAndSaysSoOnce", () => {
    // Arrange: trial is a draft now, and lists read_contract_terms all the same; the select must
    // not show another version as chosen
    const stored: Lending = {
      version: "trial",
      to: [{ ...WORKFORCE, tools: ["read_contract_terms"] }],
    };

    // Act
    const html = render({ stored, value: draftOf(stored) });

    // Assert: one note on the version; no tool reads as one trial lacks
    expect(options(html)).toEqual(["paused", "pub", "v1", "v10", "trial"]);
    expect(html).toMatch(/<option value="trial" selected="">trial \(cannot lend\)<\/option>/);
    expect(html.split("trial cannot lend")).toHaveLength(2);
    expect(html).not.toContain("not a tool of");
    expect(ticked(html)).toEqual(["read_contract_terms"]);
  });

  it("givenANewLending_whenRendered_thenNoVersionIsChosen", () => {
    // Arrange: the first version by name would be chosen for the person, not by them

    // Act
    const value = draftOf(null);
    const html = render({ value });

    // Assert
    expect(value).toStrictEqual({ version: "", to: [] });
    expect(html).toMatch(/<option value="" disabled="" selected="">Choose a version<\/option>/);
  });
});

describe("LendingFields' accessibility", () => {
  it("givenProblemsOfTheVersionAndAnEntry_whenRendered_thenEachEntryIsAFieldsetAndItsControlsAreDescribedByThem", () => {
    // Arrange
    const errors = [
      "lending.version v9 is no version of this airlock",
      "lending.to[1].tools read_payroll is not a tool of version v2",
    ];

    // Act
    const html = render({ stored: STORED, value: STORED, errors });

    // Assert: entries told apart by their legend
    expect([...html.matchAll(/<legend[^>]*>([^<]+)/g)].map((m) => m[1])).toEqual([
      "Lending",
      "Borrowing airlock 1",
      "Borrowing airlock 2",
    ]);
    // The version select is described by the version's problem
    const select = html.match(/<select[^>]*>/)?.[0] ?? "";
    const describedBy = /aria-describedby="([^"]*)"/.exec(select)?.[1].split(" ") ?? [];
    expect(describedBy).toContain("field-lending-error");
    expect(textOf(html, "field-lending-error")).toContain(errors[0]);
    // Each control of the second entry by its problem, and its ticks marked invalid
    const second = checkboxes(html).filter((input) => input.includes('id="field-lending-1-'));
    expect(second.length).toBeGreaterThan(0);
    for (const input of second) {
      expect(input).toContain('aria-describedby="field-lending-1-error"');
      expect(input).toContain('aria-invalid="true"');
    }
    expect(html).toMatch(/<input[^>]*id="field-lending-1-space"[^>]*>/);
    expect(html.match(/<input[^>]*id="field-lending-1-space"[^>]*>/)?.[0]).toContain(
      'aria-describedby="field-lending-1-error"',
    );
    expect(textOf(html, "field-lending-1-error")).toContain(errors[1]);
    expect(textOf(html, "field-lending-0-error")).toBe("");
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
    const sent = lendingOf(value, STORED);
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

  it.each<[string, Lending | null]>([
    ["WithEntries", STORED],
    // A deploy may write a block with no entry: it goes back as written, not as null
    ["WithNoEntry", { version: "v1", to: [] }],
    ["None", null],
  ])("givenAnUntouchedLending%s_whenSubmitted_thenExactlyTheStoredBlockGoesBack", (_, stored) => {
    // Arrange
    const value = draftOf(stored);

    // Act
    const sent = lendingOf(value, stored);
    const html = render({ stored, value });

    // Assert
    expect(sent).toStrictEqual(stored);
    expect(html).not.toContain("Saving withdraws");
  });

  it("givenTypedIdsWithSpaces_whenSubmitted_thenTheyAreTrimmed", () => {
    // Arrange
    const value: Lending = {
      version: "v1",
      to: [{ space: " finance ", airlock: "workforce-cost ", tools: ["read_payroll"] }],
    };

    // Act
    const sent = lendingOf(value, null);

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
    const html = render({ value: draftOf(null) });

    // Assert
    expect(html).toContain("another team's airlock, its handlers and its model");
    expect(html).toMatch(
      /<a href="[^"]*\/docs\/lending\.md" target="_blank" rel="noopener noreferrer"/,
    );
  });
});
