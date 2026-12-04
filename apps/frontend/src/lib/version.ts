import type { AirlockVersion, Code, Stage, VersionForm } from "./types";

/** Version names in the versions table's order: digits by value, v2 before v10. */
export const byVersionName = (a: string, b: string) =>
  a.localeCompare(b, undefined, { numeric: true });

/** A new version: a name, a description and its LLM to pick, all else blank for its deploy to fill. */
export const emptyVersionForm = (): VersionForm => ({
  version: "",
  description: "",
  context_preparators: [],
  memory_handlers: [],
  llm: "",
  prompt: "",
  tools: [],
  verifiers: [],
  llms: [],
  gateway: null,
});

/** Whether the version is a gateway: OpenAI's chat completions for its models, with nothing of a chat version's. */
export const isGateway = (v: AirlockVersion) => Boolean(v.form.gateway);

/** A gateway's form as its page edits it: its name and description, its models and its clients. */
export type GatewayDraft = {
  name: string;
  description: string;
  /** By id, from the catalogue its airlock sees. */
  models: string[];
  /** The machine clients that may name the person; none when empty. */
  on_behalf_of: string[];
};

/**
 * The version form with the gateway's block from what its page holds: a new one from
 * emptyVersionForm (no model that answers, no prompt, no tools, which the backend refuses on a
 * gateway), an edited one with the rest as read.
 */
export const withGateway = (form: VersionForm, d: GatewayDraft): VersionForm => ({
  ...form,
  version: d.name,
  description: d.description,
  gateway: { models: d.models, on_behalf_of: d.on_behalf_of },
});

/** A gateway's models as the backend checks them first: at least one. */
export const validateGateway = (models: string[]) =>
  models.length > 0 ? [] : ["gateway.models: name at least one model of the catalogue"];

/** One stage's handlers the version lists, in the order its code runs them: order, then name. */
export const handlersOf = (code: Code, stage: Stage, listed: string[]) =>
  code.handlers
    .filter((h) => h.stage === stage && listed.includes(h.name))
    .sort((a, b) => a.order - b.order || a.name.localeCompare(b.name));

/** A version's endpoint as a full URL, whether the API gives it whole or as a path on its own host. */
export const endpointUrl = (endpoint: string, apiUrl: string) =>
  new URL(endpoint, apiUrl).toString();

/** Said wherever a version's code would show while no deploy has brought it. */
export const NO_CODE = "No code yet. aisolate deploy brings it.";

/**
 * The LLM that answers, by id and model: `granite · granite4.1:8b`; a gateway's models by id,
 * `qwen, granite`; null when the version names none it sees.
 */
export const mainLlmOf = (v: AirlockVersion) =>
  v.form.gateway
    ? v.form.gateway.models.join(", ") || null
    : v.main_llm && `${v.main_llm.id} · ${v.main_llm.model}`;

/** Said in place of the LLM while the version's `llm` names none it sees, in the backend's words. */
export const noLlm = (id: string) =>
  id ? `no model named ${id} in this airlock's space or globally` : "none";
