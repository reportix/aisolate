import {
  AlertIcon,
  ApiError,
  CheckIcon,
  ChevronRightIcon,
  EmptyRow,
  GroundedAnswer,
  Section,
  Table,
  Td,
  Th,
  Tr,
  Unauthorized,
  Unreachable,
  buttonClass,
  callLabel,
  cx,
} from "@aisolate/ui";
import Link from "next/link";
import type { ReactNode } from "react";
import { api } from "@/lib/api";
import {
  type AuditDetail,
  type AuditLine,
  type AuditSummary,
  type AuditTool,
  type ChainStatus,
  type GatewayLine,
  type Opened,
  chainLine,
  countOf,
  isDoorRefusal,
  isGatewayLine,
  isSurelyDoorRefusal,
  isSealed,
  outcomeLabel,
  outcomeOf,
  toolErrorLabel,
  tokens,
  utc,
} from "@/lib/audit";
import { number } from "@/lib/text";
import { DefinitionRow, Mono, MonoChips } from "./Definition";

const seconds = new Intl.NumberFormat("en", { maximumFractionDigits: 1 });

const SEALED =
  "Sealed with the asker's key. The question, the answer and each tool's arguments are read only within an approved opening.";

const UNREADABLE = "This line cannot be opened. Its readable part is shown; the record notes it.";

const WAITING = "Waiting for the key service: nothing is shown until it opens this person's key.";

const GATEWAY_SEALED = {
  gateway_request:
    "Sealed with the asker's key. The request is read only within an approved opening.",
  gateway_answer:
    "Sealed with the asker's key. The answer is read only within an approved opening.",
};

/** The note under a borrower's version: the borrowing pod states it and nothing proves it. */
const STATED = "version as the borrowing airlock states it";

type Side = { space?: string; airlock: string; version?: string };

/** The version is shown only with a non-empty space, an airlock and a version, all strings. The PDF export takes an empty space too, and prints `/<airlock>/<version>`. */
const versionShown = (s: Side): boolean =>
  typeof s.space === "string" &&
  s.space !== "" &&
  typeof s.airlock === "string" &&
  typeof s.version === "string";

/** `<space>/<airlock>/<version>` with a non-empty space, the airlock and the version, all strings; else the airlock with its space if any. */
const airlockOf = (s: Side): string =>
  `${s.space ? `${s.space}/` : ""}${s.airlock}${versionShown(s) ? `/${s.version}` : ""}`;

/**
 * A gateway line's other line, found by its trace id: the line's summary, null when its trace holds
 * none, "failed" when the list could not be read; undefined while it is looked for.
 */
export type Pair = AuditSummary | null | "failed";

type Props = {
  detail: AuditDetail;
  /** null while verify runs or when it failed: the chain section says so. */
  chain: ChainStatus | null;
  /** A gateway line's other line; undefined while it is looked for. */
  pair?: Pair;
  /** The opening the line was read within, which a link to its pair reads within too. */
  within?: string | null;
};

/**
 * One audit event as it was recorded: an airlock's exchange or refusal, or one of a gateway's two
 * lines. A sealed line's text is for the person who asked: one section says so in its place, unless
 * a read within an opening opened it, when it shows as a clear line's does; one that cannot be
 * opened says so instead. The ids and hashes that prove it sit in a closed Technical details panel:
 * an auditor opens it, a reader needs none.
 */
export function AuditEventView({ detail, chain, pair, within }: Props) {
  const { event } = detail;
  return isGatewayLine(event) ? (
    <GatewayEventView detail={detail} line={event} chain={chain} pair={pair} within={within} />
  ) : (
    <AirlockEventView detail={detail} line={event} chain={chain} />
  );
}

/**
 * An airlock's line: the question, the answer with its figures' provenance, the tools it called,
 * what it cost, and whether it is unchanged. A call at the door shows its call in place of the
 * question and the answer, and its arguments as an exchange's text.
 */
