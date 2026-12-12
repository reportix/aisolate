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
        {
          version: "v1",
          models: [{ id: "m1", provider: "ollama", model: "granite" }],
          connectors: [
            { space: "records", airlock: "archive" },
            { space: "records", airlock: "minutes" },
          ],
        },
        { version: "v2", models: [], connectors: [] },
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
  connectors: null,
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
    // Arrange: the moves table names the same airlock and tool, so only the borrower blocks are read
    const html = render(overview);
    const blocks = html.split("<h3").filter((b) => b.includes("Versions of"));

    // Act
    const [planningBlock, contractsBlock] = blocks;

    // Assert
    expect(blocks).toHaveLength(2);
    expect(planningBlock).toContain("workforce-cost/planning");
    expect(planningBlock).toContain("Tools: headcount");
    expect(planningBlock).toMatch(/>v1<\/td><td[^>]*>granite \(ollama\)</);
    expect(planningBlock).toMatch(/>v2<\/td><td[^>]*>no model</);
    expect(planningBlock).not.toContain("lends nothing now");
    expect(planningBlock).toContain(">Connectors<");
    expect(contractsBlock).toContain("hr-acme/hr-contracts");
    expect(contractsBlock).toContain("(lends nothing now)");
  });

  it("given_a_borrowing_version_with_connectors_when_shown_then_named", () => {
    // Arrange / Act
    const html = render(overview);
    const [planningBlock] = html.split("<h3").filter((b) => b.includes("Versions of"));

    // Assert: v1's two connectors, v2's none, muted
    expect(planningBlock).toMatch(/>v1<\/td>[\s\S]*>records\/archive, records\/minutes<\/td>/);
    expect(planningBlock).toMatch(/>v2<\/td>(?:(?!<\/tr>)[\s\S])*<p[^>]*>none<\/p>/);
  });

  it.each([
    [
      "one",
      [{ space: "records", airlock: "archive" }],
      ", and borrows from the connector records/archive",
    ],
    [
      "two",
      [
        { space: "records", airlock: "archive" },
        { space: "records", airlock: "minutes" },
      ],
      ", and borrows from the connectors records/archive and records/minutes",
    ],
  ])(
    "given_a_borrower_version_row_with_%s_connectors_when_shown_then_its_sentence",
    (_, connectors, tail) => {
      // Arrange
      const events = [
        event({
          event: "borrower_version",
          actor: null,
          borrowing_version: "v1",
          tools: null,
          models: [],
          connectors,
        }),
      ];

      // Act
      const html = render(overview, events);

      // Assert
      expect(html).toContain(`workforce-cost/planning/v1 answers with no model${tail}`);
    },
  );

  it("given_a_borrower_version_row_with_an_actor_and_connectors_when_shown_then_the_actor_leads", () => {
    // Arrange
    const events = [
      event({
        event: "borrower_version",
        actor: "ana@example.com",
        borrowing_version: "v1",
        tools: null,
        models: [{ id: "m1", provider: "ollama", model: "granite" }],
        connectors: [{ space: "records", airlock: "archive" }],
      }),
    ];

    // Act
    const html = render(overview, events);

    // Assert
    expect(html).toContain(
      "ana@example.com saved workforce-cost/planning/v1, which answers with granite (ollama), and borrows from the connector records/archive",
    );
  });

  it("given_a_borrower_version_row_without_connectors_when_shown_then_no_such_ending", () => {
    // Arrange
    const events = [
      event({
        event: "borrower_version",
        borrowing_version: "v1",
        tools: null,
        models: [],
        connectors: [],
      }),
    ];

    // Act
    const html = render(overview, events);

    // Assert
    expect(html).not.toContain("borrows from");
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

    // Assert: v3 lacks headcount (first column) and lists contracts differently (second)
    expect(html).toMatch(
      /<td[^>]*>v3<\/td><td[^>]*><div>headcount: borrowed by workforce-cost\/planning<\/div><\/td><td[^>]*><div>contracts: borrowed by hr-acme\/hr-contracts<\/div><\/td>/,
    );
  });

  it("givenNoLending_whenRendered_thenNoMovesAreOffered", () => {
    // Act
    const html = render({ ...overview, lending: null }, [event({})]);

    // Assert
    expect(html).not.toContain("If the lending moved");
  });

  it.each<[string, LendingEvent["why"], string]>([
    [
      "Removed",
      "removed",
      "Withdrew headcount from workforce-cost/planning by dev@example.org: taken out of the lending",
    ],
    [
      "AVersionThatStopped",
      "version",
      "Withdrew headcount from workforce-cost/planning by aisolate: the lending version stopped lending",
    ],
    [
      "ADeletedAirlock",
      "deleted",
      "Withdrew headcount from workforce-cost/planning by aisolate: this airlock was deleted",
    ],
  ])("givenWithdrawn%s_whenRendered_thenTheActorComesBeforeTheReason", (_, why, sentence) => {
    // Arrange
    const actor = why === "removed" ? "dev@example.org" : "aisolate";

    // Act
    const html = render(overview, [event({ event: "withdrawn", why, actor })]);

    // Assert
    expect(html).toContain(`>${sentence}<`);
  });

  it("givenAnAirlockThatOnceLent_whenRendered_thenTheSectionShowsItsRecord", () => {
    // Act
    const html = render({ lending: null, borrowers: [], calls: [], moves: [] }, [
      event({ event: "withdrawn", why: "removed" }),
    ]);

    // Assert
    expect(html).toContain("Lending");
    expect(html).toContain("Withdrew headcount from workforce-cost/planning");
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
    expect(html).toContain(
      "Changed what it lends to workforce-cost/planning from headcount to headcount, payroll by dev@example.org",
    );
    expect(html).toContain("Moved the lending from version v2 to version v3 by dev@example.org");
    expect(html).toContain(
      "dev@example.org saved workforce-cost/planning/v1, which answers with granite (ollama), gpt (openai)",
    );
    expect(html).toContain(
      "dev@example.org saved workforce-cost/planning/v2, which answers with no model",
    );
    expect(html.match(/>New</g)).toHaveLength(1);
  });

  it("givenABorrowerVersionRowWithAnActor_whenRendered_thenTheActorComesFirst", () => {
    // Arrange
    const row = event({
      event: "borrower_version",
      actor: "dev@example.org",
      borrowing_version: "v1",
      tools: null,
      models: [{ id: "a", provider: "ollama", model: "granite" }],
    });

    // Act
    const html = render(overview, [row]);

    // Assert: who saved it leads, the models close the sentence
    expect(html).toContain(
      "dev@example.org saved workforce-cost/planning/v1, which answers with granite (ollama)",
    );
    expect(html).not.toContain("by dev@example.org");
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

  it("givenNoVersionBefore_whenMoved_thenNoFromPart", () => {
    // Act
    const html = render(overview, [
      event({ event: "version_moved", borrower: null, version_before: null, actor: null }),
    ]);

    // Assert
    expect(html).toContain(">Moved the lending to version v2<");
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
