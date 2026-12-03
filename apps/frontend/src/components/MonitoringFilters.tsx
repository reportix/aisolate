"use client";

import { Field, fieldClass } from "@aisolate/ui";
import type { Period } from "@/lib/period";
import { useOverview } from "@/lib/useOverview";
import { PeriodSelect } from "./PeriodSelect";

type Filters = { space?: string; airlock?: string; period?: Period };

/** The filters and the instant the period counts back from, set together. */
export type Scope<F> = { filters: F; now: number };

type Props<F extends Filters> = {
  filters: F;
  onApply: (next: F) => void;
  /** Tracing's all-time period; Metrics has none. */
  allTime?: boolean;
};

/**
 * One row above the list or the charts: the space and the airlock the caller sees, and the period.
 * A select applies at once.
 */
export function MonitoringFilters<F extends Filters>({ filters, onApply, allTime }: Props<F>) {
  const { data: overview } = useOverview();
  const spaces = overview?.spaces ?? [];
  const airlocks = [
    ...new Map(
      (overview?.airlocks ?? [])
        .filter((a) => !filters.space || a.space_id === filters.space)
        .map((a) => [a.id, a]),
    ).values(),
  ];
  const set = (patch: Partial<Filters>) => onApply({ ...filters, ...patch });

  return (
    <form aria-label="Filters" className="flex flex-wrap items-end gap-3">
      {/* Wide enough for a space's full name on one line ("a long space name"). */}
      <div className="w-full sm:w-64">
        <Field id="f-space" label="Space">
          <select
            id="f-space"
            value={filters.space ?? ""}
            onChange={(e) => set({ space: e.target.value || undefined, airlock: undefined })}
            className={fieldClass}
          >
            <option value="">All spaces</option>
            {spaces.map((s) => (
              <option key={s.id} value={s.id}>
                {s.name}
              </option>
            ))}
          </select>
        </Field>
      </div>
      <div className="w-full sm:w-64">
        <Field id="f-airlock" label="Airlock">
          <select
            id="f-airlock"
            value={filters.airlock ?? ""}
            onChange={(e) => set({ airlock: e.target.value || undefined })}
            className={fieldClass}
          >
            <option value="">All airlocks</option>
            {airlocks.map((a) => (
              <option key={a.id} value={a.id}>
                {a.name}
              </option>
            ))}
          </select>
        </Field>
      </div>
      <PeriodSelect
        allTime={allTime}
        value={filters.period ?? "24h"}
        onChange={(period) => set({ period })}
      />
    </form>
  );
}
