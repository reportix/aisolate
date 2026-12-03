"use client";

import { Banner, Button, Chip, Field, Section, cx, fieldClass } from "@aisolate/ui";
import { useState } from "react";
import { type Action, MOST_NOTE_CHARS, chars, noteProblems, stateLabel } from "@/lib/build";
import { differences, type Compared } from "@/lib/differences";
import { number } from "@/lib/text";
import type { BuiltVersion } from "@/lib/types";
import { Confirm } from "./Confirm";
import { DefinitionRow, MonoChips } from "./Definition";

type Props = {
  /** The request as the reviewer reads it: an approval names this read, by its `updated_at`. */
  request: BuiltVersion;
  /** Its test exchanges so far, every tester's (counts.exchanges); null when they could not be counted. */
  exchanges: number | null;
  /** What the reviewer may do, as reviewActions gives it: each step shows only when given. */
  actions: Action[];
  busy: boolean;
  /** What the backend refused in a refusal's note. */
  noteErrors: string[];
  onApprove: () => void;
  onRefuse: (note: string) => void;
};

/**
 * A request for publication as its reviewer reads it: what it changes from the version it follows
 * (the two prompts side by side, the two models, the tools kept and left out), its builder, its
 * testers, the builder's note and how many test exchanges ran; then Approve and Refuse, a refusal
 * with a note saying why. An Invalid request shows why and cannot be approved: refusing it returns
 * it to its builder, who repairs it.
 */
export function PublicationReview({
  request,
  exchanges,
  actions,
  busy,
  noteErrors,
  onApprove,
  onRefuse,
}: Props) {
  const [refusing, setRefusing] = useState(false);
  const { prompt, model, tools } = differences(request);
  const { opened } = request;
  const listed = (name: string) => opened.tools.find((t) => t.name === name);
  // A model by its id and the model it serves, never by its URL: what the editor showed its builder.
  const modelOf = (id: string) => {
    if (!id) return `${opened.version}'s own model`;
    const offered = opened.models.find((m) => m.id === id);
    return offered ? `${id} — ${offered.model}` : `${id} — not offered any more`;
  };
  const steps = actions.filter((a) => a === "approve" || a === "refuse");
  const openedSide = `${opened.version}, opened for building`;
  const builtSide = `${request.version}, to publish`;

  return (
    <div className="grid gap-6">
      {request.invalid_reason && (
        <Banner
          message={
            // A refusal returns a request alone: past its review, an Invalid version just runs nothing.
            steps.includes("refuse")
              ? `Invalid, so it cannot be approved: ${request.invalid_reason}. Refusing it returns it to its builder, who repairs it.`
              : `Invalid, so it runs nothing: ${request.invalid_reason}.`
          }
        />
      )}

      <Section title="Request">
        <dl className="divide-y divide-hairline">
          <DefinitionRow label="Description">
            {request.description || <span className="text-ink-tertiary">none</span>}
          </DefinitionRow>
          <DefinitionRow label="Builder">{request.built_by}</DefinitionRow>
          <DefinitionRow label="Testers">
            <MonoChips names={request.testers ?? []} />
          </DefinitionRow>
          <DefinitionRow label="Builder's note">
            {request.publication_note ? (
              <span className="whitespace-pre-wrap">{request.publication_note}</span>
            ) : (
              <span className="text-ink-tertiary">none</span>
            )}
          </DefinitionRow>
          <DefinitionRow label="Test exchanges">
            {exchanges === null ? (
              <span className="text-ink-tertiary">could not be counted</span>
            ) : (
              <span className="tabular-nums">{number(exchanges)}</span>
            )}
          </DefinitionRow>
        </dl>
      </Section>

      <Section
        title="Prompt"
        description={`${opened.version}'s as it is now, then this version's.`}
        action={<ChangedChip compared={prompt} />}
      >
        <div className="grid divide-y divide-hairline sm:grid-cols-2 sm:divide-x sm:divide-y-0">
          <Column heading={openedSide} text={prompt.opened} />
          <Column heading={builtSide} text={prompt.built} />
        </div>
      </Section>

      <Section title="Model" action={<ChangedChip compared={model} />}>
        <dl className="divide-y divide-hairline">
          <DefinitionRow label={openedSide}>{modelOf(model.opened)}</DefinitionRow>
          <DefinitionRow label={builtSide}>{modelOf(model.built)}</DefinitionRow>
        </dl>
      </Section>

      <Section
        title="Tools"
        description={`Among those ${opened.version} lists: those this version keeps, and those its builder left out.`}
      >
        <dl className="divide-y divide-hairline">
          <DefinitionRow label="Kept">
            {tools.kept.length === 0 ? (
              <span className="text-ink-tertiary">none</span>
            ) : (
              <ul className="grid gap-2">
                {tools.kept.map((name) => {
                  const tool = listed(name);
                  return (
                    <li key={name} className="grid gap-0.5">
                      <span className="font-medium">{name}</span>
                      <span className="text-ink-secondary">
                        {tool ? tool.description : "not offered any more"}
                      </span>
                      {tool && (
                        <span className="text-xs text-ink-tertiary">
                          {tool.data_source ? `reads ${tool.data_source}` : "reads no data source"}
                        </span>
                      )}
                    </li>
                  );
                })}
              </ul>
            )}
          </DefinitionRow>
          <DefinitionRow label="Left out">
            <MonoChips names={tools.dropped} />
          </DefinitionRow>
        </dl>
      </Section>

      {request.state !== "awaiting_approval" ? (
        <p className="text-sm text-ink-secondary">
          {`It awaits no approval any more: it is ${stateLabel(request)}.`}
        </p>
      ) : refusing ? (
        <Refusal
          version={request.version}
          busy={busy}
          errors={noteErrors}
          onRefuse={onRefuse}
          onCancel={() => setRefusing(false)}
        />
      ) : (
        steps.length > 0 && (
          <div className="flex flex-wrap gap-2">
            {steps.includes("approve") && (
              <Button disabled={busy} onClick={onApprove}>
                Approve
              </Button>
            )}
            {steps.includes("refuse") && (
              <Button variant="secondary" disabled={busy} onClick={() => setRefusing(true)}>
                Refuse
              </Button>
            )}
          </div>
        )
      )}
    </div>
  );
}

