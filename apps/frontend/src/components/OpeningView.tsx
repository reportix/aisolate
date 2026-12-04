"use client";

import { Button, Chip, Section } from "@aisolate/ui";
import { type ReactNode, useState } from "react";
import { utc } from "@/lib/audit";
import { noteProblems } from "@/lib/build";
import {
  type Opening,
  type OpeningAction,
  STATES,
  concerns,
  openingActions,
  scopeLabel,
} from "@/lib/openings";
import { Confirm } from "./Confirm";
import { DefinitionRow, Mono } from "./Definition";
import { NoteField } from "./NoteField";

/** The steps this view takes; reading the lines is no step of it. */
type Step = Exclude<OpeningAction, "read">;

const isStep = (a: OpeningAction): a is Step => a !== "read";

const LABELS: Record<Step, string> = {
  approve: "Approve",
  deny: "Deny",
  withdraw: "Withdraw",
  close: "Close",
};

const SUBJECT =
  "The identity provider's id of this person. A key service that asks for a grant per opening names it.";

type Props = {
  opening: Opening;
  /** The viewer decides requests (mayApprove): what openingActions offers them. */
  approver: boolean;
  busy: boolean;
  /** What the backend refused in a decision's note. */
  noteErrors: string[];
  onApprove: (note: string) => void;
  onDeny: (note: string) => void;
  onWithdraw: () => void;
  onClose: () => void;
  /** A step's panel opens: what the backend refused of the last step's note is said no more. */
  onBegin: () => void;
};

/**
 * An opening as its readers read it: the request (whose lines, the key and its subject, the
 * period, the scope, why, and who asked), the decision, and the steps openingActions offers the
 * viewer. Each step asks first: a decision with its note, optional to approve and required to
 * deny; a withdrawal or a close with a confirmation.
 */
export function OpeningView({
  opening: o,
  approver,
  busy,
  noteErrors,
  onApprove,
  onDeny,
  onWithdraw,
  onClose,
  onBegin,
}: Props) {
  const [step, setStep] = useState<Step | null>(null);
  const [note, setNote] = useState("");
  const steps = openingActions(o, approver).filter(isStep);
  // Once taken, a step is offered no more, and its panel goes with it.
  const open = step && steps.includes(step) ? step : null;
  const take: Record<Step, () => void> = {
    approve: () => onApprove(note),
    deny: () => onDeny(note),
    withdraw: onWithdraw,
    close: onClose,
  };
  // Each note starts empty and without the refusal of another: a refused denial, cancelled, would
  // otherwise show its refusal under the approval's note.
  const begin = (s: Step) => {
    onBegin();
    setNote("");
    setStep(s);
  };

  return (
    <div className="grid gap-6">
      <Section title="Request">
        <dl className="divide-y divide-hairline">
          <DefinitionRow label="Concerns">{concerns(o)}</DefinitionRow>
          <DefinitionRow label="Key id">
            <Mono value={o.key_id} />
          </DefinitionRow>
          <DefinitionRow label="Subject">
            <span className="grid gap-0.5">
              <Mono value={o.subject ?? ""} none="not in the key directory" />
              <span className="text-xs text-ink-secondary">{SUBJECT}</span>
            </span>
          </DefinitionRow>
          <DefinitionRow label="Period">{`${o.from} to ${o.to}`}</DefinitionRow>
          <DefinitionRow label="Scope">{scopeLabel(o)}</DefinitionRow>
          <DefinitionRow label="Reason">
            <span className="whitespace-pre-wrap wrap-anywhere">{o.reason}</span>
          </DefinitionRow>
          <DefinitionRow label="Requester">{`${o.requester}, as ${o.requester_role}`}</DefinitionRow>
          <DefinitionRow label="Requested">{`${utc(o.requested_at)} UTC`}</DefinitionRow>
        </dl>
      </Section>

      <Section title="Decision">
        <dl className="divide-y divide-hairline">
          <DefinitionRow label="State">
            <Chip>{STATES[o.state]}</Chip>
          </DefinitionRow>
          {/* An approval at once names nobody: its note says why. */}
          <DefinitionRow label="Decided by">
            {o.decided_by ?? <Quiet>{o.state === "requested" ? "not yet" : "none"}</Quiet>}
          </DefinitionRow>
          <DefinitionRow label="Decided">
            {o.decided_at ? (
              `${utc(o.decided_at)} UTC`
            ) : (
              <Quiet>{o.state === "requested" ? "not yet" : "never"}</Quiet>
            )}
          </DefinitionRow>
          <DefinitionRow label="Note">
            {o.note ? (
              <span className="whitespace-pre-wrap wrap-anywhere">{o.note}</span>
            ) : (
              <Quiet>none</Quiet>
            )}
          </DefinitionRow>
          <DefinitionRow label="Open until">
            {openUntil(o) ?? (
              <Quiet>{o.state === "requested" ? "not open yet" : "never open"}</Quiet>
            )}
          </DefinitionRow>
        </dl>
      </Section>

      {open ? (
        <OpeningStep
          step={open}
          opening={o}
          note={note}
          onNote={setNote}
          busy={busy}
          noteErrors={noteErrors}
          onConfirm={take[open]}
          onCancel={() => setStep(null)}
        />
      ) : (
        steps.length > 0 && (
          <div className="flex flex-wrap gap-2">
            {steps.map((s) => (
              <Button
                key={s}
                variant={s === "approve" ? "primary" : "secondary"}
                disabled={busy}
                onClick={() => begin(s)}
              >
                {LABELS[s]}
              </Button>
            ))}
          </div>
        )
      )}
    </div>
  );
}

