import { createElement, type ComponentProps, type ReactElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { sealedDetail, summary } from "@/lib/__tests__/audit.fixture";
import { testConfig } from "@/lib/__tests__/config.fixture";
import { approved, requested } from "@/lib/__tests__/openings.fixture";
import type { AuditSummary } from "@/lib/audit";
import { runtime } from "@/lib/env";
import type { Opening, OpeningEventBody, OpeningRecordEntry, OpeningsChain } from "@/lib/openings";
import { AuditTable } from "../AuditTable";
import { OpeningRequestForm, requestFromAddress } from "../OpeningForm";
import { ExportItems, ExportMenu } from "../ExportMenu";
import { LinesView, OpeningLines, exportLines, readLines } from "../OpeningLines";
import { OpeningRecord } from "../OpeningRecord";
import { OpeningTable } from "../OpeningTable";
import { OpeningStep, OpeningView } from "../OpeningView";

// A static render keeps no handlers: each button's props hold the click it would run. The real
// button still renders, so every test here sees the markup as it is.
const buttons = vi.hoisted(() => [] as ComponentProps<"button">[]);
vi.mock("@aisolate/ui", async (importOriginal) => {
  const real = await importOriginal<typeof import("@aisolate/ui")>();
  return {
    ...real,
    Button: (props: Parameters<typeof real.Button>[0]) => {
      buttons.push(props);
      return real.Button(props);
    },
  };
});

beforeEach(() => {
  buttons.length = 0;
});

const noop = () => undefined;

// The markup escapes an apostrophe; a sentence is compared as the reader reads it.
const read = (html: string) => html.replaceAll("&#x27;", "'");

/** Each button's words and whether it is disabled, in the order shown. */
const shown = (html: string) =>
  [...html.matchAll(/<button([^>]*)>([^<]+)<\/button>/g)].map(([, attrs, label]) => ({
    label,
    disabled: attrs.includes('disabled=""'),
  }));
const labels = (html: string) => shown(html).map((b) => b.label);

/** Clicks the button with these words, as the browser would. */
const click = (label: string) => buttons.find((b) => b.children === label)?.onClick?.({} as never);

describe("the openings list names who it concerns, the period and the state", () => {
  const table = (openings: Opening[]) =>
    renderToStaticMarkup(
      createElement(OpeningTable, { openings, empty: "No opening has been requested yet." }),
    );
  const cells = (html: string) =>
    [...html.matchAll(/<td[^>]*>(.*?)<\/td>/g)].map(([, cell]) => cell.replace(/<[^>]+>/g, ""));

  it("givenARequest_whenListed_thenItsIdLinksToItBesideWhoThePeriodTheScopeTheRequesterAndTheState", () => {
    // Arrange / Act
    const html = table([requested]);

    // Assert
    expect(html).toContain('href="/openings/12"');
    expect(cells(html)).toEqual([
      "12",
      "elena@example.com",
      "2026-10-01 to 2026-10-31",
      "Every space",
      "auditor@example.com",
      "Requested",
      "2026-11-02 09:00",
    ]);
  });

  it("givenAnOpeningOfAMachineClient_whenListed_thenItReadsClientAcmeChat", () => {
    // Arrange: a client that has no user
    const ofClient = { ...approved, user: null };

    // Act
    const html = table([ofClient]);

    // Assert
    expect(cells(html)[1]).toBe("client acme-chat");
    expect(cells(html)[5]).toBe("Approved");
    expect(html).not.toMatch(/null|undefined/);
  });

  it.each<[string, Partial<Opening>, string]>([
    ["OneSpace", { space: "acme" }, "acme"],
    ["OneAirlock", { space: "acme", airlock: "hr" }, "acme/hr"],
  ])("givenAnOpeningOf_%s_whenListed_thenItsScope", (_, scope, said) => {
    // Arrange / Act
    const html = table([{ ...requested, ...scope }]);

    // Assert
    expect(cells(html)[3]).toBe(said);
  });

  it("givenNoOpening_whenListed_thenTheHeadsStayOverOneQuietRow", () => {
    // Arrange / Act
    const html = table([]);

    // Assert
    expect(html).toContain("Requester");
    expect(html).toContain("No opening has been requested yet.");
  });
});

const view = (opening: Opening, approver: boolean, over: Partial<ViewProps> = {}) =>
  renderToStaticMarkup(
    createElement(OpeningView, {
      opening,
      approver,
      busy: false,
      noteErrors: [],
      onApprove: noop,
      onDeny: noop,
      onWithdraw: noop,
      onClose: noop,
      onBegin: noop,
      ...over,
    }),
  );
type ViewProps = ComponentProps<typeof OpeningView>;

const step = (s: StepProps["step"], note: string, over: Partial<StepProps> = {}) =>
  renderToStaticMarkup(
    createElement(OpeningStep, {
      step: s,
      opening: requested,
      note,
      onNote: noop,
      busy: false,
      noteErrors: [],
      onConfirm: noop,
      onCancel: noop,
      ...over,
    }),
  );
type StepProps = ComponentProps<typeof OpeningStep>;

describe("an approver sees Approve and Deny on another person's request and not on their own", () => {
  it("givenAnotherPersonsRequest_whenAnApproverReadsIt_thenApproveAndDeny", () => {
    // Arrange / Act
    const html = view(requested, true);

    // Assert
    expect(labels(html)).toEqual(["Approve", "Deny"]);
  });

  it("givenTheirOwnRequest_whenAnApproverReadsIt_thenNeitherButWithdraw", () => {
    // Arrange: an approver who is an auditor too asked for it
    const theirs = { ...requested, mine: true };

    // Act
    const html = view(theirs, true);

    // Assert
    expect(labels(html)).toEqual(["Withdraw"]);
  });

  it("givenAnotherPersonsRequest_whenAReaderWhoDecidesNothingReadsIt_thenNoStep", () => {
    // Arrange / Act: the admin, or an auditor who did not ask for it
    const html = view(requested, false);

    // Assert
    expect(labels(html)).toEqual([]);
  });

  it.each<[string, "Approve" | "Deny"]>([
    ["Approve", "Approve"],
    ["Deny", "Deny"],
  ])("givenAnApprover_whenClicking%s_thenItAsksForTheNoteFirst", (_, label) => {
    // Arrange
    const onApprove = vi.fn();
    const onDeny = vi.fn();
    view(requested, true, { onApprove, onDeny });

    // Act
    click(label);

    // Assert
    expect(onApprove).not.toHaveBeenCalled();
    expect(onDeny).not.toHaveBeenCalled();
  });
});

describe("deny is refused without a note", () => {
  it.each<[string, string, boolean]>([
    ["NoNote", "", true],
    // The backend reads a blank note as none.
    ["ABlankNote", " \n\t", true],
    ["ANoteTooLong", "a".repeat(2001), true],
    ["ANote", "A week is enough for the inquiry.", false],
  ])("givenADenialWith%s_whenShown_thenDenyIsDisabledUntilOneIsWritten", (_, note, disabled) => {
    // Arrange / Act
    const html = step("deny", note);

    // Assert
    expect(shown(html)).toEqual([
      { label: "Deny", disabled },
      { label: "Cancel", disabled: false },
    ]);
    expect(html).toContain("Why you deny it");
    expect(html).not.toContain("(optional)");
  });

  it("givenADenialWithANote_whenConfirmed_thenTheStepIsTaken", () => {
    // Arrange
    const onConfirm = vi.fn();
    step("deny", "A week is enough for the inquiry.", { onConfirm });

    // Act
    click("Deny");

    // Assert
    expect(onConfirm).toHaveBeenCalledOnce();
  });

  it("givenAnApprovalWithoutANote_whenShown_thenApproveIsEnabledForItsNoteIsOptional", () => {
    // Arrange / Act
    const html = step("approve", "");

    // Assert
    expect(shown(html)).toEqual([
      { label: "Approve", disabled: false },
      { label: "Cancel", disabled: false },
    ]);
    expect(html).toContain("(optional)");
  });

  it.each<[string, "Approve" | "Deny"]>([
    ["Approve", "Approve"],
    ["Deny", "Deny"],
  ])(
    "givenANoteTheBackendRefused_whenTheStep%sBegins_thenThePageDropsTheRefusalFirst",
    (_, label) => {
      // Arrange: a denial's note was refused, and its panel cancelled
      const onBegin = vi.fn();
      view(requested, true, {
        noteErrors: ["note: holds U+0000, a character AIsolate does not take: remove it"],
        onBegin,
      });

      // Act
      click(label);

      // Assert: the next note starts without what was said of the last one
      expect(onBegin).toHaveBeenCalledOnce();
    },
  );

  it("givenANoteTheBackendRefused_whenShown_thenWhyUnderIt", () => {
    // Arrange / Act
    const html = step("deny", "A week.\u0000", {
      noteErrors: ["note: holds U+0000, a character AIsolate does not take: remove it"],
    });

    // Assert
    expect(html).toMatch(/id="field-note-error"[\s\S]*holds U\+0000/);
  });
});

describe("the requester sees Withdraw on a request and Close on an approved opening", () => {
  it.each<[string, Opening, "Withdraw" | "Close"]>([
    ["Request", { ...requested, mine: true }, "Withdraw"],
    // Reading its lines is no step of this view.
    ["ApprovedOpening", approved, "Close"],
  ])("givenTheirOwn%s_whenItsStepIsClicked_thenItAsksFirstAndTakesNothingYet", (_, o, label) => {
    // Arrange
    const onWithdraw = vi.fn();
    const onClose = vi.fn();
    const html = view(o, false, { onWithdraw, onClose });

    // Act
    click(label);

    // Assert
    expect(labels(html)).toEqual([label]);
    expect(onWithdraw).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
  });

  it.each<[StepProps["step"], Opening, string, string]>([
    ["withdraw", { ...requested, mine: true }, "Withdraw request 12?", "Withdraw"],
    ["close", approved, "Close opening 12?", "Close"],
  ])("givenThe_%s_confirmation_whenConfirmed_thenTheStepIsTaken", (s, opening, title, label) => {
    // Arrange
    const onConfirm = vi.fn();
    const html = step(s, "", { opening, onConfirm });

    // Act
    click(label);

    // Assert: a question, what follows, the step and Cancel; no note
    expect(html).toContain(`aria-label="${title}"`);
    expect(html).toContain("It stays on the record.");
    expect(labels(html)).toEqual([label, "Cancel"]);
    expect(html).not.toContain("<textarea");
    expect(onConfirm).toHaveBeenCalledOnce();
  });
});

describe("an opening shows its request and its decision", () => {
  const row = (html: string, label: string) =>
    html
      .match(new RegExp(`<dt[^>]*>${label}</dt><dd[^>]*>(.*?)</dd>`))?.[1]
      .replace(/<[^>]+>/g, "");

  it("givenAnApprovedOpening_whenShown_thenWhoItConcernsItsSubjectItsRequesterAndUntilWhenItIsOpen", () => {
    // Arrange / Act
    const html = read(view(approved, false));

    // Assert
    expect(row(html, "Concerns")).toBe("elena@example.com");
    expect(row(html, "Key id")).toContain("pk_00000000000000a1");
    expect(row(html, "Subject")).toContain("5b7e2c1a-9d3f-4e8b-a6c0-1f2d3e4a5b6c");
    expect(row(html, "Subject")).toContain(
      "The identity provider's id of this person. A key service that asks for a grant per opening names it.",
    );
    expect(row(html, "Period")).toBe("2026-10-01 to 2026-10-31");
    expect(row(html, "Scope")).toBe("Every space");
    expect(row(html, "Reason")).toContain("The October inquiry into the salary answers.");
    expect(row(html, "Requester")).toBe("auditor@example.com, as auditor");
    expect(row(html, "Requested")).toBe("2026-11-02 09:00:00 UTC");
    expect(row(html, "State")).toContain("Approved");
    expect(row(html, "Decided by")).toBe("approver@example.com");
    expect(row(html, "Decided")).toBe("2026-11-02 10:00:00 UTC");
    expect(row(html, "Open until")).toBe("2026-11-02 18:00:00 UTC");
  });

  it("givenAClosedOpening_whenShown_thenOpenUntilItsClose", () => {
    // Arrange: closed two hours before it would have expired
    const closed: Opening = { ...approved, state: "closed", ended_at: "2026-11-02T16:00:00Z" };

    // Act
    const html = view(closed, false);

    // Assert
    expect(row(html, "Open until")).toBe("2026-11-02 16:00:00 UTC");
  });

  it("givenARequestOfAKeyTheDirectoryDoesNotHold_whenShown_thenNoDecisionYetAndNoSubject", () => {
    // Arrange
    const unknown: Opening = { ...requested, subject: null, space: "acme", airlock: "hr" };

    // Act
    const html = view(unknown, true);

    // Assert
    expect(row(html, "Subject")).toContain("not in the key directory");
    expect(row(html, "Scope")).toBe("Airlock acme/hr");
    expect(row(html, "Decided by")).toBe("not yet");
    expect(row(html, "Note")).toBe("none");
    expect(row(html, "Open until")).toBe("not open yet");
    expect(html).not.toMatch(/null|undefined/);
  });
});

const LINE: AuditSummary = {
  ...summary,
  id: 1043,
  ts: sealedDetail.event.ts,
  text: "sealed",
  key_id: "pk_00000000000000a1",
  opened: { status: "opened", question: "What is my gross salary?" },
};
const UNOPENED: AuditSummary = { ...LINE, id: 1044, opened: { status: "unreadable" } };

const WAITING = "Waiting for the key service: nothing is shown until it opens this person's key.";

describe("an approved opening lists its lines with their questions for its requester", () => {
  const lines = (opening: Opening, approver: boolean) =>
    read(renderToStaticMarkup(createElement(OpeningLines, { opening, approver })));

  it("givenItsRequester_whenTheOpeningIsShown_thenItsLinesSectionAndExportAsForThemAll", () => {
    // Arrange / Act
    const html = lines(approved, false);

    // Assert
    expect(html).toContain(">Lines</h2>");
    expect(html).toMatch(/<button[^>]*aria-haspopup="menu"[^>]*>Export as</);
  });

  it("givenItsLines_whenListed_thenEachWithItsQuestionAndItsPageWithinTheOpening", () => {
    // Arrange / Act
    const html = renderToStaticMarkup(
      createElement(AuditTable, { events: [LINE, UNOPENED], opening: 12 }),
    );

    // Assert
    expect(html).toContain(">Question</th>");
    expect(html).toContain(">What is my gross salary?</td>");
    expect(html).toContain('href="/audit/1043?opening=12"');
    expect(html).toContain('href="/audit/1044?opening=12"');
    expect(html).toContain("cannot be opened");
    expect(html).toContain(">Tokens</th>");
  });

  it.each<[string, Opening, boolean]>([
    ["AnApprover", { ...approved, mine: false }, true],
    ["AnotherAuditor", { ...approved, mine: false }, false],
    ["ItsRequesterBeforeTheApproval", { ...requested, mine: true }, false],
    ["ItsRequesterOnceClosed", { ...approved, state: "closed" }, false],
    ["ItsRequesterOnceExpired", { ...approved, state: "expired" }, false],
  ])("given%s_whenTheOpeningIsShown_thenNoLines", (_, opening, approver) => {
    // Arrange / Act
    const html = lines(opening, approver);

    // Assert: nothing, so nothing that would ask for them is mounted
    expect(html).toBe("");
  });
});

describe("the lines' export says what the PDF and the XBRL report leave out", () => {
  it("givenTheLinesView_whenItsExportMenuIsMade_thenPdfAndXbrlEachSayNoGatewayLines", () => {
    // Arrange / Act: the view's own element tree, whose menu items show only once it is open
    const view = LinesView({
      opening: approved,
      lines: { items: [LINE], next: null },
      problem: null,
      more: false,
      onMore: async () => undefined,
      exporting: false,
      onExport: noop,
    }) as ReactElement<{ children: ReactElement<{ action: ReactElement<{ hints?: object }> }>[] }>;
    const menu = view.props.children[0].props.action;

    // Assert
    expect(menu.type).toBe(ExportMenu);
    expect(menu.props.hints).toEqual({ pdf: "no gateway lines", xbrl: "no gateway lines" });
  });

  it("givenHints_whenTheItemsAreShown_thenEachBesideItsFormatAndNoneBesideJson", () => {
    // Arrange / Act
    const html = renderToStaticMarkup(
      createElement(ExportItems, {
        formats: undefined,
        hints: { pdf: "no gateway lines", xbrl: "no gateway lines" },
        onPick: noop,
      }),
    );

    // Assert
    expect(html.match(/no gateway lines/g)).toHaveLength(2);
    expect(html).toMatch(/PDF<span[^>]*>no gateway lines<\/span>/);
    expect(html).toMatch(/XBRL<span[^>]*>no gateway lines<\/span>/);
    expect(html).toMatch(/JSON<\/span><\/button>/);
  });
});

describe("a refused read of the lines shows its sentence in place of their text", () => {
  const linesView = (problem: string | null) =>
    read(
      renderToStaticMarkup(
        createElement(LinesView, {
          opening: approved,
          lines: { items: [LINE], next: "c2" },
          problem,
          more: false,
          onMore: async () => undefined,
          exporting: false,
          onExport: noop,
        }),
      ),
    );

  it("givenTheLinesRead_whenNothingIsRefused_thenTheirQuestionsAndLoadMore", () => {
    // Arrange / Act
    const html = linesView(null);

    // Assert
    expect(html).toContain(">What is my gross salary?</td>");
    expect(labels(html)).toEqual(["Load more"]);
  });

  it.each<[string, string]>([
    ["AClosedOpening", "the opening is closed"],
    ["TheKeyServicesWait", WAITING],
  ])(
    "givenTheLinesReadBeforeARefusal_%s_whenShown_thenItsSentenceAndNoneOfTheirText",
    (_, said) => {
      // Arrange / Act: the list a page read before Load more or an export was refused
      const html = linesView(said);

      // Assert
      expect(html).toContain(said);
      expect(html).not.toContain("What is my gross salary?");
      expect(html).not.toContain(">Lines</h2>");
      expect(labels(html)).toEqual([]);
    },
  );
});

describe("a refused read of the lines says the key service's wait as the event page does", () => {
  const problem = (status: number, detail: string) =>
    new Response(JSON.stringify({ status, detail }), {
      status,
      headers: { "Content-Type": "application/problem+json" },
    });

  beforeEach(() => runtime.set(testConfig({ backendUrl: "http://backend.test" })));
  afterEach(() => {
    vi.unstubAllGlobals();
    runtime.set(undefined);
  });

  it.each<[string, () => Promise<unknown>]>([
    ["TheList", () => readLines(approved)("token", null)],
    ["TheExport", () => exportLines("token", approved, "pdf")],
  ])(
    "givenTheKeyServiceCannotServe_whenReading%s_thenTheEventPagesSentence",
    async (_, reading) => {
      // Arrange
      vi.stubGlobal(
        "fetch",
        vi.fn(async () => problem(503, "waiting for the key service")),
      );

      // Act
      const read = reading();

      // Assert
      await expect(read).rejects.toMatchObject({ status: 503, message: WAITING });
    },
  );

  it("givenTheOpeningEnded_whenReadingTheList_thenTheBackendsSentence", async () => {
    // Arrange
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => problem(409, "the opening is closed")),
    );

    // Act
    const read = readLines(approved)("token", null);

    // Assert
    await expect(read).rejects.toMatchObject({ status: 409, message: "the opening is closed" });
  });

  it("givenTheLines_whenReadingTheList_thenAPageOfThemAndWhereTheNextStarts", async () => {
    // Arrange
    const fetch = vi.fn(async () => Response.json({ events: [LINE], next_cursor: "c2" }));
    vi.stubGlobal("fetch", fetch);

    // Act
    const page = await readLines(approved)("token", "c1");

    // Assert
    expect(page).toEqual({ items: [LINE], next: "c2" });
    expect(String(fetch.mock.calls[0])).toContain("opening=12");
  });
});

