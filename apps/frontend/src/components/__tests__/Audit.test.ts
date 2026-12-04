import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  broken,
  detail,
  gatewayAnswer,
  gatewayAnswerDetail,
  gatewayAnswerSummary,
  gatewayRequest,
  gatewayRequestDetail,
  gatewayRequestSummary,
  intact,
  openedDetail,
  openedGatewayAnswer,
  openedGatewayRequest,
  sealedDetail,
  summary,
} from "@/lib/__tests__/audit.fixture";
import { spaceOf } from "@/lib/__tests__/airlock.fixture";
import type { AuditDetail } from "@/lib/audit";
import { mayRequestFor } from "@/lib/roles";
import type { Space } from "@/lib/types";
import {
  AuditEventView,
  type HeldRead,
  type Pair,
  RequestOpening,
  readEvent,
  sealedAfter,
  shownFor,
} from "../AuditEvent";
import { AuditTable } from "../AuditTable";

const table = (events = [summary], opening?: number) =>
  renderToStaticMarkup(createElement(AuditTable, { events, opening }));
const view = (chain = intact, d: AuditDetail = detail, pair?: Pair) =>
  renderToStaticMarkup(createElement(AuditEventView, { detail: d, chain, pair }));
// The markup escapes an apostrophe; a sentence is compared as the reader reads it.
const read = (html: string) => html.replaceAll("&#x27;", "'");

const SEALED =
  "Sealed with the asker's key. The question, the answer and each tool's arguments are read only within an approved opening.";
const UNREADABLE = "This line cannot be opened. Its readable part is shown; the record notes it.";
const WAITING = "Waiting for the key service: nothing is shown until it opens this person's key.";

describe("AuditTable", () => {
  it("givenNoEvent_whenRendered_thenTheHeadsStayOverOneQuietRow", () => {
    // Arrange / Act
    const html = table([]);

    // Assert
    expect(html).toContain("Time (UTC)");
    expect(html).toContain("Tokens");
    expect(html).toContain("There are no audit events for these filters.");
  });

  it("givenAnEvent_whenRendered_thenItsTimeLinksToItAndItsFiguresAreBadges", () => {
    // Arrange / Act
    const html = table();

    // Assert
    expect(html).toContain('href="/audit/1042"');
    expect(html).toContain(">hr<");
    expect(html).toContain(">v1<");
    expect(html).toContain("2026-10-18 09:11<");
    expect(html).toContain("1 sourced");
    expect(html).toContain("1 unsourced");
    expect(html).not.toContain("0 computed");
    expect(html).toContain("1,840 / 212");
  });

  describe("the audit list has no question", () => {
    it("givenASummaryThatCarriesAQuestion_whenListed_thenItsRowLinkHasNoTitle", () => {
      // Arrange: a question on the summary, as before sealing, so that a list still reading one shows it
      const before = { ...summary, question: "What is my gross salary?" };

      // Act
      const html = table([before]);

      // Assert
      const link = html.match(/<a [^>]*>/)?.[0];
      expect(link).toContain('href="/audit/1042"');
      expect(link).not.toContain("title=");
      expect(html).not.toContain("What is my gross salary?");
    });

    it("givenASummaryAnOpeningOpened_whenListedWithoutTheOpening_thenNoQuestionColumnAndNoQuestion", () => {
      // Arrange: a row the opening's list read, shown where no opening is named
      const opened = {
        ...summary,
        opened: { status: "opened" as const, question: "What is my gross salary?" },
      };

      // Act
      const html = table([opened]);

      // Assert
      expect(html).not.toContain(">Question<");
      expect(html).not.toContain("What is my gross salary?");
      expect(html).toContain('href="/audit/1042"');
    });
  });
});

/** The event page's Request opening, for who holds `roles` and finds the line's space as `space`. */
const offer = (d: AuditDetail, roles: string[], space: Space | null = null) =>
  renderToStaticMarkup(
    createElement(RequestOpening, { detail: d, requester: mayRequestFor(roles, space) }),
  );

