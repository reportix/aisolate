import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { api } from "../api";
import {
  type AuditPage,
  type AuditTool,
  chainLine,
  countOf,
  type DataError,
  dataErrorMessage,
  auditFiltersOf,
  auditSearch,
  eventsQuery,
  exportFormatsOf,
  isDoorRefusal,
  outcomeCell,
  outcomeLabel,
  outcomeOf,
  pairOf,
  toolErrorLabel,
  traceLink,
} from "../audit";
import { runtime } from "../env";
import {
  broken,
  connectorCallDetail,
  detail,
  gatewayAnswerDetail,
  gatewayAnswerSummary,
  gatewayRequestDetail,
  gatewayRequestSummary,
  intact,
  openedDetail,
  sealedDetail,
  summary,
} from "./audit.fixture";
import { testConfig } from "./config.fixture";
import { approved } from "./openings.fixture";

vi.mock("../auth", () => ({ forgetAndLogin: vi.fn(async () => {}) }));
vi.mock("../connection", () => ({ reportDown: vi.fn() }));

const NOW = Date.parse("2026-10-19T15:00:00Z");

describe("eventsQuery", () => {
  it.each<[string, Parameters<typeof eventsQuery>, string]>([
    ["AllTimeAndNoSearch", [{ period: "all" }, NOW], ""],
    ["ABlankSearch", [{ q: " " }, NOW], ""],
    ["ATypedSearch", [{ q: " elena@example.com ", period: "all" }, NOW], "?q=elena%40example.com"],
    ["APeriod", [{ period: "10m" }, NOW], "?from=2026-10-19T14%3A50%3A00.000Z"],
    [
      "ASearchAPeriodAndACursor",
      [{ q: "salary", period: "24h" }, NOW, "1041"],
      "?q=salary&from=2026-10-18T15%3A00%3A00.000Z&cursor=1041",
    ],
  ])("given%s_whenQueried_thenOnlyWhatIsSet", (_, args, query) => {
    // Arrange / Act
    const q = eventsQuery(...args);

    // Assert
    expect(q).toBe(query);
  });
});

describe("auditFiltersOf and auditSearch", () => {
  it.each<[string, string, ReturnType<typeof auditFiltersOf>, string]>([
    ["NoQuery", "", { period: "all" }, ""],
    [
      "ATraceViewersLink",
      "?trace_id=4bf92f3577b34da6a3ce929d0e0e4736",
      { q: "4bf92f3577b34da6a3ce929d0e0e4736", period: "all" },
      "?q=4bf92f3577b34da6a3ce929d0e0e4736",
    ],
    [
      "ASearchAndAPeriod",
      "?q=salary&period=1h&x=1",
      { q: "salary", period: "1h" },
      "?q=salary&period=1h",
    ],
    ["AnUnknownPeriod", "?period=2y", { period: "all" }, ""],
    ["AnObjectsOwnName_constructor", "?period=constructor", { period: "all" }, ""],
    ["AnObjectsOwnName_toString", "?period=toString", { period: "all" }, ""],
  ])("givenTheAddress_%s_whenRead_thenItsFiltersAndTheAddressBack", (_, search, filters, back) => {
    // Arrange / Act
    const read = auditFiltersOf(search);

    // Assert
    expect(read).toEqual(filters);
    expect(auditSearch(read)).toBe(back);
  });
});

