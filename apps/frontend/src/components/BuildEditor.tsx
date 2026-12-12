"use client";

import { AlertIcon, Banner, Field, cx, fieldClass } from "@aisolate/ui";
import { useState } from "react";
import {
  EDITOR_FIELDS,
  MOST_DESCRIPTION_CHARS,
  MOST_TESTERS,
  buildProblems,
  chars,
  otherTesters,
  sentForm,
  type EditorDraft,
} from "@/lib/build";
import type { BuildForm, OpenedVersion } from "@/lib/types";
import { FormColumn, useProblems } from "./FormProblems";

const NOT_OFFERED = "not offered any more";

/** What the editor says in place of a select with nothing in it. */
const NO_MODEL =
  "No model is offered: a developer of the space defines one on the airlock or the space, or the admin one for all of AIsolate.";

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
  const [draft, setDraft] = useState<EditorDraft>({
    ...initial,
    others: otherTesters(initial.testers, builder),
  });
  const form = sentForm(draft, builder);
  const problems = useProblems(
    EDITOR_FIELDS,
    buildProblems(form, opened.max_prompt_chars, Boolean(existing)),
    errors,
  );
  const length = chars(draft.prompt);
  // The description as it is sent, trimmed: the count the limit is checked against.
  const described = chars(form.description);
  const offered = opened.models.some((m) => m.id === draft.llm);
  const gone = draft.tools.filter((t) => !opened.tools.some((o) => o.name === t));
  const tools = [
    ...opened.tools.map((t) => ({
      name: t.name,
      about: t.description,
      // A borrowed tool says who lends it, never whether it is lent: that is for its lender to say; except, in the positive, the outside mark.
      reads: t.lender
        ? `lent by the airlock ${t.lender}${t.outside ? ", an outside tool server" : ""}`
        : t.data_source
          ? `reads ${t.data_source}`
          : "reads no data source",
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
      <Field
        {...problems.field("description")}
        label="Description"
        help={`At most ${MOST_DESCRIPTION_CHARS} characters.`}
        optional
      >
        <textarea
          {...problems.control("description")}
          rows={2}
          className={cx(fieldClass, "resize-y")}
          value={draft.description}
          onChange={(e) => setDraft({ ...draft, description: e.target.value })}
        />
        <p
          className={cx(
            "justify-self-end text-xs tabular-nums",
            described > MOST_DESCRIPTION_CHARS ? "text-error" : "text-ink-tertiary",
          )}
        >
          {`${described} / ${MOST_DESCRIPTION_CHARS}`}
        </p>
      </Field>
      <Field
        {...problems.field("llm")}
        label="Model"
        help="The models this airlock sees, each by its id and the model it serves."
      >
        {opened.models.length === 0 ? (
          <p id="field-llm" className="text-sm text-ink-secondary">
            {NO_MODEL}
          </p>
        ) : (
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
        )}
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
        help={`Who may ask the draft besides you, one e-mail a line, at most ${MOST_TESTERS} with you. Each of them, you included, asks it only with a role its airlock admits, signed in where the chat signs in.`}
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
