"use client";

import { Banner, Section } from "@aisolate/ui";
import { useState } from "react";
import { api, onApiError } from "@/lib/api";
import type { AuditSummary, ExportFormat } from "@/lib/audit";
import { getAccessToken } from "@/lib/auth";
import { type Opening, openingActions } from "@/lib/openings";
import { type Paged, usePaged } from "@/lib/useLoad";
import { worded } from "./AuditEvent";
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

/** A page of the opening's lines, as usePaged reads it; a refusal worded as the event page's. */
export const readLines =
  (opening: Opening) =>
  async (t: string, cursor: string | null): Promise<Paged<AuditSummary>> => {
    try {
      const page = await api.audit.lines(t, opening, cursor);
      return { items: page.events, next: page.next_cursor };
    } catch (e) {
      throw worded(e);
    }
  };

/** Every line of the opening as one file; a refusal worded as the event page's. */
export async function exportLines(t: string, opening: Opening, format: ExportFormat) {
  try {
    return await api.audit.exportLines(t, opening, format);
  } catch (e) {
    throw worded(e);
  }
}

/** Reads the lines and exports them; LinesView shows them. */
function Lines({ opening }: { opening: Opening }) {
  const { data, banner, more, loadMore } = usePaged(
    `openings/${opening.id}/lines`,
    readLines(opening),
    "Could not load the lines of this opening",
  );
  const [exporting, setExporting] = useState(false);
  const [refused, setRefused] = useState<string | null>(null);

  const exportAs = async (format: ExportFormat) => {
    setExporting(true);
    try {
      const { blob, filename } = await exportLines(await getAccessToken(), opening, format);
      saveFile(blob, filename);
    } catch (e) {
      onApiError(e, "Could not export the lines of this opening", { banner: setRefused });
    } finally {
      setExporting(false);
    }
  };

  return (
    <LinesView
      opening={opening}
      lines={data}
      problem={banner ?? refused}
      more={more}
      onMore={loadMore}
      exporting={exporting}
      onExport={(f) => void exportAs(f)}
    />
  );
}

/** The PDF and the XBRL report are an airlock's: a gateway's lines are in the JSON alone. */
const REPORTS_LEAVE_OUT = { pdf: "no gateway lines", xbrl: "no gateway lines" };

type ViewProps = {
  opening: Opening;
  /** The pages read so far; null while the first loads. */
  lines: Paged<AuditSummary> | null;
  /** Why a read or an export of the lines was refused, or failed. */
  problem: string | null;
  more: boolean;
  onMore: () => Promise<void>;
  exporting: boolean;
  onExport: (format: ExportFormat) => void;
};

/**
 * The audit list's columns and each line's question, newest first, a page at a time, each line's
 * page within the opening; all of them as one export. A refused read or export shows its sentence
 * in place of the lines, so none of their text stays.
 */
export function LinesView({
  opening,
  lines,
  problem,
  more,
  onMore,
  exporting,
  onExport,
}: ViewProps) {
  if (problem) return <Banner message={problem} />;
  return (
    <>
      <Section
        title="Lines"
        description="The lines this opening covers, newest first, with their questions. Each read, here, on a line's page or in an export, goes on the record."
        action={<ExportMenu onExport={onExport} busy={exporting} hints={REPORTS_LEAVE_OUT} />}
        loading={!lines && { rows: 3, cols: 10 }}
      >
        {lines && <AuditTable events={lines.items} opening={opening.id} />}
      </Section>
      {lines?.next && <LoadMore more={more} onClick={onMore} />}
    </>
  );
}