describe("api.audit.events", () => {
  beforeEach(() => runtime.set(testConfig({ backendUrl: "http://backend.test" })));
  afterEach(() => {
    vi.unstubAllGlobals();
    runtime.set(undefined);
  });

  it("givenTwoPages_whenTheSecondIsLoaded_thenItAsksWithTheFirstsCursorAndTheSameFilters", async () => {
    // Arrange: the query strings are eventsQuery's own cases; here only that the wrapper uses it
    const pages = [
      { events: [summary], next_cursor: "1041" },
      { events: [{ ...summary, id: 1041 }], next_cursor: null },
    ];
    const fetch = vi.fn(async () => Response.json(pages.shift()));
    vi.stubGlobal("fetch", fetch);
    const filters = { q: "acme", period: "all" as const };

    // Act
    const first = await api.audit.events("token", filters, NOW);
    const second = await api.audit.events("token", filters, NOW, first.next_cursor);

    // Assert
    const urls = fetch.mock.calls.map((c) => (c as unknown as [string])[0]);
    const path = "http://backend.test/v1/audit/events";
    expect(urls).toEqual([
      `${path}${eventsQuery(filters, NOW)}`,
      `${path}${eventsQuery(filters, NOW, "1041")}`,
    ]);
    expect([...first.events, ...second.events].map((e) => e.id)).toEqual([1042, 1041]);
    expect(second.next_cursor).toBeNull();
  });
});

describe("audit words", () => {
  it.each([
    [undefined, "t1", null],
    ["http://jaeger/trace/{trace_id}", null, null],
    ["http://jaeger/trace/{trace_id}", "4bf9", "http://jaeger/trace/4bf9"],
  ])("givenTemplate_%s_andTrace_%s_whenLinked_thenTheTracesAddressOrNone", (t, id, link) => {
    // Arrange / Act
    const url = traceLink(t, id);

    // Assert
    expect(url).toBe(link);
  });

  it.each([
    [intact, "Intact: 1,042 events, 1 to 1042"],
    [{ ...intact, events: 1, first_id: 3, last_id: 3 }, "Intact: 1 event, 3 to 3"],
    [{ ...intact, events: 0, first_id: null, last_id: null, head: null }, "Intact: no events yet"],
    [broken, "Broken at event 517: its content no longer gives its hash"],
    [
      { ...broken, broken: { id: 9, reason: "removed" as const } },
      "Broken at event 9: an event before it is gone",
    ],
  ])("givenAChain_whenSaid_thenOkOrWhereItBreaks %#", (chain, line) => {
    // Arrange / Act
    const said = chainLine(chain);

    // Assert
    expect(said).toBe(line);
  });

  it.each([
    [{ outcome: "answered" as const, reason: null }, "Answered"],
    [{ outcome: "refused" as const, reason: "client" }, "Refused · client not admitted"],
    [{ outcome: "error" as const, reason: "deadline" }, "Error · out of time"],
    [{ outcome: "refused" as const, reason: "tool" }, "Refused · Tool not listed"],
    [{ outcome: "refused" as const, reason: "limit" }, "Refused · Tool call limit"],
    [
      { event: "tool_call" as const, outcome: "answered" as const, reason: null },
      "Tool call: answered",
    ],
    [{ event: "tool_call" as const, outcome: "error" as const, reason: null }, "Tool call: error"],
  ])("givenAnOutcome_whenLabelled_thenWithItsReason %#", (e, label) => {
    // Arrange / Act
    const said = outcomeLabel(e);

    // Assert
    expect(said).toBe(label);
  });

  it("given_refusal_with_reason_tester_when_labelled_then_not_a_tester_of_the_draft", () => {
    // Arrange: a draft's airlock admitted the asker, who is not on the draft's tester list
    const refusal = { outcome: "refused" as const, reason: "tester" };

    // Act
    const said = outcomeLabel(refusal);

    // Assert
    expect(said).toBe("Refused · not a tester of the draft");
  });
});

describe("exportFormatsOf", () => {
  it.each([
    ["exchange", ["pdf", "json", "xbrl"]],
    ["refusal", ["pdf", "json", "xbrl"]],
    ["tool_call", ["pdf", "json"]],
  ] as const)("givenA_%s_whenExported_thenItsFormats", (event, formats) => {
    // Arrange / Act: the XBRL report holds exchanges and refusals alone, so a tool_call's is empty
    const offered = exportFormatsOf({ event });

    // Assert
    expect(offered).toEqual(formats);
  });
});