function AirlockEventView({
  detail: { opened, ...record },
  line: stored,
  chain,
}: Props & { line: AuditLine }) {
  // The text shown is the stored line's own, or what an opening opened of it: never another.
  const e = opened?.status === "opened" ? withOpened(stored, opened) : stored;
  const sealed = isSealed(stored) && opened?.status !== "opened";
  const toolCall = e.event === "tool_call";
  // A door request has no question: refused, it says where, in place of the question a chat refusal shows.
  const doorRefusal = isDoorRefusal(e);
  const call = e.tools[0];
  // A connector's line names its tool server, a string; any other value is read as no tool server.
  const connector = typeof e.tool_server === "string";
  // A call lent by a connector may return passages: the column then counts each call with its unit.
  const returned = e.tools.some(
    (t) => t.lender?.kind === "connector" || typeof t.passages === "number",
  );
  return (
    <>
      {toolCall ? (
        <Section title="Tool call">
          <dl className="divide-y divide-hairline">
            <DefinitionRow label="Tool">
              <Mono value={call?.name ?? ""} />
            </DefinitionRow>
            {e.borrower && (
              <DefinitionRow label="Lent to">
                <Mono value={airlockOf(e.borrower)} />
                {versionShown(e.borrower) && (
                  <span className="block text-xs text-ink-tertiary">{STATED}</span>
                )}
              </DefinitionRow>
            )}
            {connector && (
              <DefinitionRow label="Tool server">
                <Mono value={e.tool_server ?? ""} />
              </DefinitionRow>
            )}
            <DefinitionRow label="Data source">
              <Mono value={call?.data_source ?? ""} />
            </DefinitionRow>
            {/* A connector's call counts rows or passages with their unit, and says when it was cut */}
            <DefinitionRow label={connector ? "Returned" : "Rows"}>
              {(call && countOf(call)) ?? call?.rows ?? "—"}
            </DefinitionRow>
            <DefinitionRow label="Rule version">
              <Mono value={call?.rule_version ?? ""} />
            </DefinitionRow>
            {/* Its rules and fingerprint are in Technical details, per call, as an exchange's are */}
            <DefinitionRow label="Statement hash">
              <Mono value={call?.sql_hash ?? ""} />
            </DefinitionRow>
            <DefinitionRow label="Rows hash">
              <Mono value={call?.rows_hash ?? ""} />
            </DefinitionRow>
            {typeof call?.description_hash === "string" && (
              <DefinitionRow label="Tool description hash">
                <Mono value={call.description_hash} />
              </DefinitionRow>
            )}
            <DefinitionRow label="Error">
              <Mono
                value={call?.error ?? ""}
                from={call?.error ? toolErrorLabel(call.error) : undefined}
              />
            </DefinitionRow>
            {/* A call's text is its arguments: shown as an opened exchange shows its question */}
            {!sealed && (
              <DefinitionRow label="Arguments">
                <Mono value={call?.args ? JSON.stringify(call.args) : ""} none="none recorded" />
              </DefinitionRow>
            )}
          </dl>
          {sealed && (
            <p className="px-4 py-3 text-sm text-ink-secondary">
              {opened?.status === "unreadable" ? UNREADABLE : "Arguments: sealed"}
            </p>
          )}
        </Section>
      ) : doorRefusal ? (
        <Section title="Request">
          <p className="px-4 py-3 text-sm leading-7 text-ink-secondary">
            {e.borrower
              ? // The lending entry refuses on its own: the door of the airlock that lends is not the borrower's.
                `Refused at the lending entry, not at the door, for a call from ${airlockOf(e.borrower)}${versionShown(e.borrower) ? ` (${STATED})` : ""}`
              : isSurelyDoorRefusal(e)
                ? "Refused at the tools' door"
                : "Refused at the tools' door or at a gateway: a refusal of either names no question and no call"}
          </p>
          {opened?.status === "unreadable" && (
            <p className="px-4 pb-3 text-sm leading-7 text-ink-secondary">{UNREADABLE}</p>
          )}
        </Section>
      ) : sealed ? (
        <Section title="Question and answer">
          <p className="px-4 py-3 text-sm leading-7 text-ink-secondary">
            {opened?.status === "unreadable" ? UNREADABLE : SEALED}
          </p>
        </Section>
      ) : (
        <>
          <Section title="Question">
            <p className="px-4 py-3 text-sm leading-7 whitespace-pre-line">
              {e.question || <Quiet>No question was recorded.</Quiet>}
            </p>
          </Section>
          <Section title="Answer">
            <div className="px-4 py-3">
              {e.grounding ? (
                <GroundedAnswer grounding={e.grounding} />
              ) : e.answer ? (
                <p className="text-sm leading-7 whitespace-pre-line">{e.answer}</p>
              ) : (
                <Quiet>{`Nothing was answered: ${outcomeLabel(e).toLowerCase()}.`}</Quiet>
              )}
            </div>
          </Section>
        </>
      )}
      {!toolCall && (
        <Section
          title="Tools"
          description={
            // No model asks at the door, and a refused call never ran
            doorRefusal
              ? sealed
                ? "What the request asked to call, if anything. The door refused it, so nothing ran; its arguments are sealed."
                : "What the request asked to call, if anything, with the arguments it sent. The door refused it, so nothing ran."
              : sealed
                ? "Each call the model made. Its arguments are sealed."
                : "Each call the model made, with the arguments it ran with."
          }
        >
          <Table>
            <thead>
              <tr>
                <Th>Tool</Th>
                <Th>Data source</Th>
                <Th>{returned ? "Returned" : "Rows"}</Th>
              </tr>
            </thead>
            <tbody>
              {e.tools.length === 0 && <EmptyRow cols={3}>No tool was called.</EmptyRow>}
              {e.tools.map((t, i) => (
                <Tr key={i}>
                  <Td className="whitespace-normal">
                    {callOf(t, sealed)}
                    {t.lender && (
                      <span className="block text-xs text-ink-tertiary">
                        {`lent by ${airlockOf(t.lender)}${t.lender.kind === "connector" ? ", an outside tool server" : ""}`}
                      </span>
                    )}
                    {t.lender && t.error && (
                      <span className="block text-xs text-error">{toolErrorLabel(t.error)}</span>
                    )}
                  </Td>
                  <Td>{t.data_source ?? "—"}</Td>
                  <Td>{returned ? (countOf(t) ?? rowsCounted(t)) : (t.rows ?? "—")}</Td>
                </Tr>
              ))}
            </tbody>
          </Table>
          {(e.unavailable?.length ?? 0) > 0 && (
            <ul className="grid gap-0.5 border-t border-hairline px-4 py-3 text-sm text-ink-secondary">
              {e.unavailable?.map((u, i) => (
                <li key={i}>{`${u.name}: ${toolErrorLabel(u.error)}`}</li>
              ))}
            </ul>
          )}
        </Section>
      )}
      <Section title="Details">
        <dl className="divide-y divide-hairline">
          <DefinitionRow label="Outcome">{outcomeLabel(e)}</DefinitionRow>
          <DefinitionRow label="Asked">{`${utc(e.ts)} UTC`}</DefinitionRow>
          <DefinitionRow label="Airlock">
            <Mono value={`${e.space}/${e.airlock}`} />
          </DefinitionRow>
          <DefinitionRow label="Version">
            <Mono value={e.version ?? ""} none="none: recorded before versions" />
          </DefinitionRow>
          <DefinitionRow label="User">
            <Mono value={e.user ?? ""} />
          </DefinitionRow>
          {/* A connector's call shows its tool server among the call's own rows */}
          {!toolCall && connector && (
            <DefinitionRow label="Tool server">
              <Mono value={e.tool_server ?? ""} />
            </DefinitionRow>
          )}
          {!toolCall && (
            <>
              <DefinitionRow label="Model">
                {e.model ? (
                  <Mono
                    value={`${e.model.provider}/${e.model.name}`}
                    from={`${e.model.calls} ${e.model.calls === 1 ? "call" : "calls"}`}
                  />
                ) : (
                  <Quiet>none reached</Quiet>
                )}
              </DefinitionRow>
              <DefinitionRow label="Tokens in / out">
                {tokens(e.model?.input_tokens ?? null, e.model?.output_tokens ?? null)}
              </DefinitionRow>
            </>
          )}
          <DefinitionRow label="Duration">{`${seconds.format(e.duration_ms / 1000)} s`}</DefinitionRow>
          {toolCall ? (
            <DefinitionRow label="Client">
              <Mono value={e.client ?? ""} />
            </DefinitionRow>
          ) : (
            <DefinitionRow label="Verdicts">
              <MonoChips names={(e.verifiers ?? []).map((v) => `${v.name}: ${v.verdict}`)} />
            </DefinitionRow>
          )}
          <DefinitionRow label="Tamper check">
            <ChainState chain={chain} plain />
          </DefinitionRow>
        </dl>
      </Section>
      {/* A call at the door names its client among the details above, and gathered no evidence */}
      <TechnicalDetails record={record} line={e} chain={chain} client={!toolCall}>
        {!toolCall && (
          <DefinitionRow label="Evidence">
            <MonoChips names={e.evidence ?? []} />
          </DefinitionRow>
        )}
        <DefinitionRow label="Rows hashes">
          {e.tools.some((t) => t.rows_hash) ? (
            <span className="grid gap-1 break-all">
              {e.tools.map(
                (t, i) => t.rows_hash && <span key={i}>{`${t.name}: ${t.rows_hash}`}</span>,
              )}
            </span>
          ) : (
            <Quiet>none</Quiet>
          )}
        </DefinitionRow>
        <DefinitionRow label="Rules">
          {e.tools.some((t) => Array.isArray(t.rules)) ? (
            <span className="grid gap-1 break-all">
              {e.tools.map(
                (t, i) =>
                  Array.isArray(t.rules) && (
                    <span
                      key={i}
                    >{`${t.name}: ${t.rules.length ? t.rules.join(", ") : "none"}`}</span>
                  ),
              )}
            </span>
          ) : (
            <Quiet>none</Quiet>
          )}
        </DefinitionRow>
        <DefinitionRow label="Obligations hashes">
          {e.tools.some((t) => t.obligations_hash) ? (
            <span className="grid gap-1 break-all">
              {e.tools.map(
                (t, i) =>
                  t.obligations_hash && <span key={i}>{`${t.name}: ${t.obligations_hash}`}</span>,
              )}
            </span>
          ) : (
            <Quiet>none</Quiet>
          )}
        </DefinitionRow>
      </TechnicalDetails>
    </>
  );
}