describe("a sealed event offers an auditor to request its opening", () => {
  it("givenASealedEvent_whenAnAuditorReadsIt_thenRequestOpeningNamesItsKeyItsAirlockAndItsUtcDay", () => {
    // Arrange / Act
    const html = offer(sealedDetail, ["aisolate-auditor"]);

    // Assert
    expect(html).toContain(
      'href="/openings/new?key_id=pk_00000000000000a1&amp;space=acme&amp;airlock=hr&amp;from=2026-10-18&amp;to=2026-10-18"',
    );
    expect(html).toContain(">Request opening</a>");
  });

  it.each<[string, AuditDetail, string[]]>([
    // The admin reads no more than an auditor, and requests nothing.
    ["TheAdminAlone", sealedDetail, ["aisolate-admin"]],
    ["AnApproverAlone", sealedDetail, ["aisolate-audit-approver"]],
    ["AClearLine", detail, ["aisolate-auditor"]],
    // An opening already covers it.
    ["ALineAnOpeningOpened", openedDetail, ["aisolate-auditor"]],
  ])("given%s_whenShown_thenNoRequestOpening", (_, d, roles) => {
    // Arrange / Act
    const html = offer(d, roles);

    // Assert
    expect(html).toBe("");
  });
});

describe("a developer sees Request opening on a sealed line of their space, and not the admin", () => {
  it("givenASealedLineOfTheirSpace_whenADeveloperReadsIt_thenRequestOpeningNamesItsKeyItsAirlockAndItsUtcDay", () => {
    // Arrange: the line's space, as a developer's overview holds it
    const acme = spaceOf({ id: "acme", caller_role: "developer" });

    // Act
    const html = offer(sealedDetail, ["default-roles-acme"], acme);

    // Assert
    expect(html).toContain(
      'href="/openings/new?key_id=pk_00000000000000a1&amp;space=acme&amp;airlock=hr&amp;from=2026-10-18&amp;to=2026-10-18"',
    );
    expect(html).toContain(">Request opening</a>");
  });

  it.each<[string, string[], Space | null]>([
    // The AIsolate UI shows the admin as `admin` in every space, even one whose list names them.
    ["TheAdminInTheLinesSpace", ["aisolate-admin"], spaceOf({ id: "acme", caller_role: "admin" })],
    // A developer's overview holds their own spaces alone: another space's line finds none.
    ["ADeveloperOfAnotherSpace", ["default-roles-acme"], null],
  ])("given%s_whenShown_thenNoRequestOpening", (_, roles, space) => {
    // Arrange / Act
    const html = offer(sealedDetail, roles, space);

    // Assert
    expect(html).toBe("");
  });
});

describe("an opened event shows its question, answer and arguments", () => {
  it("givenASealedEventReadWithinItsOpening_whenRendered_thenTheClearSectionsFromWhatItOpened", () => {
    // Arrange / Act
    const html = read(view(intact, openedDetail));

    // Assert
    expect(html).toContain(">Question</h2>");
    expect(html).toContain("What is my gross salary?");
    expect(html).toContain(">Answer</h2>");
    expect(html).toContain('aria-label="78,000 EUR, sourced from hr.compensation"');
    expect(html).toContain("Each call the model made, with the arguments it ran with.");
    expect(html).toContain(">read_my_records(entity: hr.compensation)</td>");
    // The second call recorded no arguments: its part is null.
    expect(html).toContain(">read_records (refused)</td>");
    expect(html).not.toContain("Question and answer");
    expect(html).not.toContain(SEALED);
  });

  it("givenAnOpenedRefusal_whenRendered_thenItsQuestionAndNothingAnswered", () => {
    // Arrange: a refused request, whose one opened part is its question
    const refusal: AuditDetail = {
      ...sealedDetail,
      event: {
        ...sealedDetail.event,
        event: "refusal",
        outcome: "refused",
        reason: "role",
        tools: [],
        model: null,
      },
      opened: { status: "opened", question: "What is my gross salary?" },
    };

    // Act
    const html = view(intact, refusal);

    // Assert
    expect(html).toContain("What is my gross salary?");
    expect(html).toContain("Nothing was answered: refused · no listed role.");
    expect(html).toContain("No tool was called.");
  });
});

