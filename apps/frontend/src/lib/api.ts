import {
  ApiError,
  Unauthorized,
  Unreachable,
  authHeaders,
  errorMessage,
  expectOk,
} from "@aisolate/ui";
import { forgetAndLogin } from "./auth";
import { reportDown } from "./connection";
import { env } from "./env";
import {
  type AuditDetail,
  type AuditFilters,
  type AuditPage,
  type ChainStatus,
  type DataError,
  type TextMode,
  type ExportFormat,
  type GatewayLine,
  eventsQuery,
} from "./audit";
import { type Charts, type MetricsFilters, metricsQuery } from "./metrics";
import type { MonitoringViews } from "./monitoring";
import {
  type Opening,
  type OpeningForm,
  type OpeningRecordPage,
  type OpeningState,
  type OpeningsChain,
  type OpeningsPage,
  type OpeningsView,
  linesQuery,
} from "./openings";
import { type TraceDetail, type TraceFilters, type TracePage, tracesQuery } from "./trace";
import type {
  Airlock,
  AirlockForm,
  AirlockVersion,
  BuildForm,
  BuildSpace,
  BuiltState,
  BuiltVersion,
  ConversationStats,
  Counts,
  DataSource,
  DataSourceInput,
  Global,
  LendingEvent,
  LendingOverview,
  Llm,
  LlmInput,
  OpenedVersion,
  Space,
  SpaceForm,
  ToolServerInput,
  VersionEvent,
  VersionInput,
} from "./types";

type Method = "GET" | "POST" | "PUT" | "DELETE";

// False after a create or save the cluster did not take yet; without a cluster nothing is to take.
let applied = true;
/** Whether the last create or save is in effect: its answer's `AIsolate-Cluster` is not "not applied". */
export const clusterTookLastWrite = () => applied;

// A write the cluster did not take says why when the pages have words for it, whoever wrote.
let reason: string | null = null;
/**
 * Why the cluster did not take the last write, by the backend's word (`AIsolate-Cluster-Reason`):
 * `definition-drops-draft` when it would not keep a draft to its testers. Null for any other.
 */
export const clusterReasonOfLastWrite = () => reason;