/** Whether one choice differs from the opened version's. */
function ChangedChip({ compared }: { compared: Compared }) {
  return <Chip>{compared.changed ? "Changed" : "Unchanged"}</Chip>;
}

/** One of the two prompts, as written. */
function Column({ heading, text }: { heading: string; text: string }) {
  return (
    <div className="grid min-w-0 content-start gap-2 px-4 py-3">
      <h3 className="text-xs text-ink-tertiary">{heading}</h3>
      {text ? (
        <p className="text-sm whitespace-pre-wrap wrap-anywhere">{text}</p>
      ) : (
        <p className="text-sm text-ink-tertiary">none</p>
      )}
    </div>
  );
}

type RefusalProps = {
  version: string;
  busy: boolean;
  errors: string[];
  onRefuse: (note: string) => void;
  onCancel: () => void;
};

/**
 * Refusing: the note its builder reads, required and at most 2000 characters. Refuse waits for
 * one; a note too long says so as it is typed, as the backend would.
 */
function Refusal({ version, busy, errors, onRefuse, onCancel }: RefusalProps) {
  const [note, setNote] = useState("");
  const problems = noteProblems(note, true);
  // An empty note is how every refusal starts: it keeps Refuse waiting, it is no error yet.
  const shown = errors.length > 0 ? errors : problems.filter((p) => p !== "note: required");
  const length = chars(note);
  return (
    <Confirm
      title={`Refuse ${version}`}
      action="Refuse"
      busy={busy || problems.length > 0}
      onConfirm={() => onRefuse(note)}
      onCancel={onCancel}
    >
      <p className="text-sm text-ink-secondary">
        Say why: it returns to its builder as a draft, with your note beside it, for them to change
        and ask again.
      </p>
      <Field id="field-note" label="Why you refuse it" errors={shown}>
        <textarea
          id="field-note"
          aria-invalid={shown.length > 0 || undefined}
          aria-describedby="field-note-error"
          // Opened from the Refuse button, the panel takes the focus where the reviewer types.
          autoFocus
          rows={4}
          className={cx(fieldClass, "resize-y")}
          value={note}
          onChange={(e) => setNote(e.target.value)}
        />
        <p
          className={cx(
            "justify-self-end text-xs tabular-nums",
            length > MOST_NOTE_CHARS ? "text-error" : "text-ink-tertiary",
          )}
        >
          {`${length} / ${MOST_NOTE_CHARS}`}
        </p>
      </Field>
    </Confirm>
  );
}