describe("an unreadable event says it cannot be opened and shows no text", () => {
  it("givenALineItsOpeningCannotOpen_whenRendered_thenOneSectionSaysSoAndItsCallsGoByName", () => {
    // Arrange
    const unreadable: AuditDetail = { ...sealedDetail, opened: { status: "unreadable" } };

    // Act
    const html = read(view(intact, unreadable));

    // Assert
    expect(html).toMatch(/>Question and answer<\/h2>[\s\S]*This line cannot be opened\./);
    expect(html).toContain(UNREADABLE);
    expect(html).toContain("Each call the model made. Its arguments are sealed.");
    expect(html).toContain(">read_my_records</td>");
    expect(html).not.toContain(">Question</h2>");
    expect(html).not.toContain(">Answer</h2>");
    expect(html).not.toContain(SEALED);
    expect(html).not.toContain("read_my_records(");
  });
});

describe("an event waiting for the key service shows nothing of its text", () => {
  const problem = (status: number, detail: string) =>
    new Response(JSON.stringify({ status, detail }), {
      status,
      headers: { "Content-Type": "application/problem+json" },
    });

  /** The backend: the read within the opening refused as `within` says, the line alone sealed. */
  function stubBackend(
    within: () => Response,
    alone: () => Response = () => Response.json(sealedDetail),
  ) {
    const fetch = vi.fn(async (url: string) => (url.includes("opening=") ? within() : alone()));
    vi.stubGlobal("fetch", fetch);
    return fetch;
  }

  beforeEach(() => vi.stubEnv("NEXT_PUBLIC_AISOLATE_URL", "http://backend.test"));
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.unstubAllEnvs();
  });

  it("givenTheKeyServiceCannotServe_whenTheEventIsReadWithinItsOpening_thenTheBannerOverTheSealedLine", async () => {
    // Arrange
    const fetch = stubBackend(() => problem(503, "waiting for the key service"));

    // Act
    const shown = await readEvent("token", "1043", "12");
    const html = read(view(intact, shown.detail));

    // Assert
    expect(shown.refused).toBe(WAITING);
    expect(shown.detail.opened).toBeUndefined();
    expect(html).toContain(SEALED);
    expect(html).not.toContain("What is my gross salary?");
    expect(html).not.toContain("Your gross salary is");
    expect(fetch.mock.calls.map(([url]) => url)).toEqual([
      "http://backend.test/v1/audit/events/1043?opening=12",
      "http://backend.test/v1/audit/events/1043",
    ]);
  });

  it.each<[number, string]>([
    [404, "unknown opening"],
    [403, "not your opening"],
    [409, "the opening is expired"],
    [503, "the record cannot be written"],
  ])(
    "givenTheOpeningRefusesTheRead_%s_whenTheEventIsRead_thenTheBackendsSentenceOverTheSealedLine",
    async (status, said) => {
      // Arrange
      stubBackend(() => problem(status, said));

      // Act
      const shown = await readEvent("token", "1043", "12");

      // Assert
      expect(shown).toEqual({ detail: sealedDetail, refused: said });
    },
  );

  it("givenAnEventThatIsNotThere_whenReadWithinAnOpening_thenItsOwnRefusalAlone", async () => {
    // Arrange: the line is looked for before the opening, and again without it
    stubBackend(
      () => problem(404, "unknown audit event"),
      () => problem(404, "unknown audit event"),
    );

    // Act
    const reading = readEvent("token", "9999", "12");

    // Assert
    await expect(reading).rejects.toMatchObject({ status: 404, message: "unknown audit event" });
  });

  it("givenTheOpeningOpensTheLine_whenTheEventIsRead_thenItsTextAndNoBanner", async () => {
    // Arrange
    stubBackend(() => Response.json(openedDetail));

    // Act
    const shown = await readEvent("token", "1043", "12");

    // Assert
    expect(shown).toEqual({ detail: openedDetail, refused: null });
  });
});