/**
 * A gateway's line: its request, or the answer it relayed, as JSON (sealed, the sentence that says
 * so); what the line keeps readable, the identity a listed client asserted among it; and its other
 * line, found by its trace id. A request line without an answer line means the pod stopped mid-call.
 */
function GatewayEventView({
  detail: { opened, ...record },
  line: stored,
  chain,
  pair,
  within,
}: Props & { line: GatewayLine }) {
  const e = opened?.status === "opened" ? gatewayWithOpened(stored, opened) : stored;
  const sealed = isSealed(stored) && opened?.status !== "opened";
  const request = e.event === "gateway_request";
  const text = request ? e.request : e.answer;
  return (
    <>
      <Section title={request ? "Request" : "Answer"}>
        {sealed ? (
          <p className="px-4 py-3 text-sm leading-7 text-ink-secondary">
            {opened?.status === "unreadable" ? UNREADABLE : GATEWAY_SEALED[e.event]}
          </p>
        ) : text ? (
          <pre className="overflow-auto px-4 py-3 font-mono text-xs leading-5 whitespace-pre-wrap break-words">
            {JSON.stringify(text, null, 2)}
          </pre>
        ) : (
          <p className="px-4 py-3">
            <Quiet>{request ? "No request was recorded." : "Nothing was answered."}</Quiet>
          </p>
        )}
      </Section>
      <Section title="Details">
        <dl className="divide-y divide-hairline">
          {!request && (
            <DefinitionRow label="Outcome">{outcomeOf(e.outcome ?? null)}</DefinitionRow>
          )}
          {!request && <DefinitionRow label="Status">{e.status ?? "—"}</DefinitionRow>}
          <DefinitionRow label={request ? "Answer" : "Request"}>
            <PairOf request={request} pair={pair} within={within} />
          </DefinitionRow>
          <DefinitionRow label={request ? "Asked" : "Ended"}>{`${utc(e.ts)} UTC`}</DefinitionRow>
          <DefinitionRow label="Airlock">
            <Mono value={`${e.space}/${e.airlock}`} />
          </DefinitionRow>
          <DefinitionRow label="Version">
            <Mono value={e.version ?? ""} />
          </DefinitionRow>
          <DefinitionRow label="User">
            <Mono value={e.user ?? ""} />
          </DefinitionRow>
          <DefinitionRow label="Asserted by">
            <Mono value={e.asserted_by ?? ""} none="none: no client named the person" />
          </DefinitionRow>
          <DefinitionRow label="Model">
            <Mono value={`${e.model.id} · ${e.model.provider}/${e.model.name}`} />
          </DefinitionRow>
          <DefinitionRow label="Streamed">{e.stream ? "yes" : "no"}</DefinitionRow>
          {request ? (
            <>
              <DefinitionRow label="Messages">{e.message_count ?? "—"}</DefinitionRow>
              <DefinitionRow label="Tools offered">{e.tool_count ?? "—"}</DefinitionRow>
              <DefinitionRow label="Request size">{bytes(e.request_bytes)}</DefinitionRow>
            </>
          ) : (
            <>
              <DefinitionRow label="Tool calls asked">{e.tool_call_count ?? "—"}</DefinitionRow>
              <DefinitionRow label="Tokens in / out">
                {tokens(e.model.input_tokens ?? null, e.model.output_tokens ?? null)}
              </DefinitionRow>
              <DefinitionRow label="Answer size">{bytes(e.answer_bytes)}</DefinitionRow>
              <DefinitionRow label="Duration">
                {e.duration_ms == null ? "—" : `${seconds.format(e.duration_ms / 1000)} s`}
              </DefinitionRow>
            </>
          )}
          <DefinitionRow label="Tamper check">
            <ChainState chain={chain} plain />
          </DefinitionRow>
        </dl>
      </Section>
      <TechnicalDetails record={record} line={e} chain={chain} />
    </>
  );
}

