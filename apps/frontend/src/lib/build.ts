import { Unauthorized, Unreachable, errorMessage } from "@aisolate/ui";
import { NOT_APPLIED } from "./notice";
import { mayChange } from "./roles";
import { plainErrors } from "./text";
import type {
  AirlockVersion,
  BuildForm,
  BuildSpace,
  BuiltState,
  BuiltVersion,
  OpenedVersion,
  Space,
} from "./types";
import { validateVersion } from "./validate";

/** What a building page offers on a built version: C3's steps, and Try it and building again. */
export type Action =
  "edit" | "try" | "ask" | "stop" | "restart" | "withdraw" | "rebuild" | "approve" | "refuse";

const STATES: Record<BuiltState, string> = {
  draft: "Draft",
  awaiting_approval: "Awaiting approval",
  published: "Published",
  stopped: "Stopped",
  withdrawn: "Withdrawn",
};

/** Where a built version stands, `Invalid · Published` while it runs nothing for a reason. */
export function stateLabel(v: Pick<BuiltVersion, "state" | "invalid_reason">): string {
  return v.invalid_reason ? `Invalid · ${STATES[v.state]}` : STATES[v.state];
}

/**
 * The letters A to Z lower-cased and nothing else, as the backend compares e-mails (R5): full
 * lower-casing would fold letters that only look the same into one person.
 */
const lowerAscii = (s: string) => s.replace(/[A-Z]/g, (c) => c.toLowerCase());

/** Whether two e-mails are one person's, as admission tells them apart. */
export const sameEmail = (a: string, b: string) => lowerAscii(a) === lowerAscii(b);

/** Whether `me` built it: the backend stores its builder lower-cased, a token may not be. */
export const builtBy = (v: Pick<BuiltVersion, "built_by">, me: string) =>
  me !== "" && sameEmail(v.built_by, me);

// Each list in the order the pages show them: the destructive step last.
const ORDER: Action[] = [
  "edit",
  "try",
  "ask",
  "stop",
  "restart",
  "rebuild",
  "approve",
  "refuse",
  "withdraw",
];

/** C3's steps its builder takes, by state. */
const OWN: Record<BuiltState, Action[]> = {
  draft: ["edit", "try", "ask", "stop", "withdraw"],
  awaiting_approval: ["try", "stop", "withdraw"],
  published: ["try", "rebuild", "withdraw"],
  stopped: ["restart", "withdraw"],
  withdrawn: [],
};

/** C3's steps a developer of the space and the admin take on any built version, by state. */
const REVIEW: Record<BuiltState, Action[]> = {
  draft: ["withdraw"],
  awaiting_approval: ["approve", "refuse", "withdraw"],
  published: ["withdraw"],
  stopped: ["withdraw"],
  withdrawn: [],
};

/**
 * What `me`, in `role`, may do to a built version: its builder's steps, and a developer's or the
 * admin's, both for a developer's own (R11). An Invalid version is neither asked for nor approved,
 * and not tried: it runs nothing, so a chat would answer from another version. Another builder's
 * is nothing: the backend answers it as a version that does not exist.
 */
export function actionsOf(v: BuiltVersion, me: string, role: BuildSpace["caller_role"]): Action[] {
  const allowed = new Set([
    ...(builtBy(v, me) ? OWN[v.state] : []),
    ...(role === "builder" ? [] : REVIEW[v.state]),
  ]);
  if (v.invalid_reason) {
    allowed.delete("ask");
    allowed.delete("approve");
    allowed.delete("try");
  }
  return ORDER.filter((a) => allowed.has(a));
}

/**
 * What the review of a request offers, as actionsOf gives it: approving it (never while it is
 * Invalid) and refusing it, to a developer of the space and the admin, while it awaits approval.
 */
export const reviewActions = (v: BuiltVersion, me: string, role: BuildSpace["caller_role"]) =>
  actionsOf(v, me, role).filter((a) => a === "approve" || a === "refuse");

/**
 * actionsOf on an airlock's page, which lists every builder's versions to its developers and the
 * admin: a request's review and the withdrawal. A builder's own steps are the Build page's, a
 * developer's own version included.
 */
