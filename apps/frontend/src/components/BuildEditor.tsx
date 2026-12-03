"use client";

import { AlertIcon, Banner, Field, cx, fieldClass } from "@aisolate/ui";
import { useState } from "react";
import { EDITOR_FIELDS, buildProblems, chars, sameEmail } from "@/lib/build";
import type { BuildForm, OpenedVersion } from "@/lib/types";
import { FormColumn, useProblems } from "./FormProblems";

const NOT_OFFERED = "not offered any more";

/** The textarea's lines, trimmed, the blank ones dropped: one e-mail a line. */
const linesOf = (text: string) =>
  text
    .split("\n")
    .map((line) => line.trim())
    .filter(Boolean);

type Props = {
  /** The version it follows, as it is now: the models and tools it may choose among. */
  opened: OpenedVersion;
  initial: BuildForm;
  /** A draft already saved: its name is fixed. */
  existing?: boolean;
  /** Its builder's e-mail: always a tester, shown and not removable. */
  builder: string;
  /** Why it runs nothing, as the backend wrote it; a save that fits repairs it. */
  invalidReason?: string | null;
  /** The primary's words. */
  label: string;
  /** The save's errors of its fields, as splitErrors sorts them; the rest are the page's banner's. */
  errors: string[];
  busy: boolean;
  onSubmit: (form: BuildForm) => void;
  onCancel: () => void;
};

/**
 * A built version as its builder edits it: its name, a description, the model among those its
 * airlock sees (by id and name, never a URL or a credential), the prompt within its limit, the tools
 * the opened version lists (each with what it does and the data source it reads), and its testers.
 * A model or a tool stored and no longer offered stays shown, so the builder can choose again.
 */
