"use client";

import { Button, Muted, Skeleton, tableFrame } from "@aisolate/ui";
import { number } from "@/lib/text";
import type { Counts } from "@/lib/types";

type Props = {
  /** The version's name, for the title. */
  version: string;
  /** Null while they load, or when they could not be read. */
  counts: Counts | null;
  /** They could not be read: the page's banner says so, and nothing loads any more. */
  failed?: boolean;
  onClose: () => void;
};

/**
 * What a built version's exchanges came to, above the list as a row's View opens: numbers alone,
 * never a question or an answer. They count what the audit still holds, so no date is promised.
 */
export function VersionCounts({ version, counts, failed = false, onClose }: Props) {
  const rows: [string, number][] = counts
    ? [
        ["Exchanges", counts.exchanges],
        ["Don't know", counts.dont_know],
        ["Verifications passed", counts.verifications.pass],
        ["Verifications warned", counts.verifications.warn],
        ["Verifications failed", counts.verifications.fail],
      ]
    : [];
  return (
    <section aria-label={`Counts of ${version}`} className={`${tableFrame} grid gap-4 p-5`}>
      <h2 className="text-base font-semibold tracking-snug">Counts of {version}</h2>
      {counts ? (
        <dl className="grid max-w-md gap-2">
          {rows.map(([label, value]) => (
            <div key={label} className="flex justify-between gap-4 text-sm">
              <dt className="text-ink-secondary">{label}</dt>
              <dd className="font-medium tabular-nums">{number(value)}</dd>
            </div>
          ))}
        </dl>
      ) : (
        !failed && <Skeleton className="h-24 max-w-md" />
      )}
      <Muted>Counted from what the audit still holds: numbers alone.</Muted>
      <div className="flex justify-end">
        {/* Opened from a row, the panel takes the focus at its one control. */}
        <Button variant="secondary" autoFocus onClick={onClose}>
          Close
        </Button>
      </div>
    </section>
  );
}
