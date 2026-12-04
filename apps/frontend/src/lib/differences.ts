import type { BuiltVersion } from "./types";

/** One choice of a built version beside the opened version's, and whether the two differ. */
export type Compared = { opened: string; built: string; changed: boolean };

/** What a built version changes from the version it follows: what a reviewer reads first. */
export type Differences = {
  prompt: Compared;
  /** By id; the opened side "" when it answers with a model of its own. */
  model: Compared;
  /**
   * `kept`: the tools it chose, those the opened version lists first, in its order, then any it no
   * longer lists (which makes it Invalid). `dropped`: the tools the opened version lists and the
   * builder left out.
   */
  tools: { kept: string[]; dropped: string[] };
};

const compared = (opened: string, built: string): Compared => ({
  opened,
  built,
  changed: opened !== built,
});

/**
 * What `built` changes from `built.opened`, the version it follows as that one is now, not as it
 * was when it was built: the two prompts, the two models and the tools. A model the opened version
 * defines for itself, which the backend sends as "", is one no built version may pick, so the
 * model then always reads as changed.
 */
export function differences(built: BuiltVersion): Differences {
  const { opened } = built;
  const listed = opened.tools.map((t) => t.name);
  return {
    prompt: compared(opened.prompt, built.prompt),
    model: compared(opened.llm, built.llm),
    tools: {
      kept: [
        ...listed.filter((t) => built.tools.includes(t)),
        ...built.tools.filter((t) => !listed.includes(t)),
      ],
      dropped: listed.filter((t) => !built.tools.includes(t)),
    },
  };
}