describe("dataErrorMessage", () => {
  it.each([
    [
      "login_refused",
      "hr",
      "Data source hr: the database refused the login, at 10:43. Check its password on the Data sources page.",
    ],
    [
      "unreachable",
      "hr",
      "Data source hr: the database could not be reached, at 10:43. Check its URL on the Data sources page.",
    ],
    [
      "login_refused",
      null,
      "A data source: the database refused the login, at 10:43. Check its password on the Data sources page.",
    ],
  ] as const)("givenError_%s_onDataSource_%s_whenShown_thenItSays_%s", (error, source, said) => {
    // Arrange
    const dataError: DataError = { data_source: source, error, ts: "2026-10-19T10:43:00Z" };

    // Act
    const message = dataErrorMessage(dataError, "10:43");

    // Assert
    expect(message).toBe(said);
  });
});

describe("a line read under an opening keeps its text in opened", () => {
  beforeEach(() => runtime.set(testConfig({ backendUrl: "http://backend.test" })));
  afterEach(() => {
    vi.unstubAllGlobals();
    runtime.set(undefined);
  });

  it("givenALineTheOpeningCovers_whenReadUnderIt_thenItsTextIsInOpenedAndTheLineStaysAsStored", async () => {
    // Arrange: the backend's answer as it travels, JSON
    const fetch = vi.fn(async () => Response.json(JSON.parse(JSON.stringify(openedDetail))));
    vi.stubGlobal("fetch", fetch);

    // Act
    const read = await api.audit.event("token", "1043", approved.id);

    // Assert: the line keeps its seal, so its hash still verifies from what was received
    const [url] = fetch.mock.calls[0] as unknown as [string];
    expect(url).toBe("http://backend.test/v1/audit/events/1043?opening=12");
    expect(read.event.sealed).toEqual(sealedDetail.event.sealed);
    expect("question" in read.event).toBe(false);
    expect(read.opened).toEqual({
      status: "opened",
      question: "What is my gross salary?",
      answer: detail.event.answer,
      grounding: detail.event.grounding,
      tools: [{ entity: "hr.compensation" }, null],
    });
  });

  it("givenAPageUnderAnOpening_whenListed_thenACoveredLineSaysWhatOpenedAndNoOtherDoes", async () => {
    // Arrange: a line opened, one that did not open, and one the opening does not cover
    const page: AuditPage = {
      events: [
        {
          ...summary,
          id: 1043,
          text: "sealed",
          key_id: approved.key_id,
          opened: { status: "opened", question: "What is my gross salary?" },
        },
        {
          ...summary,
          id: 1041,
          text: "sealed",
          key_id: approved.key_id,
          opened: { status: "unreadable" },
        },
        { ...summary, id: 1040, text: "sealed", key_id: "pk_00000000000000b2" },
      ],
      next_cursor: "1040",
    };
    const fetch = vi.fn(async () => Response.json(page));
    vi.stubGlobal("fetch", fetch);

    // Act
    const read = await api.audit.lines("token", approved, "1044");

    // Assert
    const [url] = fetch.mock.calls[0] as unknown as [string];
    expect(url).toBe(
      "http://backend.test/v1/audit/events?opening=12&key_id=pk_00000000000000a1&from=2026-10-01&to=2026-10-31&cursor=1044",
    );
    expect(read.events.map((e) => e.opened)).toEqual([
      { status: "opened", question: "What is my gross salary?" },
      { status: "unreadable" },
      undefined,
    ]);
  });
});

