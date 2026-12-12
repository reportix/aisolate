"use client";

import { AlertIcon, Button, cx, fieldClass, trimSlash } from "@aisolate/ui";
import { env } from "@/lib/env";
import type { AirlockVersion, Borrower, Lending, Move } from "@/lib/types";
import { byVersionName, isGateway } from "@/lib/version";

/**
 * What the airlock's Edit offers a lending: the versions it may name, each with its own tools
 * ({@link lendingVersionsOf}), and what moving the lending to each would take, from the lending's
 * answer.
 */
export type LendingOption = { versions: { version: string; tools: string[] }[]; moves: Move[] };

/** The lending field's control props, as useProblems gives them. */
type Control = {
  id: string;
  "aria-invalid"?: boolean;
  "aria-describedby": string;
  autoComplete: string;
  onBlur: () => void;
  onInput: () => void;
};

/**
 * The versions a lending may name, by name, each with the tools it lists that are its own: the
 * airlock's chat versions that are no draft, and its connectors, which offer their tool server's.
 * A gateway runs no tool, a draft or one awaiting approval answers its testers alone, and a
 * borrowed tool (`<airlock>/<tool>`) is never lent onward. A stopped version may be named, as the
 * backend has it: it lends nothing while it runs nothing.
 */
export const lendingVersionsOf = (versions: AirlockVersion[]): LendingOption["versions"] =>
  versions
    .filter((v) => !isGateway(v) && v.state !== "draft" && v.state !== "awaiting_approval")
    .sort((a, b) => byVersionName(a.version, b.version))
    .map((v) => ({ version: v.version, tools: v.form.tools.filter((t) => !t.includes("/")) }));

/**
 * The lending as the form edits it: a copy of the stored one, never changed by opening the form,
 * or a new one with no version chosen, so the person picks it on purpose, and no entry.
 */
export const draftOf = (stored: Lending | null): Lending =>
  stored
    ? { version: stored.version, to: stored.to.map((e) => ({ ...e, tools: [...e.tools] })) }
    : { version: "", to: [] };

/**
 * What a save sends: the version and the entries, their ids trimmed as every form trims what is
 * typed. With no entry, null when the stored lending had entries, which withdraws every one: only
 * removing them by hand gets there, and the form says so first. A stored block with no entry,
 * which a deploy may write, goes back as written, with the version the form holds.
 */
export const lendingOf = (draft: Lending, stored: Lending | null): Lending | null => {
  if (draft.to.length === 0) {
    return stored && stored.to.length === 0 ? { version: draft.version, to: [] } : null;
  }
  return {
    version: draft.version,
    to: draft.to.map((e) => ({ space: e.space.trim(), airlock: e.airlock.trim(), tools: e.tools })),
  };
};

/** A borrowing airlock as the lending's pages name it: finance/workforce-cost. */
const named = (b: Borrower) => `${b.space}/${b.airlock}`;
const namesOf = (borrowers: Borrower[]) => borrowers.map(named).join(", ");

/**
 * What the save withdraws, in one sentence said before it is sent, so a withdrawal is never
 * silent: every tool when no entry is left of a lending that lends, else what the airlocks whose
 * entries are gone are lent; null when it withdraws no entry.
 */
function withdrawalOf(stored: Lending | null, draft: Lending): string | null {
  const before = stored?.to ?? [];
  if (before.length === 0) return null;
  const sent = lendingOf(draft, stored)?.to ?? [];
  if (sent.length === 0) return "Saving withdraws every tool this airlock lends.";
  const gone = before.filter(
    (e) => !sent.some((s) => s.space === e.space && s.airlock === e.airlock),
  );
  return gone.length > 0
    ? `Saving withdraws every tool this airlock lends to ${namesOf(gone)}.`
    : null;
}

/**
 * What moving the lending to `version` takes from whom, a sentence each, from the backend's moves
 * of the stored lending: none for the version it names.
 */
function moveLines(moves: Move[], stored: Lending | null, version: string): string[] {
  if (!stored || version === stored.version) return [];
  const move = moves.find((m) => m.version === version);
  if (!move) return [];
  return [
    ...move.lacks.map((a) => `${version} lacks ${a.tool}, lent to ${namesOf(a.borrowers)}.`),
    ...move.changed.map(
      (a) => `${version} has another input schema for ${a.tool}, lent to ${namesOf(a.borrowers)}.`,
    ),
  ];
}

/** The entry a `lending.to[i]…` problem names; null for one about the whole lending. */
const entryOf = (problem: string) => {
  const at = /^lending\.to\[(\d+)\]/.exec(problem);
  return at ? Number(at[1]) : null;
};