/** A call to the AIsolate control API with the user's token; JSON unless `headers` say otherwise. */
async function send(
  token: string,
  method: Method,
  path: string,
  body?: unknown,
  headers: Record<string, string> = {},
) {
  const res = await expectOk(
    await fetch(`${env.aisolateUrl}/v1${path}`, {
      method,
      headers: {
        ...authHeaders(token),
        ...(body === undefined ? {} : { "Content-Type": "application/json" }),
        ...headers,
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    }).catch(unreachable),
  );
  // A reveal is a POST that changes nothing the cluster must take; its answer must not reset the flag.
  if (method !== "GET" && !path.startsWith("/credentials/")) {
    applied = res.headers.get("AIsolate-Cluster") !== "not applied";
    reason = res.headers.get("AIsolate-Cluster-Reason");
  }
  return res;
}

const call = async <T>(
  token: string,
  method: Method,
  path: string,
  body?: unknown,
  headers?: Record<string, string>,
) => (await (await send(token, method, path, body, headers)).json()) as T;

/**
 * What a save's form was read at, the `updated_at` of a space, an airlock or a version: the
 * backend refuses the save when another came between, rather than undo it.
 */
const ifMatch = (readAt: string) => ({ "If-Match": `"${readAt}"` });

/** A refused connection rejects the fetch with "Failed to fetch"; nobody can act on that sentence. */
function unreachable(): never {
  throw new Unreachable(
    typeof navigator !== "undefined" && navigator.onLine === false ? "offline" : "server",
  );
}

const space = (id: string) => `/spaces/${encodeURIComponent(id)}`;
const airlock = (spaceId: string, id: string) =>
  `${space(spaceId)}/airlocks/${encodeURIComponent(id)}`;
const version = (spaceId: string, airlockId: string, name: string) =>
  `${airlock(spaceId, airlockId)}/versions/${encodeURIComponent(name)}`;
const llm = (id: string) => `/llms/${encodeURIComponent(id)}`;
const dataSource = (id: string) => `/data-sources/${encodeURIComponent(id)}`;
const building = (spaceId: string) => `${space(spaceId)}/build`;
// An opening's id is a number; a page has it from its path, as text.
const openingPath = (id: number | string) => `/audit/openings/${encodeURIComponent(id)}`;
const built = (spaceId: string, airlockId: string, name: string) =>
  `${building(spaceId)}/versions/${encodeURIComponent(airlockId)}/${encodeURIComponent(name)}`;

/** The filters that are set, as a query: `?airlock=hr&state=draft`, or "" when none is. */
function filtersQuery(filters: Record<string, string | number | null | undefined>): string {
  const q = new URLSearchParams();
  for (const [key, value] of Object.entries(filters)) {
    if (value !== undefined && value !== null && value !== "") q.set(key, String(value));
  }
  return q.size ? `?${q}` : "";
}

/** A requester's end of their opening: it sends no body. */
const end = (verb: "withdraw" | "close") => (t: string, id: number | string) =>
  call<Opening>(t, "POST", `${openingPath(id)}/${verb}`);

/** A step of a built version that sends no body. */
const step =
  (verb: "stop" | "restart" | "withdraw") =>
  (t: string, spaceId: string, airlockId: string, name: string) =>
    call<BuiltVersion>(t, "POST", `${built(spaceId, airlockId, name)}/${verb}`);

/**
 * A data source row as a save sends it: trimmed, a credential only when typed. Typed credentials
 * make a new Secret; without them the row names its stored Secret, which keeps it.
 */
function dataSourceBody(row: DataSourceInput): Partial<DataSourceInput> {
  const username = row.username?.trim() ?? "";
  const password = row.password ?? "";
  const body: Partial<DataSourceInput> = { id: row.id.trim(), url: row.url.trim() };
  if (username) body.username = username;
  if (password) body.password = password;
  if (!username && !password && row.secret_ref) body.secret_ref = row.secret_ref;
  return body;
}

/** A model row as a save sends it, as dataSourceBody does: its API key only when typed. */
function llmBody(row: LlmInput): LlmInput {
  const body: LlmInput = { id: row.id, provider: row.provider, url: row.url, model: row.model };
  if (row.provider === "bedrock") {
    // Two keys, together: a Bedrock model has no API key.
    const accessKeyId = row.access_key_id?.trim() ?? "";
    const secretAccessKey = row.secret_access_key?.trim() ?? "";
    if (accessKeyId || secretAccessKey) {
      body.access_key_id = accessKeyId;
      body.secret_access_key = secretAccessKey;
    } else if (row.secret_ref) body.secret_ref = row.secret_ref;
    return body;
  }
  const apiKey = row.api_key?.trim() ?? "";
  if (apiKey) body.api_key = apiKey;
  else if (row.secret_ref) body.secret_ref = row.secret_ref;
  return body;
}

/**
 * A tool server row as a save sends it, as dataSourceBody does: trimmed, a blank client id as none
 * (AIsolate's own client), and the client's secret only when typed. A typed secret makes a new
 * Secret, so it travels alone; without one the row names its stored Secret, which keeps it.
 */
function toolServerBody(row: ToolServerInput): Partial<ToolServerInput> {
  const body: Partial<ToolServerInput> = {
    id: row.id.trim(),
    url: row.url.trim(),
    audience: row.audience.trim(),
    client_id: row.client_id?.trim() || null,
  };
  // Trimmed as a model's API key is: no identity provider's secret starts or ends with a space,
  // and one pasted with a newline would fail every exchange.
  const secret = row.client_secret?.trim() ?? "";
  if (secret) body.client_secret = secret;
  else if (row.secret_ref) body.secret_ref = row.secret_ref;
  return body;
}

/** An audit export's body and the name the backend gives it; a stand-in when the header is not exposed. */
async function file(res: Response, format: ExportFormat) {
  const named = /filename="?([^";]+)/.exec(res.headers.get("Content-Disposition") ?? "");
  const filename = named?.[1] ?? `aisolate-audit.${format}`;
  return { blob: await res.blob(), filename };
}

