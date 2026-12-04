"use client";

import { Banner, Section } from "@aisolate/ui";
import { useState } from "react";
import { api, onApiError } from "@/lib/api";
import type { ExportFormat } from "@/lib/audit";
import { getAccessToken } from "@/lib/auth";
import { type Opening, openingActions } from "@/lib/openings";
import { usePaged } from "@/lib/useLoad";
import { AuditTable } from "./AuditTable";
import { ExportMenu, saveFile } from "./ExportMenu";
import { LoadMore } from "./LoadMore";

/**
 * The lines an opening covers, for the one reader openingActions offers `read`: its requester,
 * while it is approved. Anyone else gets nothing here, and nothing asks the backend for them.
 */
export function OpeningLines({ opening, approver }: { opening: Opening; approver: boolean }) {
  if (!openingActions(opening, approver).includes("read")) return null;
  return <Lines opening={opening} />;
}

/**
 * The audit list's columns and each line's question, newest first, a page at a time, each line's
 * page within the opening; all of them as one export. A refused read or export shows its sentence
 * in place of the lines, so none of their text stays.
 */
function Lines({ opening }: { opening: Opening }) {
  const { data, banner, more, loadMore } = usePaged(
    `openings/${opening.id}/lines`,
    async (t, cursor) => {
      const page = await api.audit.lines(t, opening, cursor);
      return { items: page.events, next: page.next_cursor };
    },
    "Could not load the lines of this opening",
  );
  const [exporting, setExporting] = useState(false);
  const [refused, setRefused] = useState<string | null>(null);

  const exportAs = async (format: ExportFormat) => {
    setExporting(true);
    try {
      const { blob, filename } = await api.audit.exportLines(
        await getAccessToken(),
        opening,
        format,
      );
      saveFile(blob, filename);
    } catch (e) {
      onApiError(e, "Could not export the lines of this opening", { banner: setRefused });
    } finally {
      setExporting(false);
    }
  };

  const problem = banner ?? refused;
  if (problem) return <Banner message={problem} />;
  return (
    <>
      <Section
        title="Lines"
        description="The lines this opening covers, newest first, with their questions. Each read, here, on a line's page or in an export, goes on the record."
        action={<ExportMenu onExport={(f) => void exportAs(f)} busy={exporting} />}
        loading={!data && { rows: 3, cols: 10 }}
      >
        {data && <AuditTable events={data.items} opening={opening.id} />}
      </Section>
      {data?.next && <LoadMore more={more} onClick={loadMore} />}
    </>
  );
}
