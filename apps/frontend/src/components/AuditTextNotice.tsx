import { Banner } from "@aisolate/ui";
import type { TextMode } from "@/lib/audit";
import { CLEAR_NOTICE } from "@/lib/auditText";

/** The warning above every page of a development install; it has no action, so it cannot be closed. */
export function AuditTextNotice({ text }: { text: TextMode | null }) {
  if (text !== "clear") return null;
  return (
    <div className="px-2 pb-2 md:pr-0">
      <Banner kind="warning" message={CLEAR_NOTICE} />
    </div>
  );
}