const bytes = (n: number | null | undefined) => (n == null ? "—" : `${number(n)} bytes`);

/** The other line of a gateway's call, as a link to its event, or why there is none to show. */
function PairOf({
  request,
  pair,
  within,
}: {
  request: boolean;
  pair: Pair | undefined;
  within?: string | null;
}) {
  if (pair === undefined) return <Quiet>Looking for it…</Quiet>;
  if (pair === "failed") return <Quiet>Could not be looked up.</Quiet>;
  if (pair === null) return <Quiet>{request ? "No answer recorded" : "No request recorded"}</Quiet>;
  return (
    <Link
      href={
        within ? `/audit/${pair.id}?opening=${encodeURIComponent(within)}` : `/audit/${pair.id}`
      }
      className="text-ink hover:underline"
    >
      {request ? `Event ${pair.id} · ${outcomeOf(pair.outcome)}` : `Event ${pair.id}`}
    </Link>
  );
}

/** What any line keeps for an auditor: its link in the chain, its ids, its key; `children` add a kind's own. */
function TechnicalDetails({
  record: { id, received_at, prev_hash, hash },
  line: e,
  chain,
  client = true,
  children,
}: {
  record: Pick<AuditDetail, "id" | "received_at" | "prev_hash" | "hash">;
  line: AuditLine | GatewayLine;
  chain: ChainStatus | null;
  /** Whether the client is a row here; false where the page names it among the details. */
  client?: boolean;
  children?: ReactNode;
}) {
  return (
    <details className="group">
      <summary className="flex min-h-8 w-fit cursor-pointer list-none items-center gap-1.5 text-base font-semibold tracking-snug [&::-webkit-details-marker]:hidden">
        Technical details
        <ChevronRightIcon
          size={16}
          className="shrink-0 text-ink-tertiary transition-transform duration-150 group-open:rotate-90"
        />
      </summary>
      <p className="mt-1 max-w-2xl text-sm text-ink-secondary">
        {`What an auditor checks this record by. Each record of ${e.airlock} carries the hash of the one before it, so a change or a gap shows.`}
      </p>
      <dl className="mt-3 divide-y divide-hairline rounded-lg border border-hairline bg-paper">
        <DefinitionRow label="Chain">
          <ChainState chain={chain} />
        </DefinitionRow>
        <DefinitionRow label="Record">{`${id}, received ${utc(received_at)} UTC`}</DefinitionRow>
        <DefinitionRow label="Hash">
          <Mono value={hash} />
        </DefinitionRow>
        <DefinitionRow label="Previous hash">
          {/^0+$/.test(prev_hash) ? (
            <Quiet>{`none: the first record of ${e.airlock}`}</Quiet>
          ) : (
            <Mono value={prev_hash} />
          )}
        </DefinitionRow>
        <DefinitionRow label="Revision">
          <Mono value={e.revision ?? ""} />
        </DefinitionRow>
        {client && (
          <DefinitionRow label="Client">
            <Mono value={e.client ?? ""} />
          </DefinitionRow>
        )}
        <DefinitionRow label="Trace">
          <Mono value={e.trace_id ?? ""} />
        </DefinitionRow>
        {children}
        {e.sealed && (
          <DefinitionRow label="Sealing key">
            <Mono value={e.sealed.key_id} />
          </DefinitionRow>
        )}
      </dl>
    </details>
  );
}