/** A space or airlock save: the form, its rows as llmBody and dataSourceBody send them. */
const bodyOf = <T extends { llms: LlmInput[]; data_sources: DataSourceInput[] }>(form: T) => ({
  ...form,
  llms: form.llms.map(llmBody),
  data_sources: form.data_sources.map(dataSourceBody),
});

/** An airlock save: a space's, and its tool servers as toolServerBody sends them. */
const airlockBody = (form: AirlockForm) => ({
  ...bodyOf(form),
  tool_servers: form.tool_servers.map(toolServerBody),
});

/** A version save: the form as the version page read it; its models go through llmBody too. */
const versionBody = (form: VersionInput) => ({ ...form, llms: form.llms.map(llmBody) });

/** Rows in a page of the lending record at most; mirrors the backend's page, which a full page reaches. */
export const LENDING_PAGE = 500;

export const api = {
  /** AIsolate's own, which every space sees: an admin changes them, a developer of any space reads them. */
  llms: {
    list: (t: string) => call<Global<Llm>[]>(t, "GET", "/llms"),
    create: (t: string, row: LlmInput) => call<Global<Llm>>(t, "POST", "/llms", llmBody(row)),
    /** The id is fixed; the rest changes. */
    update: (t: string, row: LlmInput, readAt: string) =>
      call<Global<Llm>>(t, "PUT", llm(row.id), llmBody(row), ifMatch(readAt)),
    remove: (t: string, id: string) => send(t, "DELETE", llm(id)),
  },
  dataSources: {
    list: (t: string) => call<Global<DataSource>[]>(t, "GET", "/data-sources"),
    create: (t: string, row: DataSourceInput) =>
      call<Global<DataSource>>(t, "POST", "/data-sources", dataSourceBody(row)),
    update: (t: string, row: DataSourceInput, readAt: string) =>
      call<Global<DataSource>>(t, "PUT", dataSource(row.id), dataSourceBody(row), ifMatch(readAt)),
    remove: (t: string, id: string) => send(t, "DELETE", dataSource(id)),
  },
  audit: {
    /** Whether the install seals audit text; for anyone signed in. */
    text: (t: string) => call<{ text: TextMode }>(t, "GET", "/audit/text"),
    /** A page of the audit lines, newest first; `cursor` is the page before's `next_cursor`. */
    events: (t: string, filters: AuditFilters, now: number, cursor?: string | null) =>
      call<AuditPage>(t, "GET", `/audit/events${eventsQuery(filters, now, cursor)}`),
    /** Within an opening of the caller's that covers it, its text comes in `opened`. */
    event: (t: string, id: string, opening?: number | string) =>
      call<AuditDetail>(
        t,
        "GET",
        `/audit/events/${encodeURIComponent(id)}${filtersQuery({ opening })}`,
      ),
    /**
     * The lines of a gateway line's trace, of its airlock and version: its two lines, or its request
     * line alone when the pod stopped mid-call. The line names its trace.
     */
    trace: (t: string, e: GatewayLine) =>
      call<AuditPage>(
        t,
        "GET",
        `/audit/events?${new URLSearchParams({
          trace_id: e.trace_id ?? "",
          space: e.space,
          airlock: e.airlock,
          ...(e.version && { version: e.version }),
        })}`,
      ),
    /** A page of exactly the opening's lines, newest first, those it covers with their text. */
    lines: (t: string, opening: Opening, cursor?: string | null) => {
      const q = linesQuery(opening);
      if (cursor) q.set("cursor", cursor);
      return call<AuditPage>(t, "GET", `/audit/events?${q}`);
    },
    /**
     * One event alone, as one file named by the backend; with its text within an opening of the
     * caller's that covers it.
     */
    exportEvent: async (t: string, id: string, format: ExportFormat, opening?: number | string) =>
      file(
        await send(
          t,
          "GET",
          `/audit/events/${encodeURIComponent(id)}/export${filtersQuery({ format, opening })}`,
          undefined,
          { Accept: "*/*" },
        ),
        format,
      ),
    /**
     * Exactly the opening's lines as one file, those it covers with their text: one read, on the
     * opening's record.
     */
    exportLines: async (t: string, opening: Opening, format: ExportFormat) =>
      file(
        await send(
          t,
          "GET",
          `/audit/export?${new URLSearchParams([["format", format], ...linesQuery(opening)])}`,
          undefined,
          { Accept: "*/*" },
        ),
        format,
      ),
    verify: (t: string, space: string, airlock: string) =>
      call<ChainStatus>(t, "GET", `/audit/verify?${new URLSearchParams({ space, airlock })}`),
    /** The data source the airlock's (or the version's) newest tool call could not read; null when it read them. */
    dataError: async (t: string, space: string, airlock: string, version?: string) =>
      (
        await call<{ data_error: DataError | null }>(
          t,
          "GET",
          `/audit/data-error?${new URLSearchParams({ space, airlock, ...(version && { version }) })}`,
        )
      ).data_error,
  },
  /**
   * The openings of a person's audit text. Which steps a caller may take is the backend's to
   * decide: an approver never decides their own request, a requester ends only their own.
   */
  openings: {
    /** Newest first; `cursor` is the page before's `next_cursor`. */
    list: (
      t: string,
      filters: {
        view?: OpeningsView;
        state?: OpeningState;
        cursor?: string | null;
        limit?: number;
      } = {},
    ) => call<OpeningsPage>(t, "GET", `/audit/openings${filtersQuery(filters)}`),
    get: (t: string, id: number | string) => call<Opening>(t, "GET", openingPath(id)),
    /** A blank space or airlock is every one, as the backend reads it. */
    request: (t: string, form: OpeningForm) => call<Opening>(t, "POST", "/audit/openings", form),
    /** The note may be "". */
    approve: (t: string, id: number | string, note: string) =>
      call<Opening>(t, "POST", `${openingPath(id)}/approve`, { note }),
    /** The note, telling the requester why, is required. */
    deny: (t: string, id: number | string, note: string) =>
      call<Opening>(t, "POST", `${openingPath(id)}/deny`, { note }),
    withdraw: end("withdraw"),
    close: end("close"),
    /**
     * The record, of one opening or of all, newest first: `before`, the page before's
     * `next_cursor`, pages on.
     */
    events: (t: string, filters: { opening?: number | string; before?: string | null } = {}) =>
      call<OpeningRecordPage>(t, "GET", `/audit/openings/events${filtersQuery(filters)}`),
    verify: (t: string) => call<OpeningsChain>(t, "GET", "/audit/openings/verify"),
  },
  /** Which of Monitoring's views the install has; 403 for whom Monitoring is not. */
  monitoring: (t: string) => call<MonitoringViews>(t, "GET", "/monitoring"),
  /** Monitoring's charts over the period, the caller's spaces alone. */
  metrics: (t: string, filters: MetricsFilters) =>
    call<Charts>(t, "GET", `/metrics${metricsQuery(filters)}`),
  traces: {
    /** A page of the exchanges, newest first; the period counts back from `now`. */
    list: (t: string, filters: TraceFilters, now: number, cursor?: string | null) =>
      call<TracePage>(t, "GET", `/traces${tracesQuery(filters, now, cursor)}`),
    get: (t: string, traceId: string) =>
      call<TraceDetail>(t, "GET", `/traces/${encodeURIComponent(traceId)}`),
  },
  spaces: {
    list: (t: string) => call<Space[]>(t, "GET", "/spaces"),
    get: (t: string, id: string) => call<Space>(t, "GET", space(id)),
    // No id on create: the backend takes the name's slug; JSON leaves the undefined key out.
    create: (t: string, form: SpaceForm) =>
      call<Space>(t, "POST", "/spaces", { ...bodyOf(form), id: undefined }),
    update: (t: string, form: SpaceForm, readAt: string) =>
      call<Space>(t, "PUT", space(form.id), bodyOf(form), ifMatch(readAt)),
  },
  airlocks: {
    list: (t: string, spaceId: string) => call<Airlock[]>(t, "GET", `${space(spaceId)}/airlocks`),
    get: (t: string, spaceId: string, id: string) => call<Airlock>(t, "GET", airlock(spaceId, id)),
    /** How many conversations it holds, of how many people: numbers alone. */
    conversationStats: (t: string, spaceId: string, id: string) =>
      call<ConversationStats>(t, "GET", `${airlock(spaceId, id)}/conversations/stats`),
    /** Its versions come from `aisolate deploy`, or from its page. */
    create: (t: string, spaceId: string, form: AirlockForm) =>
      call<Airlock>(t, "POST", `${space(spaceId)}/airlocks`, {
        ...airlockBody(form),
        id: undefined,
      }),
    update: (t: string, spaceId: string, form: AirlockForm, readAt: string) =>
      call<Airlock>(t, "PUT", airlock(spaceId, form.id), airlockBody(form), ifMatch(readAt)),
  },
  /**
   * What an airlock lends, read by the admin, the auditor and a developer of its space; its block
   * itself is the airlock's `lending`, saved with the airlock.
   */
  lending: {
    /** The block, its borrowers and their versions' models, the calls by day, and the moves. */
    get: (t: string, spaceId: string, airlockId: string) =>
      call<LendingOverview>(t, "GET", `${airlock(spaceId, airlockId)}/lending`),
    /** The record, newest first, at most {@link LENDING_PAGE} rows: `before`, the oldest row's id, pages on. */
    events: (t: string, spaceId: string, airlockId: string, before?: number) =>
      call<LendingEvent[]>(
        t,
        "GET",
        `${airlock(spaceId, airlockId)}/lending/events${filtersQuery({ before })}`,
      ),
  },
  versions: {
    list: (t: string, spaceId: string, airlockId: string) =>
      call<AirlockVersion[]>(t, "GET", `${airlock(spaceId, airlockId)}/versions`),
    get: (t: string, spaceId: string, airlockId: string, name: string) =>
      call<AirlockVersion>(t, "GET", version(spaceId, airlockId, name)),
    /** Its code, stages and prompt come from `aisolate deploy`; the name and the LLM are typed. */
    create: (t: string, spaceId: string, airlockId: string, form: VersionInput) =>
      call<AirlockVersion>(t, "POST", `${airlock(spaceId, airlockId)}/versions`, versionBody(form)),
    /** By the name it was created with; a version keeps it. */
    update: (t: string, spaceId: string, airlockId: string, form: VersionInput, readAt: string) =>
      call<AirlockVersion>(
        t,
        "PUT",
        version(spaceId, airlockId, form.version),
        versionBody(form),
        ifMatch(readAt),
      ),
    /**
     * Opens a deployed version for building, or closes it: a switch, not a save. It names no
     * `updated_at`, since setting it twice is setting it once, and counts no revision.
     */
    setOpened: (t: string, spaceId: string, airlockId: string, name: string, opened: boolean) =>
      call<AirlockVersion>(t, "PUT", `${version(spaceId, airlockId, name)}/opened`, { opened }),
  },
  /**
   * The building pages', all a builder who is no developer reaches. Which built versions a caller
   * reads and moves is the backend's to decide, by who built each.
   */
  build: {
    /** The spaces the caller builds in and their role in each: every space for the admin. */
    spaces: (t: string) => call<BuildSpace[]>(t, "GET", "/build/spaces"),
    opened: (t: string, spaceId: string) =>
      call<OpenedVersion[]>(t, "GET", `${building(spaceId)}/opened`),
    /** All to its developers, their own to a builder; of one airlock or one state when asked. */
    list: (t: string, spaceId: string, filters: { airlock?: string; state?: BuiltState } = {}) =>
      call<BuiltVersion[]>(t, "GET", `${building(spaceId)}/versions${filtersQuery(filters)}`),
    get: (t: string, spaceId: string, airlockId: string, name: string) =>
      call<BuiltVersion>(t, "GET", built(spaceId, airlockId, name)),
    /** A draft; the caller is its builder and its first tester. */
    create: (t: string, spaceId: string, form: BuildForm) =>
      call<BuiltVersion>(t, "POST", `${building(spaceId)}/versions`, form),
    /** By the name it was created with, as its form was read. */
    save: (t: string, spaceId: string, form: BuildForm, readAt: string) =>
      call<BuiltVersion>(
        t,
        "PUT",
        built(spaceId, form.airlock_id, form.version),
        form,
        ifMatch(readAt),
      ),
    /** Asks for its publication; the note, for the reviewer, may be "". */
    ask: (t: string, spaceId: string, airlockId: string, name: string, note: string) =>
      call<BuiltVersion>(t, "POST", `${built(spaceId, airlockId, name)}/ask`, { note }),
    stop: step("stop"),
    restart: step("restart"),
    withdraw: step("withdraw"),
    /**
     * Publishes it as the reviewer read it: an approval names the save it approves, so the backend
     * refuses it once its builder saved since.
     */
    approve: (t: string, spaceId: string, airlockId: string, name: string, readAt: string) =>
      call<BuiltVersion>(
        t,
        "POST",
        `${built(spaceId, airlockId, name)}/approve`,
        undefined,
        ifMatch(readAt),
      ),
    /** Returns it to its builder as a draft; the note, saying why, is required. */
    refuse: (t: string, spaceId: string, airlockId: string, name: string, note: string) =>
      call<BuiltVersion>(t, "POST", `${built(spaceId, airlockId, name)}/refuse`, { note }),
    counts: (t: string, spaceId: string, airlockId: string, name: string) =>
      call<Counts>(t, "GET", `${built(spaceId, airlockId, name)}/counts`),
    /** The record, newest first and 500 rows at most: `before`, the oldest row's id, pages on. */
    events: (
      t: string,
      spaceId: string,
      filters: { airlock?: string; version?: string; before?: number } = {},
    ) => call<VersionEvent[]>(t, "GET", `${building(spaceId)}/events${filtersQuery(filters)}`),
  },
  credentials: {
    // The values stay in the component that asked, never in a cache.
    reveal: (t: string, ref: string) =>
      call<{ values: Record<string, string> }>(
        t,
        "POST",
        `/credentials/${encodeURIComponent(ref)}/reveal`,
      ),
  },
};