/**
 * Until when its requester reads, to the second in UTC: an approved opening's expiry, a closed
 * one's close; null for a request never opened.
 */
function openUntil(o: Opening): string | null {
  const until =
    o.state === "closed"
      ? o.ended_at
      : o.state === "approved" || o.state === "expired"
        ? o.expires_at
        : null;
  return until && `${utc(until)} UTC`;
}

/** What each step asks before it is taken: a decision its note, a withdrawal or close a yes. */
const ASKS: Record<Step, { title: (id: number) => string; says: string; note?: string }> = {
  approve: {
    title: (id) => `Approve opening ${id}`,
    says: "Its requester reads this person's audit text over its period and scope, for a limited time, unless they close it first. Your note goes on the record.",
    note: "Note",
  },
  deny: {
    title: (id) => `Deny opening ${id}`,
    says: "Say why: your note goes to its requester and on the record.",
    note: "Why you deny it",
  },
  withdraw: {
    title: (id) => `Withdraw request ${id}?`,
    says: "It ends here: no approver can decide it any more. It stays on the record.",
  },
  close: {
    title: (id) => `Close opening ${id}?`,
    says: "You read none of its lines from now on, and it cannot be opened again: that takes a new request. It stays on the record.",
  },
};

type StepProps = {
  step: Step;
  opening: Opening;
  /** The decision's note as typed; the view keeps it while the step is open. */
  note: string;
  onNote: (note: string) => void;
  busy: boolean;
  noteErrors: string[];
  onConfirm: () => void;
  onCancel: () => void;
};

/**
 * One step, asked before it is taken. A denial waits for its note, which the requester reads; an
 * approval's note is optional; neither goes with a note longer than the backend keeps.
 */
export function OpeningStep({
  step,
  opening,
  note,
  onNote,
  busy,
  noteErrors,
  onConfirm,
  onCancel,
}: StepProps) {
  const ask = ASKS[step];
  const required = step === "deny";
  const waits = ask.note !== undefined && noteProblems(note, required).length > 0;
  return (
    <Confirm
      title={ask.title(opening.id)}
      action={LABELS[step]}
      busy={busy || waits}
      onConfirm={onConfirm}
      onCancel={onCancel}
    >
      <p className="text-sm text-ink-secondary">{ask.says}</p>
      {ask.note && (
        <NoteField
          label={ask.note}
          required={required}
          value={note}
          refused={noteErrors}
          onChange={onNote}
        />
      )}
    </Confirm>
  );
}

const Quiet = ({ children }: { children: ReactNode }) => (
  <span className="text-ink-tertiary">{children}</span>
);
