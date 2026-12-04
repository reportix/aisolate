"use client";

import { cx } from "@aisolate/ui";
import { opensForBuilding } from "@/lib/build";
import type { AirlockVersion, Space } from "@/lib/types";

type Props = {
  space: Space;
  version: AirlockVersion;
  busy: boolean;
  /** Opens it, or closes it: a switch that acts at once, not a save of the version. */
  onChange: (opened: boolean) => void;
};

/**
 * The version header's switch that opens it for building, and what that offers its space's
 * builders; nothing where it cannot be opened (opensForBuilding). Closing it stops new builds from
 * it, and what was built from it keeps running.
 */
export function OpenForBuilding({ space, version, busy, onChange }: Props) {
  if (!opensForBuilding(version, space)) return null;
  const { opened } = version;
  return (
    <div className="grid max-w-xs gap-1">
      <span className="inline-flex items-center gap-2">
        <button
          type="button"
          role="switch"
          aria-checked={opened}
          aria-labelledby="open-for-building"
          aria-describedby="open-for-building-hint"
          disabled={busy}
          onClick={() => onChange(!opened)}
          className={cx(
            "inline-flex h-5 w-9 shrink-0 items-center rounded-full border transition-colors duration-150 disabled:pointer-events-none disabled:opacity-50",
            opened ? "border-pen bg-pen" : "border-hairline-strong bg-desk",
          )}
        >
          <span
            aria-hidden
            className={cx(
              "size-3.5 rounded-full bg-paper shadow-sm transition-transform duration-150",
              opened ? "translate-x-[18px]" : "translate-x-0.5",
            )}
          />
        </button>
        <span id="open-for-building" className="text-sm font-medium">
          Open for building
        </span>
      </span>
      <p id="open-for-building-hint" className="text-xs text-ink-tertiary">
        Builders of this space can build versions from this one: from its prompt and the tools it
        lists, with any model this airlock sees (those defined for all of AIsolate, on the space and
        on the airlock), never one this version defines for itself.
        {opened && " Closing it stops new builds from it; what was built from it keeps running."}
      </p>
    </div>
  );
}
