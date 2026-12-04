"use client";

import { Banner, CopyIcon, Section, Skeleton, TableSkeleton } from "@aisolate/ui";
import { useParams } from "next/navigation";
import { type ReactNode, useState } from "react";
import { ExchangeIo, GatewayCall, TraceSteps } from "@/components/TraceSteps";
import { api } from "@/lib/api";
import { eventLabel, isGatewayLine, outcomeCell, outcomeOf } from "@/lib/audit";
import { number, shortId } from "@/lib/text";
import { useTabTitle } from "@/lib/title";
import {
  type TraceDetail,
  type TraceSummary,
  duration,
  gatewayLinesOf,
  ioOf,
  rowsOf,
  spansMessage,
  when,
} from "@/lib/trace";
import { useLoad } from "@/lib/useLoad";
import { useOverview } from "@/lib/useOverview";

/**
 * One exchange by its trace id: what it cost over the steps its trace holds; its question and
 * answer, or that they are sealed, sit on the exchange step. A gateway's call shows its request with
 * its answer beside it, or that no answer is recorded.
 */
export default function TracePage() {
  const { traceId } = useParams<{ traceId: string }>();
  // No PageHeader here: the page names its tab itself, as its heading does.
  useTabTitle(`Trace ${shortId(traceId)}`);
  const { data, banner } = useLoad(
    `trace/${traceId}`,
    (t) => api.traces.get(t, traceId),
    "Could not load this trace",
  );
  if (!data) {
    return (
      <div className="grid gap-6">
        <Skeleton className="h-7 w-80" />
        {banner ? <Banner message={banner} /> : <TableSkeleton rows={6} cols={3} />}
      </div>
    );
  }
  return <Trace detail={data} />;
}

function Trace({ detail }: { detail: TraceDetail }) {
  const e = detail.event;
  const { data: overview } = useOverview();
  const space = overview?.spaces.find((s) => s.id === e.space)?.name ?? e.space;
  const rows = detail.steps ? rowsOf(detail.steps) : [];
  const message = spansMessage(detail.spans_status);
  // A gateway's call: its request line, its answer line beside it, either one maybe not stored; how
  // it ended and what it cost are the answer line's.
  const gateway = isGatewayLine(e);
  const answer = gatewayLinesOf(detail)?.answer ?? null;
  const ended = gateway ? answer : e;
  const outcome: TraceSummary["outcome"] = gateway ? (answer?.outcome ?? "no_answer") : e.outcome;
  const spent = ended?.model;
  const ms = ended?.duration_ms ?? null;
  // The LLM's id is the first model call's; the audit names the model it ran. A gateway's line
  // names both.
  const llmId = rows.find((r) => r.step.kind === "model")?.step.attributes["aisolate.llm"];
  const model = gateway
    ? `${e.model.id} · ${e.model.name}`
    : e.model
      ? llmId
        ? `${String(llmId)} · ${e.model.name}`
        : e.model.name
      : "—";

  return (
    <div className="grid gap-6">
      <header className="grid gap-2.5">
        <h1 className="flex items-center gap-2 text-xl font-semibold tracking-tight">
          Trace <TraceId id={detail.trace_id} />
        </h1>
        <p className="flex flex-wrap gap-2 text-sm text-ink-tertiary">
          {e.user && <span>{e.user}</span>}
          {e.user && <span aria-hidden>·</span>}
          <span>{`${space} / ${e.airlock}${e.version ? ` / ${e.version}` : ""}`}</span>
          <span aria-hidden>·</span>
          <time dateTime={e.ts}>{when(e.ts)}</time>
        </p>
        <dl className="flex flex-wrap gap-2">
          <Fact label="Outcome">
            {/* A call through the door reads as the audit views read it, "Tool call: answered"; a
                gateway's call by how its answer line says it ended */}
            <span className={OUTCOME_INK[outcome]} title={gateway ? undefined : eventLabel(e)}>
              {isGatewayLine(e) ? outcomeOf(outcome) : outcomeCell(e)}
            </span>
          </Fact>
          <Fact label="Duration">{ms === null ? "—" : duration(ms * 1000)}</Fact>
          <Fact label="Tokens in · out">
            {spent?.input_tokens == null && spent?.output_tokens == null
              ? "—"
              : `${number(spent?.input_tokens ?? 0)} · ${number(spent?.output_tokens ?? 0)}`}
          </Fact>
          <Fact label="Model">{model}</Fact>
        </dl>
      </header>
      {gateway && <GatewayCall detail={detail} />}
      {message ? (
        <Section title="Steps">
          <div className="grid gap-4 px-4 py-3">
            <p className="text-sm text-ink-tertiary">{message}</p>
            {/* A gateway's request and answer are shown above. */}
            {!gateway && <ExchangeIo io={ioOf(e)} />}
          </div>
        </Section>
      ) : (
        <TraceSteps rows={rows} event={e} />
      )}
    </div>
  );
}

/** The outcome's ink, as Monitoring's list tones its chip. */
const OUTCOME_INK: Record<TraceSummary["outcome"], string> = {
  answered: "text-ok",
  dont_know: "text-warn",
  refused: "text-error",
  error: "text-error",
  upstream_error: "text-error",
  cut: "text-warn",
  aborted: "text-warn",
  timeout: "text-error",
  no_answer: "text-warn",
};

function Fact({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="grid min-w-30 gap-0.5 rounded-lg border border-hairline px-3 py-2">
      <dt className="text-xs text-ink-tertiary">{label}</dt>
      <dd className="text-sm font-semibold">{children}</dd>
    </div>
  );
}

/** The trace id cut to its ends, whole on hover; the button copies all of it. */
function TraceId({ id }: { id: string }) {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(id);
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch {
      // Nothing to copy into: the id stays on screen, whole in its title.
    }
  };
  return (
    <span className="inline-flex items-center gap-1.5">
      <span title={id}>{shortId(id)}</span>
      <button
        type="button"
        onClick={() => void copy()}
        aria-label={copied ? "Copied" : "Copy the trace id"}
        title={copied ? "Copied" : "Copy"}
        className="rounded p-0.5 text-ink-secondary hover:text-ink"
      >
        <CopyIcon size={16} />
      </button>
    </span>
  );
}
