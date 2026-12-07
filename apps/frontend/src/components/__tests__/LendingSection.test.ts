import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { LendingEvent, LendingOverview } from "@/lib/types";
import { LendingSection } from "../LendingSection";

const overview: LendingOverview = {
  lending: {
    version: "v2",
    to: [
      { space: "workforce-cost", airlock: "planning", tools: ["headcount"] },
      { space: "hr-acme", airlock: "hr-contracts", tools: ["contracts"] },
    ],
  },
  borrowers: [
    {
      space: "workforce-cost",
      airlock: "planning",
      tools: ["headcount"],
      lends: true,
      versions: [
        { version: "v1", models: [{ id: "m1", provider: "ollama", model: "granite" }] },
        { version: "v2", models: [] },
      ],
    },
    {
      space: "hr-acme",
      airlock: "hr-contracts",
      tools: ["contracts"],
      lends: false,
      versions: [],
    },
  ],
  calls: [
    { space: "workforce-cost", airlock: "planning", day: "2026-12-05", calls: 1234, people: 7 },
    { space: "workforce-cost", airlock: "planning", day: "2026-12-04", calls: 9, people: 2 },
  ],
  moves: [
    {
      version: "v3",
      lacks: [
        {
          tool: "headcount",
          borrowers: [{ space: "workforce-cost", airlock: "planning" }],
        },
      ],
      changed: [
        {
          tool: "contracts",
          borrowers: [{ space: "hr-acme", airlock: "hr-contracts" }],
        },
      ],
    },
  ],
};

const planning = { space: "workforce-cost", airlock: "planning" };

const event = (over: Partial<LendingEvent>): LendingEvent => ({
  id: 1,
  at: "2026-12-05T10:00:00.000Z",
  actor: "dev@example.org",
  event: "lent",
  space: "hr",
  airlock: "lender",
  version: "v2",
  borrower: planning,
  tools: ["headcount"],
  tools_before: null,
  version_before: null,
  borrowing_version: null,
  models: null,
  why: null,
  unseen: false,
  ...over,
});

const render = (o: LendingOverview, events: LendingEvent[] = [], hasMore = false) =>
  renderToStaticMarkup(
    createElement(LendingSection, {
      overview: o,
      events,
      hasMore,
      loadingMore: false,
      onMore: () => {},
    }),
  );

describe("LendingSection", () => {
  it("givenALending_whenRendered_thenEachBorrowerItsToolsItsVersionsAndTheirModels", () => {
    // Act
    const html = render(overview);

    // Assert
    expect(html).toContain("workforce-cost/planning");
    expect(html).toContain("headcount");
    expect(html).toContain("granite (ollama)");
    expect(html).toContain("no model");
    expect(html.match(/lends nothing now/g)).toHaveLength(1);
    expect(html).toMatch(/hr-acme\/hr-contracts<span[^>]*> \(lends nothing now\)/);
  });

  it("givenCalls_whenRendered_thenCallsAndPeoplePerBorrowerPerDayAsNumbers", () => {
    // Act
    const html = render(overview);

    // Assert
    expect(html).toContain("<td");
    expect(html).toMatch(/2026-12-05<\/td><td[^>]*>1,234<\/td><td[^>]*>7<\/td>/);
    expect(html).toMatch(/2026-12-04<\/td><td[^>]*>9<\/td><td[^>]*>2<\/td>/);
    expect(html).toContain("No call in the last 30 days.");
  });

  it("givenMoves_whenRendered_thenForEachVersionWhatItLacksOrChangesAndWhoBorrows", () => {
    // Act
    const html = render(overview);

    // Assert
    expect(html).toContain("v3");
    expect(html).toContain("headcount: borrowed by workforce-cost/planning");
    expect(html).toContain("contracts: borrowed by hr-acme/hr-contracts");
  });

  it("givenTheRecord_whenRendered_thenEachEventInWordsAndUnseenRowsMarked", () => {
    // Arrange
    const events = [
      event({ id: 9, event: "lent", unseen: true }),
      event({
        id: 8,
        event: "tools_changed",
        tools: ["headcount", "payroll"],
        tools_before: ["headcount"],
      }),
      event({ id: 7, event: "version_moved", version: "v3", version_before: "v2", borrower: null }),
      event({ id: 6, event: "withdrawn", why: "removed" }),
      event({ id: 5, event: "withdrawn", why: "version" }),
      event({ id: 4, event: "withdrawn", why: "deleted" }),
      event({
        id: 3,
        event: "borrower_version",
        borrowing_version: "v1",
        tools: null,
        models: [
          { id: "a", provider: "ollama", model: "granite" },
          { id: "b", provider: "openai", model: "gpt" },
        ],
      }),
      event({
        id: 2,
        event: "borrower_version",
        borrowing_version: "v2",
        tools: null,
        models: [],
      }),
    ];

    // Act
    const html = render(overview, events);

    // Assert
    expect(html).toContain("Lent headcount to workforce-cost/planning by dev@example.org");
    expect(html).toContain("from headcount to headcount, payroll");
    expect(html).toContain("Moved the lending from version v2 to version v3");
    expect(html).toContain("taken out of the lending");
    expect(html).toContain("the lending version stopped lending");
    expect(html).toContain("the airlock is gone");
    expect(html).toContain(
      "workforce-cost/planning/v1 answers with granite (ollama), gpt (openai)",
    );
    expect(html).toContain("workforce-cost/planning/v2 answers with no model");
    expect(html.match(/>New</g)).toHaveLength(1);
  });

  it.each<[string, boolean | null]>([
    ["Seen", false],
    ["ForAnAdmin", null],
  ])("given%sRows_whenRendered_thenNothingIsMarkedNew", (_, unseen) => {
    // Act
    const html = render(overview, [event({ unseen })]);

    // Assert
    expect(html).not.toContain(">New<");
  });

  it("givenNoActor_whenRendered_thenNoByPartAtAll", () => {
    // Arrange
    const row = event({
      event: "borrower_version",
      actor: null,
      borrowing_version: "v1",
      tools: null,
      models: [],
    });

    // Act
    const html = render(overview, [row]);

    // Assert
    expect(html).toContain("workforce-cost/planning/v1 answers with no model");
    expect(html).not.toContain("answers with no model by");
    expect(html).not.toContain("null");
    expect(html).not.toContain("unknown");
  });

  it.each<[string, boolean, string]>([
    ["More", true, "Show older"],
    ["TheLastPage", false, ""],
  ])("givenThe%s_whenRendered_thenShowOlderOnlyWhenAPageMayFollow", (_, hasMore, text) => {
    // Act
    const html = render(overview, [event({})], hasMore);

    // Assert
    expect(html.includes("Show older")).toBe(text !== "");
  });

  it("givenAnAirlockThatNeverLent_whenRendered_thenNoSection", () => {
    // Act
    const html = render({ lending: null, borrowers: [], calls: [], moves: [] });

    // Assert
    expect(html).toBe("");
  });
});
