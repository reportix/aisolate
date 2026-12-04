import { Banner } from "@aisolate/ui";
import type { TextMode } from "@/lib/audit";
import { CLEAR_NOTICE } from "@/lib/auditText";

/** The warning above every page of a development install; it has no action, so it cannot be closed. */
export function AuditTextNotice({ text }: { text: TextMode | null }) {
  if (text !== "clear") return null;
  return (
    // Under the mobile header, a gap on every side; beside the sidebar, the shell's column already
    // pads the top and the right, so the notice spans the panel's width with the panel's gap below.
    <div className="p-2 md:px-0 md:pt-0">
      <Banner kind="warning" message={CLEAR_NOTICE} />
    </div>
  );
}