describe("a gateway's lines in words", () => {
  it.each([
    ["answered", "Answered"],
    ["upstream_error", "Model server error"],
    ["cut", "Cut at the answer limit"],
    ["aborted", "Caller left"],
    ["timeout", "Timed out"],
  ] as const)("givenAGatewayAnswersOutcome_%s_whenSaid_then_%s", (outcome, word) => {
    // Arrange / Act
    const said = outcomeOf(outcome);

    // Assert
    expect(said).toBe(word);
  });

  // In lower case, as the airlock's reasons beside them: "Refused · no listed role"
  it.each([
    ["on_behalf_of_unlisted", "on-behalf-of client not listed"],
    ["on_behalf_of_person", "on-behalf-of header beside a person's token"],
    ["on_behalf_of_invalid", "invalid on-behalf-of subject"],
    ["invalid", "malformed request"],
    ["field", "field not allowed"],
    ["unsupported", "field the model cannot honour"],
    ["model", "unknown model"],
    ["size", "request too large"],
  ])("givenARefusalOfTheGateway_%s_whenLabelled_thenRefusedWith_%s", (reason, words) => {
    // Arrange / Act
    const said = outcomeLabel({ outcome: "refused", reason });

    // Assert
    expect(said).toBe(`Refused · ${words}`);
  });

  it.each([
    ["ARequestLine", gatewayRequestSummary, "Request · qwen"],
    ["AnAnswerLine", gatewayAnswerSummary, "Answer · qwen · Answered"],
    [
      "AnAnswerLineCut",
      { ...gatewayAnswerSummary, outcome: "cut" as const },
      "Answer · qwen · Cut at the answer limit",
    ],
    // A line stored before the list named its model.
    ["ARequestLineWithoutItsModel", { ...gatewayRequestSummary, model_id: null }, "Request"],
    ["AnExchange", summary, "Answered"],
    [
      "ARefusal",
      { ...summary, event: "refusal" as const, outcome: "refused" as const, reason: "model" },
      "Refused",
    ],
  ])("given%s_whenListed_thenItsOutcomeCellReads", (_, line, cell) => {
    // Arrange / Act
    const said = outcomeCell(line);

    // Assert
    expect(said).toBe(cell);
  });

  it.each([
    ["ARequestLine", gatewayRequestDetail, ["json"]],
    ["AnAnswerLine", gatewayAnswerDetail, ["json"]],
    ["AnExchange", detail, ["pdf", "json", "xbrl"]],
  ])("given%s_whenExportedAlone_thenTheFormatsThatHoldIt", (_, d, formats) => {
    // Arrange / Act: the PDF and the XBRL report leave a gateway's lines out
    const offered = exportFormatsOf(d.event);

    // Assert
    expect(offered).toEqual(formats);
  });
});

describe("a gateway line's pair, by its trace id", () => {
  beforeEach(() => runtime.set(testConfig({ backendUrl: "http://backend.test" })));
  afterEach(() => {
    vi.unstubAllGlobals();
    runtime.set(undefined);
  });

  it("givenARequestLine_whenItsTraceIsListed_thenTheListIsAskedForItsTraceAirlockAndVersion", async () => {
    // Arrange
    const fetch = vi.fn(async () =>
      Response.json({ events: [gatewayAnswerSummary, gatewayRequestSummary], next_cursor: null }),
    );
    vi.stubGlobal("fetch", fetch);

    // Act
    const page = await api.audit.trace("token", gatewayRequestDetail.event);

    // Assert
    const [url] = fetch.mock.calls[0] as unknown as [string];
    expect(url).toBe(
      "http://backend.test/v1/audit/events?trace_id=9f2c4e6a8b0d4f1e3a5c7e9b1d3f5a7c&space=acme&airlock=models&version=v1",
    );
    expect(pairOf(gatewayRequestDetail.event, page.events)).toEqual(gatewayAnswerSummary);
  });

  it.each([
    ["ARequestLineAndItsAnswer", gatewayRequestDetail, [gatewayAnswerSummary], 2002],
    ["AnAnswerLineAndItsRequest", gatewayAnswerDetail, [gatewayRequestSummary], 2001],
    // The pod stopped mid-call: the trace holds the request line alone.
    ["ARequestLineAlone", gatewayRequestDetail, [gatewayRequestSummary], null],
  ])("given%s_whenPaired_thenThePairOrNone", (_, d, events, id) => {
    // Arrange / Act
    const pair = pairOf(d.event, events);

    // Assert
    expect(pair?.id ?? null).toBe(id);
  });
});