/**
 * A sealed line with the parts an opening opened in place of those it seals: the clear line it was.
 * A part the line lacks is none; a call that recorded no arguments has none, as on a clear line.
 */
function withOpened(e: AuditLine, opened: Extract<Opened, { status: "opened" }>): AuditLine {
  return {
    ...e,
    question: opened.question ?? null,
    // An airlock's answer is text.
    answer: typeof opened.answer === "string" ? opened.answer : null,
    grounding: opened.grounding ?? null,
    tools: e.tools.map((t, i) => ({ ...t, args: opened.tools?.[i] ?? null })),
  };
}

/**
 * A sealed gateway line with the part an opening opened in place of the one it seals: the request
 * of a request line, the assistant's message of an answer line, as the line holds them in clear.
 */
function gatewayWithOpened(
  e: GatewayLine,
  opened: Extract<Opened, { status: "opened" }>,
): GatewayLine {
  if (e.event === "gateway_request") return { ...e, request: opened.request ?? null };
  return { ...e, answer: typeof opened.answer === "object" ? opened.answer : null };
}

/**
 * A requester's way from a sealed line to a request to read it: its key, its airlock and its UTC
 * day, which the request form starts from. None on a clear line, which needs none, on a line an
 * opening already opened or could not, and for a viewer who may not request for its space.
 */