/**
 * docs/lending.md, linked as the website links the repository's pages: on the source this
 * AIsolate is built from, opened beside the form as the Help menu's links are.
 */
const lendingDocs = () => `${trimSlash(env.sourceUrl)}/blob/main/docs/lending.md`;

/**
 * Problems shown whole, as the kit's field errors look: the kit's cut a problem before its first
 * colon, and a lending's sentence may hold one late (`… is a borrowed tool: no tool is lent onward`).
 */
function Problems({ id, items }: { id?: string; items: string[] }) {
  return (
    <div id={id} className="empty:hidden">
      {items.length > 0 && (
        <ul className="grid gap-0.5 text-xs text-error">
          {items.map((e) => (
            <li key={e} className="flex gap-1">
              <AlertIcon size={12} className="mt-0.5 shrink-0" />
              {e}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

type Props = {
  option: LendingOption;
  /** The lending as saved: what the save withdraws, and what a move takes, are said against it. */
  stored: Lending | null;
  value: Lending;
  onChange: (next: Lending) => void;
  /** The version select takes them; every other control their blur and edit. */
  control: Control;
  /** The lending's problems: one naming an entry shows under it, the others under the version. */
  errors: string[];
};

/**
 * An airlock's lending in its Edit: the version whose tools it lends, from its chat versions that
 * are no draft and its connectors, and an entry per borrowing airlock, with its space and the tools lent to it,
 * ticked among the version's own. A tool an entry holds that the version does not list stays
 * ticked and says so, so it can be taken off, and a stored version that can lend no more stays
 * chosen with one note on it; nothing is dropped unless a person takes it off, and what the save
 * withdraws is said before it is sent.
 */
export function LendingFields({ option, stored, value, onChange, control, errors }: Props) {
  const { id } = control;
  // Every control's edit hides the server's problems, as the field's own control does.
  const edits = {
    autoComplete: control.autoComplete,
    onBlur: control.onBlur,
    onInput: control.onInput,
  };
  const offered = option.versions.map((v) => v.version);
  // A version named that cannot lend (gone, a draft again, a gateway) has no tools to tick among:
  // one note on it, rather than every ticked tool reading as one it lacks.
  const cannotLend = value.version !== "" && !offered.includes(value.version);
  const tools = option.versions.find((v) => v.version === value.version)?.tools ?? [];
  const setEntry = (i: number, entry: Lending["to"][number]) =>
    onChange({ ...value, to: value.to.map((e, j) => (j === i ? entry : e)) });
  // An entry added or removed shifts the indexes the server's problems name: they go too.
  const setEntries = (to: Lending["to"]) => {
    control.onInput();
    onChange({ ...value, to });
  };
  const loose = errors.filter((e) => {
    const at = entryOf(e);
    return at === null || at >= value.to.length;
  });
  const notes = [
    ...(cannotLend
      ? [
          `${value.version} cannot lend: a lending names a chat version of this airlock that is no draft, or a connector.`,
        ]
      : []),
    ...moveLines(option.moves, stored, value.version),
  ];
  const withdrawal = withdrawalOf(stored, value);

  return (
    <fieldset className="grid gap-4">
      <legend className="mb-1 text-sm font-medium text-ink">
        Lending<span className="font-normal text-ink-tertiary"> (optional)</span>
      </legend>
      <p id={`${id}-help`} className="text-sm text-ink-secondary">
        {
          "A lending lends this airlock's rows to another team's airlock, its handlers and its model: name each borrowing airlock with its space, and tick the tools of the version it may call. "
        }
        <a
          href={lendingDocs()}
          target="_blank"
          rel="noopener noreferrer"
          className="text-pen underline"
        >
          How lending works
        </a>
      </p>
      <div className="grid gap-1">
        <label htmlFor={id} className="text-sm font-medium text-ink">
          Version
        </label>
        <select
          {...control}
          // Its problems, then what choosing it means, then the help.
          aria-describedby={`${id}-error ${id}-note ${id}-help`}
          className={fieldClass}
          value={value.version}
          onChange={(e) => onChange({ ...value, version: e.target.value })}
        >
          {value.version === "" && (
            <option value="" disabled>
              {offered.length > 0 ? "Choose a version" : "No version can lend yet"}
            </option>
          )}
          {offered.map((v) => (
            <option key={v} value={v}>
              {v}
            </option>
          ))}
          {/* The stored version stays chosen when it can lend no more, rather than show another. */}
          {cannotLend && <option value={value.version}>{`${value.version} (cannot lend)`}</option>}
        </select>
        <Problems id={`${id}-error`} items={loose} />
        <div id={`${id}-note`} className="empty:hidden">
          {notes.length > 0 && (
            <ul className="grid gap-0.5 text-xs text-warn">
              {notes.map((m) => (
                <li key={m}>{m}</li>
              ))}
            </ul>
          )}
        </div>
      </div>
      {value.to.map((entry, i) => {
        const ticks = cannotLend
          ? entry.tools
          : [...tools, ...entry.tools.filter((t) => !tools.includes(t))];
        const at = `${id}-${i}`;
        const mine = errors.filter((e) => entryOf(e) === i);
        // Each control described by its entry's problems, and marked by those naming its part.
        const about = (part: "space" | "airlock" | "tools") => ({
          "aria-describedby": `${at}-error`,
          "aria-invalid": mine.some((e) => e.startsWith(`lending.to[${i}].${part}`)) || undefined,
        });
        return (
          // Entries have no id of their own; every value they show is the draft's.
          <fieldset key={i} className="grid gap-3 rounded border border-hairline p-3">
            <legend className="px-1 text-sm font-medium text-ink">{`Borrowing airlock ${i + 1}`}</legend>
            <div className="grid gap-3 sm:grid-cols-2">
              <div className="grid gap-1">
                <label htmlFor={`${at}-space`} className="text-sm font-medium text-ink">
                  Space
                </label>
                <input
                  {...edits}
                  {...about("space")}
                  id={`${at}-space`}
                  className={fieldClass}
                  placeholder="the borrowing airlock's space"
                  value={entry.space}
                  onChange={(e) => setEntry(i, { ...entry, space: e.target.value })}
                />
              </div>
              <div className="grid gap-1">
                <label htmlFor={`${at}-airlock`} className="text-sm font-medium text-ink">
                  Airlock
                </label>
                <input
                  {...edits}
                  {...about("airlock")}
                  id={`${at}-airlock`}
                  className={fieldClass}
                  placeholder="its id"
                  value={entry.airlock}
                  onChange={(e) => setEntry(i, { ...entry, airlock: e.target.value })}
                />
              </div>
            </div>
            <div role="group" aria-labelledby={`${at}-tools`} className="grid gap-2">
              <span id={`${at}-tools`} className="text-sm font-medium text-ink">
                Tools
              </span>
              {ticks.map((tool, k) => (
                <label key={tool} className="flex items-start gap-2">
                  <input
                    {...edits}
                    {...about("tools")}
                    id={`${at}-tool-${k}`}
                    type="checkbox"
                    value={tool}
                    checked={entry.tools.includes(tool)}
                    onChange={(e) =>
                      setEntry(i, {
                        ...entry,
                        tools: e.target.checked
                          ? [...entry.tools, tool]
                          : entry.tools.filter((t) => t !== tool),
                      })
                    }
                    className="mt-0.5 size-4 shrink-0"
                  />
                  <span className="grid gap-0.5">
                    <span className="text-sm font-medium">{tool}</span>
                    {!cannotLend && !tools.includes(tool) && (
                      <span className="text-xs text-error">
                        {value.version ? `not a tool of ${value.version}` : "no version chosen"}
                      </span>
                    )}
                  </span>
                </label>
              ))}
              {ticks.length === 0 && (
                <p className="text-sm text-ink-tertiary">
                  {value.version === ""
                    ? "Choose the version first."
                    : cannotLend
                      ? "Choose a version that can lend."
                      : `${value.version} lists no tool of its own.`}
                </p>
              )}
            </div>
            <Problems id={`${at}-error`} items={mine} />
            <div>
              <Button
                variant="secondary"
                aria-label={`Remove borrowing airlock ${i + 1}`}
                onClick={() => setEntries(value.to.filter((_, j) => j !== i))}
              >
                Remove
              </Button>
            </div>
          </fieldset>
        );
      })}
      <div>
        <Button
          variant="secondary"
          onClick={() => setEntries([...value.to, { space: "", airlock: "", tools: [] }])}
        >
          Add a borrowing airlock
        </Button>
      </div>
      {/* Always in the page, so a sentence that appears is announced. */}
      <p
        role="status"
        className={cx(
          "text-sm empty:hidden",
          withdrawal ? "font-medium text-warn" : "text-ink-tertiary",
        )}
      >
        {withdrawal ?? (value.to.length === 0 ? "It lends no tool." : "")}
      </p>
    </fieldset>
  );
}