describe("a refused read leaves no opened text on the page", () => {
  const HERE = "audit/1043/12";
  const held = (key: string): HeldRead => ({ key, detail: openedDetail, refused: null });

  it("givenWhatWasReadForThisAddress_whenShown_thenItIs", () => {
    // Arrange
    const here = held(HERE);

    // Act
    const shown = shownFor(here, HERE);

    // Assert
    expect(shown).toBe(here);
  });

  it.each<[string, string]>([
    ["TheSameEventWithoutTheOpening", "audit/1043/null"],
    ["AnotherOpening", "audit/1043/13"],
    ["AnotherEvent", "audit/1044/12"],
  ])("givenWhatWasReadWithinTheOpeningKeptWhile_%s_Loads_whenShown_thenNothingOfIt", (_, key) => {
    // Arrange: useLoad keeps the last data while the next address loads, and after it failed
    const before = held(HERE);

    // Act
    const shown = shownFor(before, key);

    // Assert
    expect(shown).toBeNull();
  });

  it("givenAnOpenedLine_whenAnExportWithinItsOpeningIsRefused_thenTheSealedViewUnderTheSentence", () => {
    // Arrange
    const refuse = sealedAfter(HERE, "the opening is closed");

    // Act
    const after = refuse(held(HERE));
    const html = read(view(intact, after!.detail));

    // Assert
    expect(after?.refused).toBe("the opening is closed");
    expect(after?.detail.opened).toBeUndefined();
    expect(html).toContain(SEALED);
    expect(html).not.toContain("What is my gross salary?");
    expect(html).not.toContain("Your gross salary is");
  });

  it("givenTheReaderMovedToAnotherOpening_whenTheOldExportsRefusalArrives_thenTheNewReadStays", () => {
    // Arrange: the export was asked within opening 12; the page now reads within opening 13
    const there = held("audit/1043/13");
    const refuse = sealedAfter(HERE, "the opening is closed");

    // Act
    const after = refuse(there);

    // Assert
    expect(after).toBe(there);
  });

  it("givenNothingHeld_whenARefusalArrives_thenStillNothing", () => {
    // Arrange
    const refuse = sealedAfter(HERE, "the opening is closed");

    // Act
    const after = refuse(null);

    // Assert
    expect(after).toBeNull();
  });
});

describe("AuditEventView", () => {
  describe("a sealed event shows no text", () => {
    it("givenASealedEvent_whenRendered_thenOneSealedSectionAndItsKeyAndNoQuestionOrAnswer", () => {
      // Arrange / Act
      const html = read(view(intact, sealedDetail));
      const [, technical] = html.split("<details");

      // Assert
      expect(html).toContain(">Question and answer</h2>");
      expect(html).toContain(SEALED);
      expect(technical).toMatch(/>Sealing key<\/dt><dd[^>]*>(<span[^>]*>)+pk_00000000000000a1</);
      expect(html).not.toContain(">Question</h2>");
      expect(html).not.toContain(">Answer</h2>");
    });
  });

  describe("a sealed event names its tools without arguments", () => {
    it("givenASealedEvent_whenRendered_thenEachCallByItsNameAndRefusedWhereItHasAnError", () => {
      // Arrange / Act
      const html = view(intact, sealedDetail);

      // Assert
      expect(html).toContain("Each call the model made. Its arguments are sealed.");
      expect(html).toContain(">read_my_records</td>");
      expect(html).toContain(">read_records (refused)</td>");
      expect(html).not.toContain("read_my_records (refused)");
      expect(html).not.toContain("read_my_records(");
    });
  });

  describe("a clear event shows its text as before", () => {
    it.each([
      ["StoredBeforeSealing", detail],
      ["MarkedClear", { ...detail, event: { ...detail.event, text: "clear" as const } }],
    ])("givenAClearEvent_%s_whenRendered_thenItsQuestionAnswerAndCallWithItsArguments", (_, d) => {
      // Arrange / Act
      const html = view(intact, d);

      // Assert
      expect(html).toContain(">Question</h2>");
      expect(html).toContain("What is my gross salary?");
      expect(html).toContain(">Answer</h2>");
      expect(html).toContain("Your gross salary is ");
      expect(html).toContain("Each call the model made, with the arguments it ran with.");
      expect(html).toContain(">read_my_records(entity: hr.compensation)</td>");
      expect(html).not.toContain("Question and answer");
      expect(html).not.toContain("Sealing key");
    });
  });

  it("givenAGroundedAnswer_whenRendered_thenEachFigureQuoteAndTableCarriesItsMarker", () => {
    // Arrange / Act
    const html = view();

    // Assert
    expect(html).toContain("What is my gross salary?");
    expect(html).toContain('aria-label="78,000 EUR, sourced from hr.compensation"');
    expect(html).toContain("hr.compensation · gross_salary · 3");
    expect(html).toContain('aria-label="2026, unsourced"');
    expect(html).toContain('aria-label="Quoted from Pay policy · Salary"');
    expect(html).toContain("<q>paid in twelve parts</q>");
    expect(html).toContain("From read_my_records(entity: hr.compensation)");
  });

  it("givenTheEvent_whenRendered_thenToolsVerdictsTokensAndModelShow", () => {
    // Arrange / Act
    const html = view();

    // Assert
    expect(html).toContain("read_my_records(entity: hr.compensation)");
    expect(html).toContain("FigureVerifier: PASS");
    expect(html).toContain("ollama/qwen3.6:27b-q4_K_M");
    expect(html).toContain("1,840 / 212");
    expect(html).toContain("6.1 s");
  });

  it("givenTheEvent_whenRendered_thenItsIdsAndHashesSitInAClosedTechnicalDetailsPanel", () => {
    // Arrange / Act
    const html = view();
    const [shown, technical] = html.split("<details");

    // Assert
    expect(shown).toContain("Unchanged since it was recorded");
    expect(shown).not.toContain(detail.hash);
    expect(shown).not.toContain("Rows hash");
    expect(technical).not.toMatch(/^[^>]*\sopen/);
    expect(technical).toContain("Technical details");
    for (const value of [
      detail.hash,
      detail.event.client,
      detail.event.trace_id,
      "read_my_records: 5c1e9b0a4d7f",
    ]) {
      expect(technical).toContain(value);
    }
  });

  it.each([
    [intact, "Intact: 1,042 events, 1 to 1042", "text-ok"],
    [broken, "Broken at event 517", "text-error"],
  ])("givenTheChain_whenRendered_thenItsStatus %#", (chain, line, tone) => {
    // Arrange / Act
    const html = view(chain);

    // Assert
    expect(html).toContain(line);
    expect(html).toContain(tone);
  });

  it("givenARefusal_whenRendered_thenNothingAnsweredAndNoTool", () => {
    // Arrange
    const refusal = {
      ...detail,
      event: {
        ...detail.event,
        event: "refusal" as const,
        outcome: "refused" as const,
        reason: "role",
        answer: null,
        grounding: null,
        tools: [],
        model: null,
      },
    };

    // Act
    const html = view(intact, refusal);

    // Assert
    expect(html).toContain("Nothing was answered: refused · no listed role.");
    expect(html).toContain("No tool was called.");
  });
});

