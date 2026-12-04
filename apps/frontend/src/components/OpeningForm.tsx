"use client";

import { AlertIcon, Field, cx, fieldClass } from "@aisolate/ui";
import { useState } from "react";
import { MOST_NOTE_CHARS, chars } from "@/lib/build";
import { type OpeningForm, requestProblems, scopeLabel } from "@/lib/openings";
import { FormColumn, useProblems } from "./FormProblems";

/**
 * The request's fields and their labels, in the form's order, by the backend's names. The scope's
 * two fields are its one set of choices.
 */
export const REQUEST_FIELDS: Record<string, string> = {
  key_id: "Key id",
  from: "From",
  to: "To",
  space: "Scope",
  airlock: "Scope",
  reason: "Reason",
};

/**
 * The request an address names, as an audit line's Request opening writes it: its key id, its
 * day as `from` and `to`, its space and airlock; the rest empty.
 */
export function requestFromAddress(search: string): OpeningForm {
  const q = new URLSearchParams(search);
  const named = (key: string) => q.get(key) ?? "";
  return {
    key_id: named("key_id"),
    from: named("from"),
    to: named("to"),
    space: named("space"),
    airlock: named("airlock"),
    reason: "",
  };
}

type Scope = "every" | "space" | "airlock";

type Props = {
  /** As requestFromAddress reads it: the scopes it names are those offered. */
  initial: OpeningForm;
  /** The backend's problems with its fields, as splitErrors sorts them; the rest are the page's banner's. */
  errors: string[];
  busy: boolean;
  onSubmit: (form: OpeningForm) => void;
  onCancel: () => void;
};

/**
 * A request to read one person's audit text: the key a sealed line names, the period in whole UTC
 * days, the scope among every space and those of the line it came from, first the narrowest, and
 * the reason the approver reads, counted as a note is.
 */
export function OpeningRequestForm({ initial, errors, busy, onSubmit, onCancel }: Props) {
  // An airlock goes only with its space: an address naming it alone offers every space alone.
  const space = initial.space;
  const airlock = space ? initial.airlock : "";
  const offered: [Scope, string][] = [
    ["every", scopeLabel({ space: null, airlock: null })],
    ...(space ? [["space", scopeLabel({ space, airlock: null })] as [Scope, string]] : []),
    ...(airlock ? [["airlock", scopeLabel({ space, airlock })] as [Scope, string]] : []),
  ];
  const [draft, setDraft] = useState({
    key_id: initial.key_id,
    from: initial.from,
    to: initial.to,
    scope: offered[offered.length - 1][0],
    reason: initial.reason,
  });
  const form: OpeningForm = {
    key_id: draft.key_id.trim(),
    from: draft.from,
    to: draft.to,
    space: draft.scope === "every" ? "" : space,
    airlock: draft.scope === "airlock" ? airlock : "",
    reason: draft.reason,
  };
  const problems = useProblems(REQUEST_FIELDS, requestProblems(form), errors);
  const scopeErrors = [...problems.field("space").errors, ...problems.field("airlock").errors];
  const length = chars(draft.reason);
  const choose = (scope: Scope) => {
    // A new scope answers what the backend said of either of its fields.
    problems.control("space").onInput();
    problems.control("airlock").onInput();
    setDraft({ ...draft, scope });
  };

  return (
    <FormColumn
      problems={problems}
      onSubmit={() => onSubmit(form)}
      busy={busy}
      label="Request opening"
      onCancel={onCancel}
    >
      <Field
        {...problems.field("key_id")}
        label="Key id"
        help="The person's key, as a sealed audit line names it: pk_ and 16 hex digits."
      >
        <input
          {...problems.control("key_id")}
          className={cx(fieldClass, "font-mono")}
          value={draft.key_id}
          onChange={(e) => setDraft({ ...draft, key_id: e.target.value })}
        />
      </Field>
      <div className="grid gap-5 sm:grid-cols-2">
        <Field {...problems.field("from")} label="From" help="The period's first day, in UTC.">
          <input
            {...problems.control("from")}
            type="date"
            className={fieldClass}
            value={draft.from}
            onChange={(e) => setDraft({ ...draft, from: e.target.value })}
          />
        </Field>
        <Field
          {...problems.field("to")}
          label="To"
          help="The period's last day, in UTC, included. The install sets how many days a period may hold."
        >
          <input
            {...problems.control("to")}
            type="date"
            className={fieldClass}
            value={draft.to}
            onChange={(e) => setDraft({ ...draft, to: e.target.value })}
          />
        </Field>
      </div>
      <fieldset className="grid gap-1" aria-describedby="field-scope-error">
        <legend className="mb-1 text-sm font-medium text-ink">Scope</legend>
        <div className="grid gap-2">
          {offered.map(([scope, label]) => (
            <label key={scope} className="flex items-center gap-2 text-sm">
              <input
                // A refused space or airlock focuses its own choice.
                id={scope === "every" ? "field-scope" : `field-${scope}`}
                type="radio"
                name="scope"
                aria-invalid={scopeErrors.length > 0 || undefined}
                checked={draft.scope === scope}
                onChange={() => choose(scope)}
              />
              {label}
            </label>
          ))}
        </div>
        <div id="field-scope-error" className="empty:hidden">
          {scopeErrors.length > 0 && (
            <ul className="grid gap-0.5 text-xs text-error">
              {scopeErrors.map((e) => (
                <li key={e} className="flex gap-1">
                  <AlertIcon size={12} className="mt-0.5 shrink-0" />
                  {e.slice(e.indexOf(":") + 1).trim()}
                </li>
              ))}
            </ul>
          )}
        </div>
      </fieldset>
      <Field
        {...problems.field("reason")}
        label="Reason"
        help="Why you need to read this person's text. The approver reads it, and it goes on the record."
      >
        <textarea
          {...problems.control("reason")}
          rows={4}
          className={cx(fieldClass, "resize-y")}
          value={draft.reason}
          onChange={(e) => setDraft({ ...draft, reason: e.target.value })}
        />
        {/* Counted as the backend counts it: in characters, not in UTF-16 units. */}
        <p
          className={cx(
            "justify-self-end text-xs tabular-nums",
            length > MOST_NOTE_CHARS ? "text-error" : "text-ink-tertiary",
          )}
        >
          {`${length} / ${MOST_NOTE_CHARS}`}
        </p>
      </Field>
    </FormColumn>
  );
}
