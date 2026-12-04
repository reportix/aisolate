import { describe, expect, it } from "vitest";
import {
  concerns,
  eventLine,
  linesQuery,
  type Opening,
  type OpeningAction,
  type OpeningEventBody,
  type OpeningForm,
  type OpeningState,
  openingActions,
  requestProblems,
  scopeLabel,
  scopeShort,
} from "../openings";
import { approved, requested } from "./openings.fixture";

describe("an opening offers each viewer their steps", () => {
  it.each<[string, OpeningState, boolean, boolean, OpeningAction[]]>([
    ["ARequestOfAnother_toAnApprover", "requested", false, true, ["approve", "deny"]],
    // An approver never decides their own request: they may only take it back.
    ["TheirOwnRequest_toAnApprover", "requested", true, true, ["withdraw"]],
    ["ARequestOfAnother_toAnAuditor", "requested", false, false, []],
    ["TheirOwnRequest_toAnAuditor", "requested", true, false, ["withdraw"]],
    ["TheirOwnApprovedOpening", "approved", true, false, ["close", "read"]],
    ["AnApprovedOpeningOfAnother_toAnApprover", "approved", false, true, []],
    ["TheirOwnLapsedRequest", "lapsed", true, true, []],
    ["ALapsedRequestOfAnother_toAnApprover", "lapsed", false, true, []],
    ["TheirOwnExpiredOpening", "expired", true, true, []],
    ["AnExpiredOpeningOfAnother_toAnApprover", "expired", false, true, []],
    ["TheirOwnDeniedRequest", "denied", true, false, []],
    ["TheirOwnWithdrawnRequest", "withdrawn", true, false, []],
    ["TheirOwnClosedOpening", "closed", true, false, []],
  ])("given%s_whenItsStepsAreOffered_thenThoseAlone", (_, state, mine, approver, steps) => {
    // Arrange
    const opening: Opening = { ...requested, state, mine };

    // Act
    const offered = openingActions(opening, approver);

    // Assert
    expect(offered).toEqual(steps);
  });
});

const AT = "2026-11-02T09:00:00.000000Z";
const ASKED: OpeningEventBody = {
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
};
const BY_AUDITOR = { at: AT, opening: 12, actor: "auditor@example.com" };
const BY_APPROVER = { at: AT, opening: 12, actor: "approver@example.com" };
const BY_NOBODY = { at: AT, opening: 12, actor: null };

const EVENTS: [string, OpeningEventBody, string][] = [
  [
    "requested_inEverySpace",
    ASKED,
    "Requested by auditor@example.com as auditor: the lines of elena@example.com from 2026-10-01 to 2026-10-31, in every space.",
  ],
  [
    "requested_ofAClientInOneAirlock",
    { ...ASKED, user: null, space: "acme", airlock: "hr" },
    "Requested by auditor@example.com as auditor: the lines of client acme-chat from 2026-10-01 to 2026-10-31, in airlock acme/hr.",
  ],
  [
    "requested_ofAnUnnamedPersonInOneSpace",
    { ...ASKED, user: null, client: null, space: "acme" },
    "Requested by auditor@example.com as auditor: the lines of an unnamed person from 2026-10-01 to 2026-10-31, in space acme.",
  ],
  [
    "approved_withANote",
    { ...BY_APPROVER, event: "approved", note: "For the October inquiry" },
    "Approved by approver@example.com: For the October inquiry.",
  ],
  [
    "approved_withoutANote",
    { ...BY_APPROVER, event: "approved", note: null },
    "Approved by approver@example.com.",
  ],
  // approvals: 1, in the same transaction as the request: nobody approved.
  [
    "approved_atOnce",
    {
      ...BY_NOBODY,
      event: "approved",
      note: "this install opens a request without a second person",
    },
    "Approved: this install opens a request without a second person.",
  ],
  [
    "denied",
    { ...BY_APPROVER, event: "denied", note: "A week is enough for the inquiry." },
    "Denied by approver@example.com: A week is enough for the inquiry.",
  ],
  ["withdrawn", { ...BY_AUDITOR, event: "withdrawn" }, "Withdrawn by auditor@example.com."],
  ["lapsed", { ...BY_NOBODY, event: "lapsed" }, "Lapsed: no approver decided it in time."],
  ["closed", { ...BY_AUDITOR, event: "closed" }, "Closed by auditor@example.com."],
  ["expired", { ...BY_NOBODY, event: "expired" }, "Expired: its time ran out."],
  [
    "key_unwrapped",
    { ...BY_AUDITOR, event: "key_unwrapped", provider: "secret", master_key_ref: "v1" },
    "Key unwrapped for auditor@example.com: provider secret, master key v1.",
  ],
  [
    "read_ofThreeLines",
    { ...BY_AUDITOR, event: "read", lines: 3, first_id: 1040, last_id: 1043 },
    "Read by auditor@example.com: 3 lines, 1040 to 1043.",
  ],
  [
    "read_ofOneLine",
    { ...BY_AUDITOR, event: "read", lines: 1, first_id: 1043, last_id: 1043 },
    "Read by auditor@example.com: 1 line, 1043.",
  ],
  [
    "unreadable_aLine",
    { ...BY_AUDITOR, event: "unreadable", reason: "line", line_id: 1043 },
    "Unreadable for auditor@example.com: line 1043 cannot be opened.",
  ],
  [
    "unreadable_aKeyUnderAnotherMasterKey",
    { ...BY_AUDITOR, event: "unreadable", reason: "key_changed", lines: 3 },
    "Unreadable for auditor@example.com: 3 lines cannot be opened, as the person's key is wrapped under another master key.",
  ],
  [
    "unreadable_aKeyOfAnotherProvider",
    { ...BY_AUDITOR, event: "unreadable", reason: "provider_changed", lines: 1 },
    "Unreadable for auditor@example.com: 1 line cannot be opened, as the person's key is wrapped by another provider.",
  ],
  [
    "unreadable_aDamagedKey",
    { ...BY_AUDITOR, event: "unreadable", reason: "damaged", lines: 2 },
    "Unreadable for auditor@example.com: 2 lines cannot be opened, as the person's key is damaged.",
  ],
  [
    "unreadable_noKey",
    { ...BY_AUDITOR, event: "unreadable", reason: "no_key", lines: 2 },
    "Unreadable for auditor@example.com: 2 lines cannot be opened, as the person's key is not in the key directory.",
  ],
];

