import { EmptyRow, Table, Td, Th, Tr, cx, rowLinkClass } from "@aisolate/ui";
import Link from "next/link";
import { type Outcome, outcomeCell } from "@/lib/audit";
import { number } from "@/lib/text";
import { type TraceSummary, duration, rowTime, stepsLabel, totalTokens } from "@/lib/trace";

const HEADS = ["Time", "Airlock", "Version", "User", "Outcome", "Duration", "Tokens", "Steps"];
const RIGHT = new Set(["Duration", "Tokens"]);

/**
 * An outcome as a chip: its state's ink on a wash of it, the word always beside the hue; a call
 * through the door reads as the audit list reads it, "Tool call: answered".
 */
const TONE: Record<Outcome, string> = {
  answered: "bg-ok/10 text-ok",
  dont_know: "bg-warn/10 text-warn",
  refused: "bg-error-wash text-error",
  error: "bg-error-wash text-error",
};

function OutcomeChip({ trace }: { trace: TraceSummary }) {
  return (
    <span
      className={cx(
        "inline-flex rounded-full px-2.5 py-0.5 text-xs font-medium",
        TONE[trace.outcome],
      )}
    >
      {outcomeCell(trace)}
    </span>
  );
}

/** A row's time; the instant in full on hover. */
function Time({ ts, now }: { ts: string; now: Date }) {
  return (
    <time dateTime={ts} title={new Date(ts).toString()}>
      {rowTime(ts, now)}
    </time>
  );
}

/** Monitoring's exchanges, newest first; the time is the link to its trace. */
export function TraceTable({ traces, now }: { traces: TraceSummary[]; now: Date }) {
  return (
    <Table>
      <thead>
        <tr>
          {HEADS.map((h) => (
            <Th key={h} className={RIGHT.has(h) ? "text-right" : undefined}>
              {h}
            </Th>
          ))}
        </tr>
      </thead>
      <tbody>
        {traces.length === 0 && (
          <EmptyRow cols={HEADS.length}>There are no traces for these filters.</EmptyRow>
        )}
        {traces.map((t) => (
          <Tr key={t.id} link={!!t.trace_id}>
            <Td>
              {t.trace_id ? (
                <Link href={`/monitoring/traces/${t.trace_id}`} className={rowLinkClass}>
                  <Time ts={t.ts} now={now} />
                </Link>
              ) : (
                <Time ts={t.ts} now={now} />
              )}
            </Td>
            <Td className="font-normal">{t.airlock}</Td>
            <Td className="font-normal">{t.version ?? "—"}</Td>
            <Td className="font-normal">{t.user ?? "—"}</Td>
            <Td>
              <OutcomeChip trace={t} />
            </Td>
            <Td className="text-right font-normal">
              {t.duration_ms === null ? "—" : duration(t.duration_ms * 1000)}
            </Td>
            <Td className="text-right font-normal">{number(totalTokens(t))}</Td>
            <Td className="text-[13px] font-normal text-ink-secondary">{stepsLabel(t)}</Td>
          </Tr>
        ))}
      </tbody>
    </Table>
  );
}