describe("a gateway's lines in the list", () => {
  it("givenAGatewaysTwoLines_whenListed_thenEachReadsRequestOrAnswerWithItsModel", () => {
    // Arrange / Act
    const html = table([gatewayAnswerSummary, gatewayRequestSummary]);

    // Assert
    expect(html).toContain(">Answer · qwen · Answered</td>");
    expect(html).toContain(">Request · qwen</td>");
    expect(html).toContain('href="/audit/2002"');
    expect(html).toContain('href="/audit/2001"');
    expect(html).toContain("214 / 38");
  });

  it("givenAGatewaysLinesReadWithinAnOpening_whenListed_thenTheirQuestionCellsHoldNone", () => {
    // Arrange: the list's summary serves a covered gateway line's status alone, as it has no question
    const opened = { status: "opened" as const };
    const rows = [
      { ...gatewayAnswerSummary, opened },
      { ...gatewayRequestSummary, opened },
    ];

    // Act
    const html = table(rows, 12);

    // Assert
    expect(html).toContain(">Question<");
    expect(html.match(/text-ink-tertiary[^>]*>—<\/td>/g)).toHaveLength(2);
    expect(html).toContain('href="/audit/2001?opening=12"');
  });
});

describe("a gateway line's page", () => {
  const GATEWAY_REQUEST_SEALED =
    "Sealed with the asker's key. The request is read only within an approved opening.";
  const GATEWAY_ANSWER_SEALED =
    "Sealed with the asker's key. The answer is read only within an approved opening.";
  const answerFound: Pair = gatewayAnswerSummary;

  it("givenASealedRequestLine_whenRendered_thenItsReadablePartTheSealedSentenceAndItsAnswer", () => {
    // Arrange / Act
    const html = read(view(intact, gatewayRequestDetail, answerFound));

    // Assert
    expect(html).toContain(">Request</h2>");
    expect(html).toContain(GATEWAY_REQUEST_SEALED);
    expect(html).toMatch(/>Asserted by<\/dt><dd[^>]*>(<span[^>]*>)+reporting</);
    expect(html).toContain("qwen · ollama/qwen3.6:27b-q4_K_M");
    expect(html).toMatch(/>Messages<\/dt><dd[^>]*>2</);
    expect(html).toContain("485 bytes");
    expect(html).toContain('href="/audit/2002"');
    expect(html).toContain("Event 2002 · Answered");
    expect(html).not.toContain(">Tools</h2>");
    expect(html).not.toContain("Question and answer");
  });

  it("givenARequestLineWhoseTraceHoldsNoAnswer_whenRendered_thenNoAnswerRecorded", () => {
    // Arrange / Act
    const html = view(intact, gatewayRequestDetail, null);

    // Assert
    expect(html).toMatch(/>Answer<\/dt><dd[^>]*>(<span[^>]*>)*No answer recorded</);
  });

  it.each<[string, Pair | undefined, string]>([
    ["StillBeingLookedFor", undefined, "Looking for it…"],
    ["NotLookedUp", "failed", "Could not be looked up."],
  ])("givenAPair_%s_whenRendered_thenSaysSoAndNotNoAnswer", (_, pair, said) => {
    // Arrange / Act
    const html = view(intact, gatewayRequestDetail, pair);

    // Assert
    expect(html).toContain(said);
    expect(html).not.toContain("No answer recorded");
  });

  it("givenASealedAnswerLine_whenRendered_thenItsOutcomeStatusTokensAndItsRequest", () => {
    // Arrange / Act
    const html = read(view(intact, gatewayAnswerDetail, gatewayRequestSummary));

    // Assert
    expect(html).toContain(">Answer</h2>");
    expect(html).toContain(GATEWAY_ANSWER_SEALED);
    expect(html).toMatch(/>Outcome<\/dt><dd[^>]*>Answered</);
    expect(html).toMatch(/>Status<\/dt><dd[^>]*>200</);
    expect(html).toContain("214 / 38");
    expect(html).toContain("1.7 s");
    expect(html).toContain('href="/audit/2001"');
  });

  it("givenARequestLineWithinItsOpening_whenRendered_thenTheRequestAsTheClientSentIt", () => {
    // Arrange / Act
    const html = read(view(intact, openedGatewayRequest, answerFound));

    // Assert
    expect(html).toContain(">Request</h2>");
    expect(html).toContain("Which meeting room is free on Friday afternoon?");
    expect(html).toContain("&quot;tool_choice&quot;: &quot;auto&quot;");
    expect(html).not.toContain(GATEWAY_REQUEST_SEALED);
  });

  it("givenAnAnswerLineWithinItsOpening_whenRendered_thenTheAssistantsMessageAsDelivered", () => {
    // Arrange / Act: the opened answer is an object, which React cannot print as text
    const html = read(view(intact, openedGatewayAnswer, gatewayRequestSummary));

    // Assert
    expect(html).toContain(">Answer</h2>");
    expect(html).toContain(gatewayAnswer.content);
    expect(html).toContain("find_free_rooms");
    expect(html).not.toContain(GATEWAY_ANSWER_SEALED);
  });

  it("givenAGatewayLineItsOpeningCannotOpen_whenRendered_thenTheUnreadableSentence", () => {
    // Arrange
    const unreadable: AuditDetail = { ...gatewayRequestDetail, opened: { status: "unreadable" } };

    // Act
    const html = read(view(intact, unreadable, answerFound));

    // Assert
    expect(html).toContain(UNREADABLE);
    expect(html).not.toContain(gatewayRequest.messages[1].content);
  });

  it("givenALineStoredInClear_whenRendered_thenItsRequestInPlace", () => {
    // Arrange: a development install keeps its lines in clear
    const clear: AuditDetail = {
      ...gatewayRequestDetail,
      event: {
        ...gatewayRequestDetail.event,
        text: "clear",
        sealed: undefined,
        request: gatewayRequest,
      },
    };

    // Act
    const html = read(view(intact, clear, answerFound));

    // Assert
    expect(html).toContain("Which meeting room is free on Friday afternoon?");
    expect(html).not.toContain("Sealing key");
    expect(html).not.toContain(GATEWAY_REQUEST_SEALED);
    expect(html).not.toContain("Request opening");
  });

  it("givenAnAnswerLineStoredInClear_whenRendered_thenTheAssistantsMessageInPlace", () => {
    // Arrange: a development install's gateway writes its answer line in clear too
    const clear: AuditDetail = {
      ...gatewayAnswerDetail,
      event: {
        ...gatewayAnswerDetail.event,
        text: "clear",
        sealed: undefined,
        answer: gatewayAnswer,
      },
    };

    // Act
    const html = read(view(intact, clear, gatewayRequestSummary));

    // Assert: the message as delivered, its tool call among it, and nothing said of a seal
    expect(html).toContain(">Answer</h2>");
    expect(html).toContain(gatewayAnswer.content);
    expect(html).toContain("find_free_rooms");
    expect(html).not.toContain(GATEWAY_ANSWER_SEALED);
    expect(html).not.toContain("Sealing key");
  });

  it("givenAGatewayLine_whenRendered_thenItsTechnicalDetailsHoldItsHashTraceAndKey", () => {
    // Arrange / Act
    const [, technical] = view(intact, gatewayAnswerDetail, gatewayRequestSummary).split(
      "<details",
    );

    // Assert
    expect(technical).toContain(gatewayAnswerDetail.hash);
    expect(technical).toContain("9f2c4e6a8b0d4f1e3a5c7e9b1d3f5a7c");
    expect(technical).toContain("pk_00000000000000a1");
    // A gateway runs no governed query: no tool entry, so no rows hash, rules or fingerprint
    expect(technical).not.toContain("Rows hashes");
    expect(technical).not.toContain(">Rules<");
    expect(technical).not.toContain("Obligations hashes");
  });
});