describe("a refusal with no question: at the door, or at a gateway", () => {
  const refusal = (reason: string) => ({
    event: "refusal" as const,
    question: null,
    reason,
    tools: [],
  });

  it.each(["invalid", "field", "unsupported", "model", "size", "on_behalf_of_unlisted"])(
    "givenAGatewaysRefusalFor_%s_whenAsked_thenNoDoorRefusal",
    (reason) => {
      // Arrange / Act: a reason only a gateway gives
      const door = isDoorRefusal(refusal(reason));

      // Assert
      expect(door).toBe(false);
    },
  );

  it.each(["tool", "limit", "role", "client", "tester"])(
    "givenARefusalFor_%s_whenAsked_thenItMayBeTheDoors",
    (reason) => {
      // Arrange / Act: the door's own reasons, and admission's, which a gateway gives too
      const door = isDoorRefusal(refusal(reason));

      // Assert
      expect(door).toBe(true);
    },
  );
});

describe("countOf", () => {
  const own = detail.event.tools[0];
  const connectors = connectorCallDetail.event.tools[0];
  const lent = {
    ...own,
    lender: { space: "records", airlock: "archive", version: "v1", kind: "connector" as const },
  };

  // A count with its unit for what only a connector returns: its own call's rows, or passages.
  it.each<[string, AuditTool, string | null]>([
    ["a_connectors_rows", connectors, "3 rows"],
    ["a_connectors_one_row", { ...connectors, rows: 1 }, "1 row"],
    ["a_connectors_rows_cut", { ...connectors, truncated: true }, "3 rows, cut"],
    ["a_connectors_passages", { ...connectors, rows: null, passages: 2 }, "2 passages"],
    [
      "an_exchanges_passages_lent_by_a_connector",
      { ...lent, rows: null, passages: 1 },
      "1 passage",
    ],
    // A truncated that is no boolean is no cut: only `true` says the answer was cut.
    ["a_truncated_that_is_no_boolean", { ...connectors, truncated: "yes" as never }, "3 rows"],
    // No description_hash: not a connector's own line, so its rows are a bare number.
    ["an_own_call", own, null],
    ["an_exchanges_rows_lent_by_a_connector", lent, null],
    ["a_connectors_failed_call", { ...connectors, rows: null, description_hash: null }, null],
  ])("given_%s_when_counted_then_its_count", (_, tool, said) => {
    // Arrange / Act
    const counted = countOf(tool);

    // Assert
    expect(counted).toBe(said);
  });
});

describe("toolErrorLabel", () => {
  // The version's page and the audit page count or tell errors after the fact, so neither speaks
  // to the asker as the chat does ("right now", "you may make"): a short past-tense label each.
  it.each<[string, string]>([
    ["failed", "failed"],
    ["not_lent", "not lent"],
    ["lender_unreachable", "lending airlock unreachable"],
    ["limit", "call limit reached"],
    ["exchange_refused", "token exchange refused"],
    ["exchange_unreachable", "identity provider unreachable"],
    ["server_unreachable", "tool server unreachable"],
    ["server_failed", "tool server failed"],
    ["server_error", "tool server answered an error"],
    ["unreadable", "answer unreadable"],
    ["too_large", "answer too large"],
    ["login_refused", "login refused"],
    ["unreachable", "unreachable"],
    // A word a newer backend adds, and one the object inherits, read as a failure.
    ["something_new", "failed"],
    ["constructor", "failed"],
  ])("givenEachToolErrorWord_whenLabelled_thenItsShortLabel_%s", (word, label) => {
    // Arrange / Act
    const said = toolErrorLabel(word);

    // Assert
    expect(said).toBe(label);
  });
});
