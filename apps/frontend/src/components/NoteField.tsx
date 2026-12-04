"use client";

import { Field, cx, fieldClass } from "@aisolate/ui";
import { MOST_NOTE_CHARS, chars, noteErrorsShown } from "@/lib/build";

type Props = {
  label: string;
  /** A refusal's note, which says why; a request's is optional. */
  required: boolean;
  value: string;
  /** What the backend refused of the note, in its words. */
  refused: string[];
  onChange: (note: string) => void;
};

/**
 * A note between a builder and a reviewer: its count against the limit in characters, as the
 * backend counts them, and under it what is wrong with it (noteErrorsShown). Opened from a row or a
 * button, it takes the focus where the note is typed.
 */
export function NoteField({ label, required, value, refused, onChange }: Props) {
  const errors = noteErrorsShown(refused, value, required);
  const length = chars(value);
  return (
    <Field id="field-note" label={label} optional={!required} errors={errors}>
      <textarea
        id="field-note"
        aria-invalid={errors.length > 0 || undefined}
        aria-describedby="field-note-error"
        autoFocus
        rows={4}
        className={cx(fieldClass, "resize-y")}
        value={value}
        onChange={(e) => onChange(e.target.value)}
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
  );
}