const AT = "2026-11-02T09:00:00.000000Z";
const body = (
  event: OpeningEventBody | Record<string, unknown>,
  id: number,
): OpeningRecordEntry => ({
  id,
  at: AT,
  prev_hash: "0".repeat(64),
  hash: "a".repeat(64),
  event,
});
const ASKED = body(
  {
    at: AT,
    event: "requested",
    opening: 12,
    actor: "auditor@example.com",
    role: "auditor",
    key_id: "pk_00000000000000a1",
    user: "elena@example.com",
    client: "acme-chat",
    from: "2026-10-01",
    to: "2026-10-31",
    space: null,
    airlock: null,
    reason: "The October inquiry into the salary answers.",
  },
  1,
);
const AGREED = body(
  { at: AT, event: "approved", opening: 12, actor: "approver@example.com", note: null },
  2,
);
const READ = body(
  {
    at: AT,
    event: "read",
    opening: 12,
    actor: "auditor@example.com",
    lines: 3,
    first_id: 1040,
    last_id: 1043,
  },
  3,
);
const CHAIN: OpeningsChain = {
  status: "ok",
  events: 3,
  first_id: 1,
  last_id: 3,
  head: "a".repeat(64),
  broken: null,
};

describe("the record lists its events as sentences, newest first, with the chain's state", () => {
  const record = (props: ComponentProps<typeof OpeningRecord>) =>
    read(renderToStaticMarkup(createElement(OpeningRecord, props)));

  it("givenEventsInAnyOrder_whenListed_thenNewestFirstEachAsItsSentence", () => {
    // Arrange / Act
    const html = record({ events: [AGREED, ASKED, READ], chain: CHAIN });

    // Assert
    expect(html).toMatch(
      /Read by auditor@example.com: 3 lines, 1040 to 1043\.[\s\S]*Approved by approver@example.com\.[\s\S]*Requested by auditor@example.com as auditor: the lines of elena@example.com/,
    );
    expect(html).toContain("2026-11-02 09:00:00");
  });

  it("givenAnIntactChain_whenListed_thenItsLineUnderTheTitle", () => {
    // Arrange / Act
    const html = record({ events: [READ, AGREED, ASKED], chain: CHAIN });

    // Assert
    expect(html).toMatch(/>Record<\/h2>[\s\S]*Intact: 3 events, 1 to 3[\s\S]*<table/);
  });

  it("givenABrokenChain_whenListed_thenWhereItBreaks", () => {
    // Arrange: the approval's row was changed after it was written
    const broken: OpeningsChain = {
      ...CHAIN,
      status: "broken",
      broken: { id: 2, reason: "altered" },
    };

    // Act
    const html = record({ events: [READ, AGREED, ASKED], chain: broken });

    // Assert
    expect(html).toMatch(
      />Record<\/h2>[\s\S]*Broken at event 2: its content no longer gives its hash[\s\S]*<table/,
    );
  });

  it.each<["checking" | "failed", string]>([
    ["checking", "Checking the chain…"],
    ["failed", "Not checked: the chain could not be read."],
  ])("givenAChainThatIs_%s_whenListed_thenSaidSo", (chain, said) => {
    // Arrange / Act
    const html = record({ events: [ASKED], chain });

    // Assert
    expect(html).toContain(said);
    expect(html).not.toContain("Intact");
  });

  it("givenARowThatIsNoKnownEvent_whenListed_thenItSaysSoAmongTheOthers", () => {
    // Arrange: a row whose body was replaced, which verify names
    const odd = body({ at: AT, event: "reopened", opening: 12, actor: null }, 4);

    // Act
    const html = record({ events: [odd, READ], chain: CHAIN });

    // Assert
    expect(html).toMatch(/Not a known event: reopened\.[\s\S]*Read by/);
    expect(html).not.toContain("undefined");
  });

  it("givenTheWholeRecord_whenListed_thenEachEventLinksToItsOpening", () => {
    // Arrange / Act
    const html = record({ events: [ASKED], chain: CHAIN });

    // Assert
    expect(html).toContain('href="/openings/12"');
  });

  it("givenOneOpeningsRecord_whenListed_thenNoChainAndNoLinkToItself", () => {
    // Arrange / Act
    const html = record({ events: [READ, ASKED] });

    // Assert
    expect(html).toContain("Every step of this opening, newest first.");
    expect(html).not.toContain("href=");
    expect(html).not.toContain("Intact");
  });

  it("givenNoEvent_whenListed_thenOneQuietRow", () => {
    // Arrange / Act
    const html = record({
      events: [],
      chain: { ...CHAIN, events: 0, first_id: null, last_id: null },
    });

    // Assert
    expect(html).toContain("Intact: no events yet");
    expect(html).toContain("The record holds no event yet.");
  });
});

