"use client";

import { Banner, Section, TableSkeleton, buttonClass } from "@aisolate/ui";
import Link from "next/link";
import { useParams, useSearchParams } from "next/navigation";
import { useEffect, useState } from "react";
import {
  AuditEventView,
  type Pair,
  RequestOpening,
  readEvent,
  readRefusal,
  sealedAfter,
  shownFor,
} from "@/components/AuditEvent";
import { ExportMenu, saveFile } from "@/components/ExportMenu";
import { PageHeader } from "@/components/PageHeader";
import { useSession } from "@/components/Session";
import { api, onApiError } from "@/lib/api";
import {
  type ChainStatus,
  type ExportFormat,
  eventLabel,
  exportFormatsOf,
  isGatewayLine,
  pairOf,
  traceLink,
  utc,
} from "@/lib/audit";
import { getAccessToken } from "@/lib/auth";
import { env } from "@/lib/env";
import { useMonitoring } from "@/lib/monitoring";
import { mayRequestFor } from "@/lib/roles";
import { useLoad } from "@/lib/useLoad";
import { useOverview } from "@/lib/useOverview";

/**
 * One audit event, and whether its airlock's chain holds; within the opening the address names
 * (`?opening=`), the text it opens of the line. A gateway's line comes with its other line, found
 * by its trace id.
 */
export default function AuditEventPage() {
  const { id } = useParams<{ id: string }>();
  const { roles } = useSession();
  const { data: overview } = useOverview();
  // The router's, not the window's: a link within the UI renders this page before the address
  // bar shows its query.
  const opening = useSearchParams().get("opening");
  const key = `audit/${id}/${opening}`;
  const { data, setData, banner, setBanner } = useLoad(
    key,
    async (t) => ({ key, ...(await readEvent(t, id, opening)) }),
    "Could not load this audit event",
  );
  const read = shownFor(data, key);
  const [chain, setChain] = useState<ChainStatus | null>(null);
  const [exporting, setExporting] = useState(false);
  const detail = read?.detail;
  const space = detail?.event.space;
  const airlock = detail?.event.airlock;
  // A developer's overview holds the spaces they develop: another's line finds none.
  const requester = mayRequestFor(roles, overview?.spaces.find((s) => s.id === space) ?? null);
  // Within the opening only where it opened the line: the export names it then, and the header
  // says so.
  const within = detail?.opened?.status === "opened" ? opening : null;
  const gateway = detail && isGatewayLine(detail.event) ? detail.event : null;
  const [paired, setPaired] = useState<{ key: string; pair: Pair } | null>(null);

  // The chain is the airlock's, not the event's: a failure leaves the event readable.
  useEffect(() => {
    if (!space || !airlock) return;
    let cancelled = false;
    void getAccessToken()
      .then((t) => api.audit.verify(t, space, airlock))
      .then(
        (c) => !cancelled && setChain(c),
        () => undefined,
      );
    return () => {
      cancelled = true;
    };
  }, [space, airlock]);

  // A gateway line's other line, among the lines of its trace, airlock and version.
  useEffect(() => {
    if (!gateway?.trace_id) return;
    let cancelled = false;
    void getAccessToken()
      .then((t) => api.audit.trace(t, gateway))
      .then(
        (page) => !cancelled && setPaired({ key, pair: pairOf(gateway, page.events) }),
        () => !cancelled && setPaired({ key, pair: "failed" }),
      );
    return () => {
      cancelled = true;
    };
  }, [gateway, key]);
  // A line without a trace id has no other line to find.
  const pair = !gateway?.trace_id ? null : paired?.key === key ? paired.pair : undefined;

  // This event alone, as the file the backend names; with its text, within the opening that
  // opened it.
  const exportAs = async (format: ExportFormat) => {
    setExporting(true);
    try {
      const { blob, filename } = await api.audit.exportEvent(
        await getAccessToken(),
        id,
        format,
        within ?? undefined,
      );
      saveFile(blob, filename);
    } catch (e) {
      const refused = within && readRefusal(e);
      if (refused) {
        // The opening no longer serves the line: the text it opened goes, as a refused read shows
        // none; this address's alone, should the reader have moved on meanwhile.
        setData(sealedAfter(key, refused));
      } else {
        onApiError(e, "Could not export this audit event", { banner: setBanner });
      }
    } finally {
      setExporting(false);
    }
  };

  const e = detail?.event;
  // Monitoring's own trace page when the install has one and the reader may open it; else a viewer's.
  const views = useMonitoring(true);
  const trace = !e?.trace_id
    ? null
    : views.tracing
      ? `/monitoring/traces/${encodeURIComponent(e.trace_id)}`
      : traceLink(env.traceUrl, e.trace_id);
  return (
    <div className="grid gap-6">
      <PageHeader
        title={`Event ${id}`}
        description={
          e && (
            <>
              {`${e.space}/${e.airlock} · ${utc(e.ts)} UTC · ${eventLabel(e)}`}
              {within && (
                <Link
                  href={`/openings/${encodeURIComponent(within)}`}
                  className="mt-1 block w-fit text-ink hover:underline"
                >
                  {`Read within opening ${within}`}
                </Link>
              )}
            </>
          )
        }
        actions={
          detail && (
            <div className="flex items-center gap-2">
              {trace &&
                (views.tracing ? (
                  <Link href={trace} className={buttonClass("secondary")}>
                    View trace
                  </Link>
                ) : (
                  <a
                    href={trace}
                    target="_blank"
                    rel="noopener noreferrer"
                    className={buttonClass("secondary")}
                  >
                    View trace
                  </a>
                ))}
              <RequestOpening detail={detail} requester={requester} />
              {/* An item only for a file that holds the line: a tool_call line has no XBRL report, a gateway's line no PDF or XBRL report */}
              <ExportMenu
                onExport={(f) => void exportAs(f)}
                busy={exporting}
                formats={exportFormatsOf(detail.event)}
              />
            </div>
          )
        }
      />
      {read?.refused && <Banner message={read.refused} />}
      {banner && <Banner message={banner} />}
      {!banner && !read && (
        <Section>
          <TableSkeleton rows={4} cols={2} />
        </Section>
      )}
      {detail && <AuditEventView detail={detail} chain={chain} pair={pair} within={within} />}
    </div>
  );
}