export function RequestOpening({
  detail: { event: e, opened },
  requester,
}: {
  detail: AuditDetail;
  /** mayRequestFor the line's space: the auditor role, or a developer of the space. */
  requester: boolean;
}) {
  const keyId = e.sealed?.key_id;
  if (!requester || !isSealed(e) || !keyId || opened) return null;
  const day = utc(e.ts).slice(0, 10);
  const asked = new URLSearchParams([
    ["key_id", keyId],
    ["space", e.space],
    ["airlock", e.airlock],
    ["from", day],
    ["to", day],
  ]);
  return (
    <Link href={`/openings/new?${asked}`} className={buttonClass("secondary")}>
      Request opening
    </Link>
  );
}

/** The event as read, and why its opening served nothing, when it did not. */
export type EventRead = { detail: AuditDetail; refused: string | null };

/**
 * The sentence a read within an opening shows when the backend refused it (an unknown opening, one
 * not the caller's or ended, the key service or the record not available); null for a failure that
 * is no refusal, which goes where every failure goes.
 */
export function readRefusal(e: unknown): string | null {
  if (!(e instanceof ApiError) || e instanceof Unauthorized || e instanceof Unreachable) {
    return null;
  }
  return e.status === 503 && e.message === "waiting for the key service" ? WAITING : e.message;
}