/**
 * A read a page does without: null when it failed for any reason but a lost sign-in or an
 * unreachable backend, which go on to onApiError, to the sign-in and to the down page, rather than
 * leave a page that reads as if the backend had answered. A refusal, a server error and a 2xx body
 * that is not JSON (a SyntaxError) all read as null: a rethrown one would leave the page on its
 * skeleton with no message.
 */
export async function orNullWhenRefused<T>(read: Promise<T>): Promise<T | null> {
  try {
    return await read;
  } catch (e) {
    if (e instanceof Unauthorized || e instanceof Unreachable) throw e;
    return null;
  }
}

type Show = { banner: (message: string) => void; errors?: (errors: string[]) => void };

export const STALE = "Someone else changed this; reload to see their changes.";

/** A save refused because another came between since its form was read (see ifMatch). */
export const isStale = (e: ApiError) =>
  e.status === 412 || (e.status === 409 && e.errors.some((m) => /^(updated_at|revision):/.test(m)));

/**
 * What every page does with a failed call: a 401 restarts the sign-in, an unreachable backend takes
 * the whole UI over (no page works without it), a stale save asks for a reload, form errors go back
 * to the form when the page has one, anything else to the banner.
 */
export function onApiError(e: unknown, fallback: string, show: Show): void {
  if (e instanceof Unauthorized) {
    void forgetAndLogin();
    return;
  }
  if (e instanceof Unreachable) {
    reportDown(e.kind);
    return;
  }
  if (e instanceof ApiError && isStale(e)) {
    show.banner(STALE);
    return;
  }
  if (show.errors && e instanceof ApiError && e.errors.length > 0) {
    show.errors(e.errors);
    return;
  }
  show.banner(errorMessage(e, fallback));
}
