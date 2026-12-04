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
  type AuditTool,
  type ChainStatus,
  type Opened,
  chainLine,
  isDoorRefusal,
  isSealed,
  outcomeLabel,
  tokens,
  utc,
} from "@/lib/audit";
import { DefinitionRow, Mono, MonoChips } from "./Definition";

const seconds = new Intl.NumberFormat("en", { maximumFractionDigits: 1 });

const SEALED =
  "Sealed with the asker's key. The question, the answer and each tool's arguments are read only within an approved opening.";

const UNREADABLE = "This line cannot be opened. Its readable part is shown; the record notes it.";

const WAITING = "Waiting for the key service: nothing is shown until it opens this person's key.";

/**
 * One audit event as the airlock recorded it: the question, the answer with its figures'
 * provenance, the tools it called, what it cost, and whether it is unchanged. A sealed line's
 * question, answer and tool arguments are for the person who asked: one section says so in their
 * place, unless a read within an opening opened them, when they show as a clear line's do; one that
 * cannot be opened says so instead. A call at the door shows its call in place of the question and
 * the answer, and its arguments as an exchange's text. The ids and hashes that prove it sit in a
 * closed Technical details panel: an auditor opens it, a reader needs none.
 */
export function AuditEventView({
  detail: { id, received_at, prev_hash, hash, event: stored, opened },
  chain,
}: {
  detail: AuditDetail;
  /** null while verify runs or when it failed: the chain section says so. */
  chain: ChainStatus | null;
}) {
  // The text shown is the stored line's own, or what an opening opened of it: never another.
  const e = opened?.status === "opened" ? withOpened(stored, opened) : stored;
  const sealed = isSealed(stored) && opened?.status !== "opened";
  const toolCall = e.event === "tool_call";
  // A door request has no question: refused, it says where, in place of the question a chat refusal shows.
  const doorRefusal = isDoorRefusal(e);
  const call = e.tools[0];
  return (
    <>
      {toolCall ? (
        <Section title="Tool call">
          <dl className="divide-y divide-hairline">
            <DefinitionRow label="Tool">
              <Mono value={call?.name ?? ""} />
            </DefinitionRow>
            <DefinitionRow label="Data source">
              <Mono value={call?.data_source ?? ""} />
            </DefinitionRow>
            <DefinitionRow label="Rows">{call?.rows ?? "—"}</DefinitionRow>
            <DefinitionRow label="Rule version">
              <Mono value={call?.rule_version ?? ""} />
            </DefinitionRow>
            <DefinitionRow label="Rules">
              <MonoChips names={call?.rules ?? []} />
            </DefinitionRow>
            <DefinitionRow label="Statement hash">
              <Mono value={call?.sql_hash ?? ""} />
            </DefinitionRow>
            <DefinitionRow label="Rows hash">
              <Mono value={call?.rows_hash ?? ""} />
            </DefinitionRow>
            <DefinitionRow label="Error">
              <Mono value={call?.error ?? ""} />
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
            Refused at the tools&apos; door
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
                <Th>Rows</Th>
              </tr>
            </thead>
            <tbody>
              {e.tools.length === 0 && <EmptyRow cols={3}>No tool was called.</EmptyRow>}
              {e.tools.map((t, i) => (
                <Tr key={i}>
                  <Td className="whitespace-normal">{callOf(t, sealed)}</Td>
                  <Td>{t.data_source ?? "—"}</Td>
                  <Td>{t.rows ?? "—"}</Td>
                </Tr>
              ))}
            </tbody>
          </Table>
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
          {!toolCall && (
            <DefinitionRow label="Client">
              <Mono value={e.client ?? ""} />
            </DefinitionRow>
          )}
          <DefinitionRow label="Trace">
            <Mono value={e.trace_id ?? ""} />
          </DefinitionRow>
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
          {e.sealed && (
            <DefinitionRow label="Sealing key">
              <Mono value={e.sealed.key_id} />
            </DefinitionRow>
          )}
        </dl>
      </details>
    </>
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
    answer: opened.answer ?? null,
    grounding: opened.grounding ?? null,
    tools: e.tools.map((t, i) => ({ ...t, args: opened.tools?.[i] ?? null })),
  };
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