export const actionsOnAirlockPage = (
  v: BuiltVersion,
  me: string,
  role: BuildSpace["caller_role"],
) => actionsOf(v, me, role).filter((a) => a === "approve" || a === "refuse" || a === "withdraw");

/**
 * Whether a version's header shows the switch that opens it for building: to who may change its
 * airlock, on a version a developer deployed code to. The backend refuses to open a version without
 * code and a built version, so neither is offered.
 */
export const opensForBuilding = (v: AirlockVersion, space: Space) =>
  mayChange(space, true) && v.jar !== null && v.built_from === null;

/**
 * Whether a published version can still be built from again: while the opened version it follows,
 * the same name in the same airlock, is among those the space has open (R10). Closed since, the
 * backend refuses the build.
 */
export const canBuildAgain = (
  v: Pick<BuiltVersion, "airlock_id" | "built_from">,
  opened: OpenedVersion[],
) => opened.some((o) => o.airlock_id === v.airlock_id && o.version === v.built_from);

/**
 * actionsOf on the Build page, which holds the space's opened versions: no new draft is offered
 * from a published version whose opened version was closed since.
 */
export const actionsOnBuildPage = (
  v: BuiltVersion,
  me: string,
  role: BuildSpace["caller_role"],
  opened: OpenedVersion[],
) => actionsOf(v, me, role).filter((a) => a !== "rebuild" || canBuildAgain(v, opened));

/**
 * Why a new draft cannot be built from `v`, in the backend's words, before its editor is filled:
 * only a published version of `me`'s, while the opened version it follows is open. Null when it
 * can.
 */
export function rebuildRefusal(v: BuiltVersion, me: string, opened: OpenedVersion[]) {
  if (v.state !== "published" || !builtBy(v, me)) {
    return `${v.version} is not a version of ${v.airlock_id} opened for building`;
  }
  if (!canBuildAgain(v, opened)) {
    return `${v.built_from}, which ${v.version} follows, is not opened for building any more`;
  }
  return null;
}

/**
 * Where a built version stands, in a sentence that says what can still change it and is true for
 * who reads it: its builder is told the steps that are theirs, a developer or the admin who did not
 * build it that those steps are its builder's. A published version is built from again only while
 * `opened`, the space's opened versions, holds the one it follows (R10): once that one is closed,
 * nobody can; with `opened` unread (null), the sentence holds either way.
 */
export function stateSentence(v: BuiltVersion, me: string, opened: OpenedVersion[] | null): string {
  const own = builtBy(v, me);
  switch (v.state) {
    case "draft":
      return "It is a draft, and only its builder edits it.";
    case "awaiting_approval":
      return own
        ? "It awaits approval, so it cannot be edited: stopping it and restarting it makes it a draft again."
        : "It awaits approval, so it cannot be edited: a refusal returns it to its builder as a draft.";
    case "published":
      if (opened === null) {
        return `It is published, so it cannot be edited: only its builder builds a new draft from it, and only while ${v.built_from} is opened for building.`;
      }
      if (!canBuildAgain(v, opened)) {
        return `It is published, so it cannot be edited, and no new draft can be built from it: ${v.built_from}, which it follows, is not opened for building any more.`;
      }
      return own
        ? "It is published, so it cannot be edited: a change is a new draft built from it."
        : "It is published, so it cannot be edited: only its builder builds a new draft from it.";
    case "stopped":
      return own
        ? "It is stopped, so it cannot be edited: restarting it makes it a draft again."
        : "It is stopped, so it cannot be edited: only its builder restarts it.";
    case "withdrawn":
      return "It is withdrawn, for good, and kept for the record.";
  }
}

/**
 * Where Try it opens: the sample chat on the version, by its airlock and name; null when the
 * AIsolate UI was built without the chat's address, or with one that is no URL.
 */
export function tryItUrl(chatUrl: string | undefined, v: BuiltVersion): string | null {
  if (!chatUrl) return null;
  let url: URL;
  try {
    url = new URL(chatUrl);
  } catch {
    return null;
  }
  url.searchParams.set("airlock", v.airlock_id);
  url.searchParams.set("version", v.version);
  return url.toString();
}