const form = (over: Partial<ComponentProps<typeof OpeningRequestForm>> = {}) =>
  read(
    renderToStaticMarkup(
      createElement(OpeningRequestForm, {
        initial: requestFromAddress(""),
        spaces: null,
        errors: [],
        busy: false,
        onSubmit: noop,
        onCancel: noop,
        ...over,
      }),
    ),
  );
const valueOf = (html: string, id: string) =>
  html.match(new RegExp(`<input[^>]*id="${id}"[^>]*value="([^"]*)"`))?.[1] ??
  html.match(new RegExp(`<input[^>]*value="([^"]*)"[^>]*id="${id}"`))?.[1];
/** The scope's choices by their words, and whether each is the one chosen. */
const choices = (html: string) =>
  [...html.matchAll(/<input([^>]*type="radio"[^>]*)\/>([^<]+)/g)].map(([, attrs, label]) => [
    label,
    attrs.includes('checked=""'),
  ]);

describe("the request form starts from the line it came from", () => {
  it("givenTheAddressOfALine_whenTheFormStarts_thenItsKeyIdItsDayAndTheTwoScopeChoices", () => {
    // Arrange: the address an audit event's Request opening names
    const initial = requestFromAddress(
      "?key_id=pk_00000000000000a1&space=acme&airlock=hr&from=2026-10-18&to=2026-10-18",
    );

    // Act
    const html = form({ initial });

    // Assert: the line's own airlock first chosen, the narrowest the address names
    expect(valueOf(html, "field-key_id")).toBe("pk_00000000000000a1");
    expect(valueOf(html, "field-from")).toBe("2026-10-18");
    expect(valueOf(html, "field-to")).toBe("2026-10-18");
    expect(choices(html)).toEqual([
      ["Every space", false],
      ["Space acme", false],
      ["Airlock acme/hr", true],
    ]);
    expect(html).toMatch(/<textarea[^>]*id="field-reason"[^>]*><\/textarea>/);
    expect(html).toContain("0 / 2000");
    expect(labels(html)).toEqual(["Request opening", "Cancel"]);
  });

  it.each<[string, string, [string, boolean][]]>([
    ["NoScope", "?key_id=pk_00000000000000a1", [["Every space", true]]],
    [
      "ASpace",
      "?key_id=pk_00000000000000a1&space=acme",
      [
        ["Every space", false],
        ["Space acme", true],
      ],
    ],
    // An airlock is only with its space: the address names no scope the form can send.
    ["AnAirlockWithoutItsSpace", "?key_id=pk_00000000000000a1&airlock=hr", [["Every space", true]]],
  ])("givenAnAddressWith_%s_whenTheFormStarts_thenTheChoicesItNames", (_, address, offered) => {
    // Arrange
    const initial = requestFromAddress(address);

    // Act
    const html = form({ initial });

    // Assert
    expect(choices(html)).toEqual(offered);
  });

  it("givenAnAddressThatNamesNothing_whenTheFormStarts_thenEveryFieldEmpty", () => {
    // Arrange / Act
    const initial = requestFromAddress("");

    // Assert
    expect(initial).toEqual({ key_id: "", from: "", to: "", space: "", airlock: "", reason: "" });
  });

  it("givenAReasonOverTheLimit_whenShown_thenCountedAsANoteIsCounted", () => {
    // Arrange: two characters, four UTF-16 units, past the limit by one
    const initial = { ...requestFromAddress(""), reason: `${"a".repeat(1999)}𝔸𝔸` };

    // Act
    const html = form({ initial });

    // Assert
    expect(html).toContain("2001 / 2000");
  });
});