describe("an event lists each call's rules and its obligations hash, and none for a failed call", () => {
  it("givenACompletedAndAFailedCall_whenRendered_thenOnlyTheCompletedOneHasEntries", () => {
    // Arrange
    const failed = {
      name: "read_records",
      data_source: "hr",
      rows: null,
      rule_version: null,
      sql_hash: null,
      rows_hash: null,
      rules: null,
      obligations_hash: null,
      error: "unreachable" as const,
    };
    const both: AuditDetail = {
      ...detail,
      event: { ...detail.event, tools: [...detail.event.tools, failed] },
    };

    // Act
    const html = view(intact, both);
    const [, technical] = html.split("<details");
    const rules = technical.split(">Rules</dt>")[1].split("</dd>")[0];
    const hashes = technical.split(">Obligations hashes</dt>")[1].split("</dd>")[0];

    // Assert
    expect(rules).toContain("read_my_records: own_records, hide_salary_band");
    expect(rules).not.toContain("read_records");
    expect(hashes).toContain(
      "read_my_records: a41f0c7e2b9d8365f1e0a7c4b2d9e8f61357a0c4e2b9d8f7615a3c0e9b8d7f2a",
    );
    expect(hashes).not.toContain("read_records");
  });

  it("givenACallThatMatchedNoRule_whenRendered_thenItsRulesAreNoneAndItHasNoHash", () => {
    // Arrange
    const [first] = detail.event.tools;
    const quiet: AuditDetail = {
      ...detail,
      event: { ...detail.event, tools: [{ ...first, rules: [], obligations_hash: "" }] },
    };

    // Act
    const [, technical] = view(intact, quiet).split("<details");
    const rules = technical.split(">Rules</dt>")[1].split("</dd>")[0];
    const hashes = technical.split(">Obligations hashes</dt>")[1].split("</dd>")[0];

    // Assert
    expect(rules).toContain("read_my_records: none");
    expect(hashes).toContain(">none<");
  });

  it("givenALineWrittenBeforeBothFields_whenRendered_thenBothRowsAreNone", () => {
    // Arrange
    const old: AuditDetail = {
      ...detail,
      event: {
        ...detail.event,
        tools: detail.event.tools.map((t) => ({
          ...t,
          rules: undefined,
          obligations_hash: undefined,
        })),
      },
    };

    // Act
    const [, technical] = view(intact, old).split("<details");

    // Assert
    expect(technical.split(">Rules</dt>")[1].split("</dd>")[0]).toContain(">none<");
    expect(technical.split(">Obligations hashes</dt>")[1].split("</dd>")[0]).toContain(">none<");
  });
});