/**
 * A new version built from an opened one: a copy of its prompt, its model and the tools it lists,
 * the builder its one tester. Its model stays unpicked when it is none a built version may pick:
 * the opened version's own, which the backend sends as "".
 */
export function formFrom(opened: OpenedVersion, me: string): BuildForm {
  return {
    airlock_id: opened.airlock_id,
    from: opened.version,
    version: "",
    description: "",
    llm: opened.models.some((m) => m.id === opened.llm) ? opened.llm : "",
    prompt: opened.prompt,
    tools: opened.tools.map((t) => t.name),
    testers: [me],
  };
}

/**
 * A new draft from a published version its builder built: a copy of its prompt, model and tools,
 * built from it by name; the backend has it follow the same opened version.
 */
export const rebuildFrom = (published: BuiltVersion, me: string): BuildForm => ({
  ...formFrom(published.opened, me),
  from: published.version,
  llm: published.llm,
  prompt: published.prompt,
  tools: [...published.tools],
});

/**
 * Where a new version is built: from an opened version, or from a published one its builder built,
 * both named by airlock and name.
 */
export const newBuildHref = (spaceId: string, airlockId: string, from: string) =>
  `/builder/${spaceId}/new?${new URLSearchParams({ airlock: airlockId, from })}`;

/** A built version's form as stored: what its editor starts from, its builder its tester at least. */
export const formOf = (v: BuiltVersion): BuildForm => ({
  airlock_id: v.airlock_id,
  from: v.built_from,
  version: v.version,
  description: v.description,
  llm: v.llm,
  prompt: v.prompt,
  tools: [...v.tools],
  testers: v.testers ? [...v.testers] : [v.built_by],
});

/** A text's length as the backend counts a prompt and a note: in code points, not UTF-16 units. */
export const chars = (text: string) => [...text].length;

/** The most characters a note to a reviewer, or a reviewer's note, holds. */
export const MOST_NOTE_CHARS = 2000;

/** The most characters a built version's description holds, as a note. */
export const MOST_DESCRIPTION_CHARS = 2000;

/** The most testers a draft has, its builder among them. */
export const MOST_TESTERS = 200;

/**
 * Blank as the backend's Java `isBlank` reads it (Character.isWhitespace): the space separators
 * but the three no-break ones, the line and paragraph separators, tab to carriage return, and the
 * four information separators. JavaScript's `trim` would differ on both ends of that list.
 */
const BLANK = /^(?:(?![\u00a0\u2007\u202f])[\t-\r\u001c-\u001f\u2028\u2029\p{Zs}])*$/u;

/**
 * What the backend would refuse in a note, in its words: none where one is `required` (a
 * refusal's; a blank one is none), or one longer than a note may be.
 */
export function noteProblems(note: string, required: boolean): string[] {
  if (required && BLANK.test(note)) return ["note: required"];
  const length = chars(note);
  return length > MOST_NOTE_CHARS
    ? [`note: at most ${MOST_NOTE_CHARS} characters, not ${length}`]
    : [];
}

/**
 * What a note field shows under the note: what the backend refused of it when it refused it,
 * else what the UI finds as it is typed but an empty required note, which every note starts as:
 * it keeps the step waiting and is no error yet.
 */
export const noteErrorsShown = (refused: string[], note: string, required: boolean) =>
  refused.length > 0 ? refused : noteProblems(note, required).filter((p) => p !== "note: required");

/**
 * The editor's fields and their labels, in its order, by the backend's names but the name's, which
 * the backend calls `version`.
 */
export const EDITOR_FIELDS: Record<string, string> = {
  name: "Name",
  description: "Description",
  llm: "Model",
  prompt: "Prompt",
  tools: "Tools",
  testers: "Testers",
};

/**
 * A refused save's errors: those of the form's `fields` (the editor's unless told) go under them,
 * the rest (`state`, a limit; `from`, a version closed since) name no field of the form and go to
 * the banner, as one sentence.
 */