/**
 * A failure of a read within an opening, a refusal worded as readRefusal words it, so every place
 * that reads within one says the key service's wait alike; any other failure as it is.
 */
export function worded(e: unknown): unknown {
  const refused = readRefusal(e);
  return e instanceof ApiError && refused !== null && refused !== e.message
    ? new ApiError(e.status, refused)
    : e;
}

/** The event as its page holds it: as read, and for which address (`audit/<id>/<opening>`). */
export type HeldRead = EventRead & { key: string };

/**
 * What the page shows of what it holds: nothing read for another address, which useLoad keeps
 * while this one loads and after it failed, since its text may be one an opening opened.
 */
export const shownFor = (held: HeldRead | null, key: string): HeldRead | null =>
  held?.key === key ? held : null;

/**
 * The page's update once a read within the opening was refused after the line was shown (its
 * export): the line without what the opening opened, under the refusal. What the page holds for
 * another address by then, the reader having moved on, stays as it is.
 */
export const sealedAfter =
  (key: string, refused: string) =>
  (held: HeldRead | null): HeldRead | null =>
    held?.key === key ? { ...held, detail: { ...held.detail, opened: undefined }, refused } : held;

/**
 * The event, within the opening the address names, if any. One the opening refuses is read again
 * without it, sealed, under the backend's sentence: a refused read shows none of the line's text.
 */
export async function readEvent(t: string, id: string, opening: string | null): Promise<EventRead> {
  if (!opening) return { detail: await api.audit.event(t, id), refused: null };
  try {
    return { detail: await api.audit.event(t, id, opening), refused: null };
  } catch (e) {
    const refused = readRefusal(e);
    if (!refused) throw e;
    return { detail: await api.audit.event(t, id), refused };
  }
}

/** A call's rows with their unit, as a column that counts passages too reads them; a dash for none. */
const rowsCounted = (t: AuditTool): string =>
  typeof t.rows === "number" ? `${t.rows} ${t.rows === 1 ? "row" : "rows"}` : "—";

/**
 * A call by its name and arguments. A sealed line keeps no arguments readable, so its calls go by
 * name, and the one that read nothing says so by its error rather than by arguments it lacks.
 */
function callOf(t: AuditTool, sealed: boolean): string {
  if (sealed) return t.error ? `${t.name} (refused)` : t.name;
  return t.args ? callLabel({ tool: t.name, args: t.args }) : `${t.name} (refused)`;
}

/** Plain, for the Details row: whether the record is unchanged; else the chain's own line. */
function ChainState({ chain, plain }: { chain: ChainStatus | null; plain?: boolean }) {
  if (!chain) return <Quiet>Not checked: the chain could not be read.</Quiet>;
  const broken = chain.status === "broken";
  const Icon = broken ? AlertIcon : CheckIcon;
  return (
    <span className={cx("flex items-center gap-1.5", broken ? "text-error" : "text-ok")}>
      <Icon size={16} className="shrink-0" />
      {plain && !broken ? "Unchanged since it was recorded" : chainLine(chain)}
    </span>
  );
}

const Quiet = ({ children }: { children: ReactNode }) => (
  <span className="text-sm text-ink-tertiary">{children}</span>
);