/** The address an audit event's Request opening names for a line of acme/hr. */
const LINE_ADDRESS =
  "?key_id=pk_00000000000000a1&space=acme&airlock=hr&from=2026-10-18&to=2026-10-18";

describe("a developer's request form offers their line's space and airlock, never every space", () => {
  it.each<[string, string, string[], [string, boolean][]]>([
    // The narrowest the line names is chosen, as on an auditor's form.
    [
      "ALineOfTheirSpace",
      LINE_ADDRESS,
      ["acme", "finance"],
      [
        ["Space acme", false],
        ["Airlock acme/hr", true],
      ],
    ],
    // An address typed by hand: another space's line names no scope they may ask for.
    [
      "ALineOfAnotherSpace",
      "?key_id=pk_00000000000000a1&space=other&airlock=hr",
      ["acme", "finance"],
      [
        ["Space acme", true],
        ["Space finance", false],
      ],
    ],
    [
      "NoLine",
      "",
      ["acme", "finance"],
      [
        ["Space acme", true],
        ["Space finance", false],
      ],
    ],
    // Taken off every space's list: the backend refuses whatever they send.
    ["NoSpaceOfTheirs", LINE_ADDRESS, [], []],
  ])(
    "givenAnAddressWith_%s_whenADevelopersFormStarts_thenTheirOwnScopesAlone",
    (_, address, spaces, offered) => {
      // Arrange
      const initial = requestFromAddress(address);

      // Act
      const html = form({ initial, spaces });

      // Assert
      expect(choices(html)).toEqual(offered);
    },
  );

  it("givenNoLineAndTwoSpaces_whenADevelopersFormStarts_thenEachChoiceHasAnIdOfItsOwn", () => {
    // Arrange / Act
    const html = form({ initial: requestFromAddress(""), spaces: ["acme", "finance"] });

    // Assert: the first answers a refused space, as the line's space does
    const ids = [...html.matchAll(/ id="([^"]+)"[^>]*type="radio"/g)].map(([, id]) => id);
    expect(ids).toEqual(["field-space", "field-space-finance"]);
  });
});