export function splitErrors(
  errors: string[],
  fields: Record<string, string> = EDITOR_FIELDS,
): { fields: string[]; banner: string | null } {
  const named = errors.map((e) => e.replace(/^version:/, "name:"));
  // An error without a colon names no field.
  const fieldOf = (e: string) => (e.includes(":") ? e.slice(0, e.indexOf(":")) : "");
  const own = named.filter((e) => Object.hasOwn(fields, fieldOf(e)));
  const rest = named.filter((e) => !own.includes(e));
  return { fields: own, banner: rest.length > 0 ? plainErrors(rest) : null };
}

/**
 * What the editor finds wrong before it saves, keyed by its fields and in the backend's words: the
 * name of a new version, the description's length, a model picked, the prompt's length, and the
 * testers: no more than a draft may have, counted once each as the backend stores them, and each an
 * e-mail.
 */
export function buildProblems(form: BuildForm, maxPromptChars: number, nameFixed: boolean) {
  const problems = nameFixed ? [] : validateVersion(form.version);
  const described = chars(form.description);
  if (described > MOST_DESCRIPTION_CHARS) {
    problems.push(`description: at most ${MOST_DESCRIPTION_CHARS} characters, not ${described}`);
  }
  if (!form.llm) problems.push("llm: pick the model that answers");
  const length = chars(form.prompt);
  if (length > maxPromptChars) {
    problems.push(`prompt: at most ${maxPromptChars} characters, not ${length}`);
  }
  const testers = new Set(form.testers.map(lowerAscii)).size;
  if (testers > MOST_TESTERS) {
    // The backend says this alone of a list that long, so the editor does too.
    problems.push(`testers: at most ${MOST_TESTERS}, you among them, not ${testers}`);
    return problems;
  }
  for (const tester of form.testers) {
    if (!/^[^\s@]+@[^\s@]+$/.test(tester)) problems.push(`testers: ${tester} is no e-mail`);
  }
  return problems;
}

/** The editor's typed values: the form, and the testers besides its builder as the textarea holds them. */
export type EditorDraft = BuildForm & { others: string };

/** The testers besides the builder, one a line, as the editor's textarea shows them. */
export const otherTesters = (testers: string[], builder: string) =>
  testers.filter((t) => !sameEmail(t, builder)).join("\n");

/**
 * The form the editor sends: the name and the description trimmed, the prompt as written, and the
 * builder first and once, then each line of the textarea, trimmed, the blank ones dropped. A
 * builder without an e-mail sends none, for the backend to refuse by name.
 */
export function sentForm({ others, ...typed }: EditorDraft, builder: string): BuildForm {
  const lines = others
    .split("\n")
    .map((line) => line.trim())
    .filter(Boolean);
  return {
    ...typed,
    version: typed.version.trim(),
    description: typed.description.trim(),
    testers: [...(builder ? [builder] : []), ...lines.filter((t) => !sameEmail(t, builder))],
  };
}

/**
 * A part of a page that loads on its own, its data or why it could not be read: one part that
 * fails leaves the others. A 401 and an unreachable backend still fail the page, as on every page:
 * one restarts the sign-in, the other takes the UI over.
 */
export async function settled<T>(
  load: Promise<T>,
  fail: string,
): Promise<{ data: T } | { failed: string }> {
  try {
    return { data: await load };
  } catch (e) {
    if (e instanceof Unauthorized || e instanceof Unreachable) throw e;
    return { failed: errorMessage(e, fail) };
  }
}

/**
 * Said after any write in a space whose cluster would not keep a draft to its testers. The reason
 * is the space's, not the write's, so the sentence holds for whoever wrote: a developer's save, a
 * reviewer's approval, a builder's step. No retry mends it, and nobody has anything to save again.
 */
export const DRAFTS_KEPT_OUT =
  "Saved. This space's drafts are kept out of the cluster: its definition of AirlockVersion is older than this AIsolate and would open them to everyone their airlock admits. They stay out until the admin applies this release's definitions.";

/**
 * What a page says after a write the cluster did not take, by the backend's word for why
 * (`clusterReasonOfLastWrite`): the space's sentence for a cluster that would not keep its drafts
 * to their testers, the sentence of every other page for anything else.
 */
export const notTakenNotice = (reason: string | null) =>
  reason === "definition-drops-draft" ? DRAFTS_KEPT_OUT : NOT_APPLIED;
