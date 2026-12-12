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
  connector: null,
});

/**
 * Whether the version is a connector: one of its airlock's tool servers' tools, offered for other
 * airlocks to borrow, with no model, no code and no endpoint. Its block makes it one, whatever
 * else its form holds, as the backend reads it.
 */
export const isConnector = (v: AirlockVersion) => Boolean(v.form.connector);

/**
 * Whether the version is a gateway: OpenAI's chat completions for its models, with nothing of a
 * chat version's. A form with a connector's block too is a connector alone.
 */
export const isGateway = (v: AirlockVersion) => Boolean(v.form.gateway) && !isConnector(v);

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

/** A connector's form as its page edits it: its name and description, its tool server and tools. */
export type ConnectorDraft = {
  name: string;
  description: string;
  /** The id of one of its airlock's tool servers; "" while none is chosen. */
  tool_server: string;
  /** The server's tools it offers, by the names the server gives them. */
  tools: string[];
};

/**
 * The version form with the connector's block and tools from what its page holds: a new one from
 * emptyVersionForm (no model, no prompt, no handlers and no gateway, each of which the backend
 * refuses on a connector by name), an edited one with the rest as read.
 */
export const withConnector = (form: VersionForm, d: ConnectorDraft): VersionForm => ({
  ...form,
  version: d.name,
  description: d.description,
  connector: { tool_server: d.tool_server },
  tools: d.tools,
});

/**
 * A connector's tool server and tools as the backend checks them first, in its words: the
 * loader's for the block, with no colon after the field.
 */
export const validateConnector = (d: ConnectorDraft) => [
  ...(d.tool_server.trim() ? [] : ["connector.toolServer is required"]),
  ...(d.tools.length > 0 ? [] : ["tools: a connector lists at least one tool"]),
];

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
 * `qwen, granite`; a connector, which runs no model, its tool server: `tool server archive`; null
 * when the version names none it sees.
 */
export const mainLlmOf = (v: AirlockVersion) =>
  v.form.connector
    ? `tool server ${v.form.connector.tool_server}`
    : v.form.gateway
      ? v.form.gateway.models.join(", ") || null
      : v.main_llm && `${v.main_llm.id} · ${v.main_llm.model}`;

/** Said in place of the LLM while the version's `llm` names none it sees, in the backend's words. */
export const noLlm = (id: string) =>
  id ? `no model named ${id} in this airlock's space or globally` : "none";

/**
 * Which of a version's header actions show. A connector is never opened for building (the backend
 * refuses it) and never asked, so it has nothing to copy whatever its answer holds; any other
 * version copies its endpoint unless it has none.
 */
export const headerActionsOf = (v: AirlockVersion) => {
  const connector = isConnector(v);
  return { openForBuilding: !connector, copyEndpoint: !connector && v.endpoint !== null };
};

/**
 * The version the page shows after a save. A connector's save answers without its state, which the
 * controller reports after the save reaches the cluster, so the page reads the version again
 * (`reread`, null when that read failed) and keeps the save's answer when it has none, since the
 * save itself went through. Any other version's answer is whole.
 */
export const afterSave = (
  saved: AirlockVersion,
  connector: boolean,
  reread: AirlockVersion | null,
) => (connector && reread ? reread : saved);