describe("an auditor's form still offers every space", () => {
  it.each<[string, string, [string, boolean][]]>([
    [
      "ALine",
      LINE_ADDRESS,
      [
        ["Every space", false],
        ["Space acme", false],
        ["Airlock acme/hr", true],
      ],
    ],
    ["NoLine", "", [["Every space", true]]],
  ])(
    "givenAnAddressWith_%s_whenAnAuditorsFormStarts_thenEverySpaceFirst",
    (_, address, offered) => {
      // Arrange
      const initial = requestFromAddress(address);

      // Act
      const html = form({ initial, spaces: null });

      // Assert
      expect(choices(html)).toEqual(offered);
    },
  );
});

describe("the request form shows the backend's problems under their fields", () => {
  it("givenTheBackendsProblems_whenShown_thenEachUnderItsField", () => {
    // Arrange
    const errors = [
      "key_id: pk_ and 16 hex digits, as a sealed line names the person's key",
      "space: a space's id: lowercase letters, digits and dashes",
      "to: a period holds at most 31 days, from and to both counted, not 62",
      "reason: at most 2000 characters, not 2001",
    ];

    // Act
    const html = form({ initial: requestFromAddress("?space=acme"), errors });

    // Assert
    const under = (id: string) => html.match(new RegExp(`id="${id}-error"[^>]*>(.*?)</div>`))?.[1];
    expect(under("field-key_id")).toContain(
      "pk_ and 16 hex digits, as a sealed line names the person's key",
    );
    expect(under("field-scope")).toContain("a space's id: lowercase letters, digits and dashes");
    expect(under("field-to")).toContain(
      "a period holds at most 31 days, from and to both counted, not 62",
    );
    expect(under("field-reason")).toContain("at most 2000 characters, not 2001");
    expect(under("field-from")).toBe("");
    expect(html.match(/<input[^>]*id="field-to"[^>]*>/)?.[0]).toContain('aria-invalid="true"');
  });
});