describe("each event reads as one sentence", () => {
  it.each(EVENTS)("givenTheEvent_%s_whenSaid_thenItsSentence", (_, event, sentence) => {
    // Arrange / Act
    const said = eventLine(event);

    // Assert
    expect(said).toBe(sentence);
  });

  it("givenEveryKind_whenSaid_thenTheTenKindsAreSaid", () => {
    // Arrange
    const kinds = new Set(EVENTS.map(([, e]) => e.event));

    // Act / Assert: the cases above hold every kind of the record
    expect([...kinds].sort()).toEqual(
      [
        "requested",
        "approved",
        "denied",
        "withdrawn",
        "lapsed",
        "closed",
        "expired",
        "key_unwrapped",
        "read",
        "unreadable",
      ].sort(),
    );
  });

  it.each(EVENTS)(
    "givenTheEvent_%s_namingNobody_whenSaid_thenNeitherUndefinedNorNullIsPrinted",
    (_, event) => {
      // Arrange: whoever the backend names no person for, and every empty field its body holds
      const nobody = { ...event, actor: null };

      // Act
      const said = [eventLine(event), eventLine(nobody)];

      // Assert
      for (const line of said) {
        expect(line).not.toMatch(/undefined|null/);
        expect(line).toMatch(/^[A-Z].*\.$/);
      }
    },
  );
});

// The record lists a row whatever its body holds, for verify to name: the tampered row it exists to
// show reads as a sentence too.
describe("a row that is no known event still reads as a sentence", () => {
  it.each<[string, Record<string, unknown>, string]>([
    [
      "AKindTheUiDoesNotKnow",
      { at: AT, event: "reopened", opening: 12, actor: null },
      "Not a known event: reopened.",
    ],
    ["NoKind", { at: AT, opening: 12, actor: "auditor@example.com" }, "Not a known event."],
    ["AKindThatIsNoWord", { at: AT, event: 7, opening: 12, actor: null }, "Not a known event."],
  ])("givenARowOf_%s_whenSaid_thenItSaysSoAndNeverUndefined", (_, body, sentence) => {
    // Arrange / Act
    const said = eventLine(body);

    // Assert
    expect(said).toBe(sentence);
    expect(said).not.toMatch(/undefined|null/);
  });
});