export function BuildEditor({
  opened,
  initial,
  existing,
  builder,
  invalidReason,
  label,
  errors,
  busy,
  onSubmit,
  onCancel,
}: Props) {
  const [draft, setDraft] = useState({
    ...initial,
    others: initial.testers.filter((t) => !sameEmail(t, builder)).join("\n"),
  });
  const form: BuildForm = {
    airlock_id: initial.airlock_id,
    from: initial.from,
    version: draft.version.trim(),
    description: draft.description.trim(),
    llm: draft.llm,
    prompt: draft.prompt,
    tools: draft.tools,
    testers: [...(builder ? [builder] : []), ...linesOf(draft.others)],
  };
  const problems = useProblems(
    EDITOR_FIELDS,
    buildProblems(form, opened.max_prompt_chars, Boolean(existing)),
    errors,
  );
  const length = chars(draft.prompt);
  const offered = opened.models.some((m) => m.id === draft.llm);
  const gone = draft.tools.filter((t) => !opened.tools.some((o) => o.name === t));
  const tools = [
    ...opened.tools.map((t) => ({
      name: t.name,
      about: t.description,
      reads: t.data_source ? `reads ${t.data_source}` : "reads no data source",
    })),
    ...gone.map((name) => ({ name, about: NOT_OFFERED, reads: null })),
  ];
  const toggle = (name: string) =>
    setDraft({
      ...draft,
      tools: draft.tools.includes(name)
        ? draft.tools.filter((t) => t !== name)
        : [...draft.tools, name],
    });
  const toolErrors = problems.field("tools").errors;

  return (
    <FormColumn
      problems={problems}
      onSubmit={() => onSubmit(form)}
      busy={busy}
      label={label}
      onCancel={onCancel}
    >
      {invalidReason && (
        <Banner
          message={`Invalid, so it runs nothing: ${invalidReason}. Save it with choices that fit to repair it.`}
        />
      )}
      <Field
        {...problems.field("name")}
        label="Name"
        help={
          existing
            ? undefined
            : "Lowercase letters, digits and dashes; it ends the version's endpoint, so it cannot change once saved."
        }
      >
        <input
          {...problems.control("name")}
          className={cx(fieldClass, "read-only:bg-desk")}
          readOnly={existing}
          value={draft.version}
          onChange={(e) => setDraft({ ...draft, version: e.target.value })}
        />
      </Field>
      <Field {...problems.field("description")} label="Description" optional>
        <textarea
          {...problems.control("description")}
          rows={2}
          className={cx(fieldClass, "resize-y")}
          value={draft.description}
          onChange={(e) => setDraft({ ...draft, description: e.target.value })}
        />
      </Field>
      <Field
        {...problems.field("llm")}
        label="Model"
        help="The models this airlock sees, each by its id and the model it serves."
      >
        <select
          {...problems.control("llm")}
          className={fieldClass}
          value={draft.llm}
          onChange={(e) => setDraft({ ...draft, llm: e.target.value })}
        >
          {!draft.llm && (
            <option value="" disabled>
              Pick a model
            </option>
          )}
          {draft.llm && !offered && (
            <option value={draft.llm}>{`${draft.llm} — ${NOT_OFFERED}`}</option>
          )}
          {opened.models.map((m) => (
            <option key={m.id} value={m.id}>{`${m.id} — ${m.model}`}</option>
          ))}
        </select>
      </Field>
      <Field
        {...problems.field("prompt")}
        label="Prompt"
        help={`What the model is told before every exchange; at most ${opened.max_prompt_chars} characters.`}
      >
        <textarea
          {...problems.control("prompt")}
          rows={12}
          className={cx(fieldClass, "resize-y")}
          value={draft.prompt}
          onChange={(e) => setDraft({ ...draft, prompt: e.target.value })}
        />
        {/* Counted as the backend counts it: in characters, not in UTF-16 units. */}
        <p
          className={cx(
            "justify-self-end text-xs tabular-nums",
            length > opened.max_prompt_chars ? "text-error" : "text-ink-tertiary",
          )}
        >
          {`${length} / ${opened.max_prompt_chars}`}
        </p>
      </Field>
      <fieldset className="grid gap-1" aria-describedby="field-tools-error">
        <legend className="mb-1 text-sm font-medium text-ink">Tools</legend>
        <div className="grid gap-3">
          {tools.map((t, i) => (
            <label key={t.name} className="flex items-start gap-2 text-sm">
              <input
                {...problems.control("tools")}
                // The first takes the field's id: a refused save focuses it.
                id={i === 0 ? "field-tools" : `field-tools-${i}`}
                type="checkbox"
                className="mt-0.5"
                checked={draft.tools.includes(t.name)}
                onChange={() => toggle(t.name)}
              />
              <span className="grid gap-0.5">
                <span className="font-medium">{t.name}</span>
                <span className="text-ink-secondary">{t.about}</span>
                {t.reads && <span className="text-xs text-ink-tertiary">{t.reads}</span>}
              </span>
            </label>
          ))}
        </div>
        <ul id="field-tools-error" className="grid gap-0.5 text-xs text-error empty:hidden">
          {toolErrors.map((e) => (
            <li key={e} className="flex gap-1">
              <AlertIcon size={12} className="mt-0.5 shrink-0" />
              {e.slice(e.indexOf(":") + 1).trim()}
            </li>
          ))}
        </ul>
      </fieldset>
      <Field
        {...problems.field("testers")}
        label="Testers"
        help="Who may ask the draft, one e-mail a line; each still needs a role its airlock admits. You always may."
        optional
      >
        <div className="grid gap-2">
          {builder && (
            <p className={cx(fieldClass, "bg-desk text-ink-secondary")}>
              {builder}
              <span className="text-ink-tertiary"> · you, always</span>
            </p>
          )}
          <textarea
            {...problems.control("testers")}
            rows={4}
            className={cx(fieldClass, "resize-y")}
            placeholder="name@example.com"
            value={draft.others}
            onChange={(e) => setDraft({ ...draft, others: e.target.value })}
          />
        </div>
      </Field>
    </FormColumn>
  );
}
