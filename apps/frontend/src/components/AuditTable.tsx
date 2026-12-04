import { EmptyRow, Table, Td, Th, Tr, chipClass, cx, rowLinkClass } from "@aisolate/ui";
import Link from "next/link";
import {
  type AuditSummary,
  type Figures,
  listedOutcome,
  outcomeLabel,
  tokens,
  utc,
} from "@/lib/audit";
import { shortId } from "@/lib/text";

// Nine columns in the 72rem canvas, ten with the question: 12px between cells, the frame's 16px
// at its sides.
// Important: the kit's cells set px-4, and cx joins classes without merging them.
const pad = "px-3! first:pl-4! last:pr-4!";

const HEADS = [
  "Time (UTC)",
  "Space",
  "Airlock",
  "Version",
  "User",
  "Client",
  "Outcome",
  "Figures",
  "Tokens",
];

const WITH_QUESTION = [HEADS[0], "Question", ...HEADS.slice(1)];

type Props = {
  events: AuditSummary[];
  /**
   * The opening the lines were read within: each line's question, from what it opened, and each
   * line's page within it. Without one, the list shows no question, whatever a row carries.
   */
  opening?: number;
};

/**
 * The audit lines, newest first; the time is the link to the event. Space, airlock and version by
 * id, as the filters take them and as an auditor, who reads no space, sees them too. A gateway's
 * line reads as its request or its answer, with its model.
 */
export function AuditTable({ events, opening }: Props) {
  const within = opening !== undefined;
  const heads = within ? WITH_QUESTION : HEADS;
  return (
    <Table>
      <thead>
        <tr>
          {heads.map((h) => (
            <Th key={h} className={cx(pad, "whitespace-nowrap")}>
              {h}
            </Th>
          ))}
        </tr>
      </thead>
      <tbody>
        {events.length === 0 && (
          <EmptyRow cols={heads.length}>
            {within
              ? "None of this person's lines falls within this opening's period and scope."
              : "There are no audit events for these filters."}
          </EmptyRow>
        )}
        {events.map((e) => (
          <Tr key={e.id} link>
            <Td className={pad}>
              <Link
                href={within ? `/audit/${e.id}?opening=${opening}` : `/audit/${e.id}`}
                className={rowLinkClass}
              >
                <time dateTime={e.ts} title={`${utc(e.ts)} UTC`}>
                  {utc(e.ts).slice(0, 16)}
                </time>
              </Link>
            </Td>
            {within && <QuestionCell opened={e.opened} />}
            <Td className={pad}>{e.space}</Td>
            <Td className={pad}>{e.airlock}</Td>
            <Td className={pad}>{e.version ?? "—"}</Td>
            <Td className={pad}>{e.user ?? "—"}</Td>
            <Td className={pad} title={e.client ?? undefined}>
              {e.client ? shortId(e.client) : "—"}
            </Td>
            {/* The reason on hover: the event's page says it in full. */}
            <Td className={cx(pad, "font-normal")} title={e.reason ? outcomeLabel(e) : undefined}>
              {listedOutcome(e)}
            </Td>
            <Td className={pad}>
              <FigureBadges figures={e.figures} />
            </Td>
            <Td className={cx(pad, "font-normal")}>{tokens(e.input_tokens, e.output_tokens)}</Td>
          </Tr>
        ))}
      </tbody>
    </Table>
  );
}

/**
 * What the opening opened of the line's question, cut to the cell with the whole of it on hover;
 * or that the line cannot be opened. A gateway's line has no question: the list serves none of its
 * request or answer, which its page shows within the opening.
 */
function QuestionCell({ opened }: { opened: AuditSummary["opened"] }) {
  if (opened?.status === "unreadable") {
    return <Td className={cx(pad, "font-normal text-ink-tertiary")}>cannot be opened</Td>;
  }
  const question = opened?.question;
  if (!question) return <Td className={cx(pad, "font-normal text-ink-tertiary")}>—</Td>;
  return (
    <Td className={cx(pad, "max-w-64 truncate font-normal")} title={question}>
      {question}
    </Td>
  );
}

const TONE: Record<keyof Figures, string | undefined> = {
  sourced: undefined,
  computed: undefined,
  unsourced: "border-warn text-warn",
  mismatch: "border-error text-error",
};

/** The answer's figures by provenance, one small badge per count that is not zero. */
function FigureBadges({ figures }: { figures: Figures | null }) {
  const shown = figures
    ? (Object.keys(TONE) as (keyof Figures)[]).filter((k) => figures[k] > 0)
    : [];
  if (!figures || shown.length === 0)
    return <span className="font-normal text-ink-tertiary">—</span>;
  return (
    <span className="flex gap-1">
      {shown.map((k) => (
        <span key={k} className={chipClass(cx("whitespace-nowrap", TONE[k]))}>
          {figures[k]} {k}
        </span>
      ))}
    </span>
  );
}