describe("who an opening concerns", () => {
  it.each<[string, Pick<Opening, "user" | "client">, string]>([
    ["AUser", { user: "elena@example.com", client: "acme-chat" }, "elena@example.com"],
    ["AMachineClient", { user: null, client: "acme-batch" }, "client acme-batch"],
    ["Nobody", { user: null, client: null }, "an unnamed person"],
  ])("given%s_whenNamed_thenWhoTheLinesAreOf", (_, who, said) => {
    // Arrange
    const opening: Opening = { ...requested, ...who };

    // Act
    const named = concerns(opening);

    // Assert
    expect(named).toBe(said);
  });
});

describe("an opening's scope is named in two forms", () => {
  it.each<[string, Pick<Opening, "space" | "airlock">, string, string]>([
    ["EverySpace", { space: null, airlock: null }, "Every space", "Every space"],
    ["OneSpace", { space: "acme", airlock: null }, "acme", "Space acme"],
    ["OneAirlock", { space: "acme", airlock: "hr" }, "acme/hr", "Airlock acme/hr"],
  ])("given%s_whenNamed_thenShortInAListAndLabelledElsewhere", (_, scope, short, label) => {
    // Arrange / Act
    const named = [scopeShort(scope), scopeLabel(scope)];

    // Assert
    expect(named).toEqual([short, label]);
  });
});

const FORM: OpeningForm = {
  key_id: "pk_00000000000000a1",
  from: "2026-10-01",
  to: "2026-10-31",
  space: "",
  airlock: "",
  reason: "The October inquiry into the salary answers.",
};

const KEY_ID = "key_id: pk_ and 16 hex digits, as a sealed line names the person's key";

describe("a request names its problems", () => {
  it.each<[string, Partial<OpeningForm>, string[]]>([
    ["AWholeRequest", {}, []],
    ["AScopeOfOneAirlock", { space: "acme", airlock: "hr" }, []],
    ["AnOneDayPeriod", { from: "2026-10-31", to: "2026-10-31" }, []],
    ["NoKeyId", { key_id: "" }, [KEY_ID]],
    ["AKeyIdInCapitals", { key_id: "pk_00000000000000A1" }, [KEY_ID]],
    ["AKeyIdTooShort", { key_id: "pk_00a1" }, [KEY_ID]],
    [
      "NoDates",
      { from: "", to: " " },
      ["from: required, a date (2026-10-16)", "to: required, a date (2026-10-16)"],
    ],
    ["ADayNoMonthHas", { from: "2026-02-30" }, ["from: a date, yyyy-MM-dd (2026-10-16)"]],
    ["ADateWrittenOtherwise", { to: "31.10.2026" }, ["to: a date, yyyy-MM-dd (2026-10-16)"]],
    ["ToBeforeFrom", { from: "2026-10-31", to: "2026-10-01" }, ["to: not before from"]],
    ["AnAirlockWithoutItsSpace", { airlock: "hr" }, ["airlock: only with its space"]],
    ["NoReason", { reason: "  " }, ["reason: required"]],
    // Counted in characters, as the backend counts a note: two of these are four UTF-16 units.
    ["AReasonOfTheMostCharacters", { reason: "𝔸".repeat(2000) }, []],
    [
      "AReasonTooLong",
      { reason: `${"a".repeat(1999)}𝔸𝔸` },
      ["reason: at most 2000 characters, not 2001"],
    ],
    [
      "EverythingAtOnce",
      { key_id: "", from: "", to: "", airlock: "hr", reason: "" },
      [
        KEY_ID,
        "airlock: only with its space",
        "from: required, a date (2026-10-16)",
        "to: required, a date (2026-10-16)",
        "reason: required",
      ],
    ],
  ])("given%s_whenChecked_thenTheBackendsWordsForEachProblem", (_, change, problems) => {
    // Arrange
    const form = { ...FORM, ...change };

    // Act
    const found = requestProblems(form);

    // Assert
    expect(found).toEqual(problems);
  });
});

describe("an opening's lines are asked for exactly", () => {
  const BASE = "opening=12&key_id=pk_00000000000000a1&from=2026-10-01&to=2026-10-31";

  it.each<[string, Partial<Opening>, string]>([
    ["EverySpace", {}, BASE],
    ["OneSpace", { space: "acme" }, `${BASE}&space=acme`],
    ["OneAirlock", { space: "acme", airlock: "hr" }, `${BASE}&space=acme&airlock=hr`],
  ])("givenAnOpeningOf_%s_whenItsLinesAreAsked_thenItsSixParametersOrFewer", (_, scope, query) => {
    // Arrange
    const opening = { ...approved, ...scope };

    // Act
    const asked = linesQuery(opening);

    // Assert
    expect(asked.toString()).toBe(query);
  });
});
