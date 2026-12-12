import { REGION_RULE, bedrockRegion } from "./bedrock";
import type { DataSourceInput, LlmInput, ToolServerInput } from "./types";

/** Same rule as the backend's for data sources and LLMs: a data source's id becomes part of its Secret's name. */
const ENTRY_ID = /^[a-z0-9][a-z0-9_-]{0,40}$/;

/**
 * Same rule as the backend: 1 to 31 characters, no dash at the end, since the name ends the
 * endpoint and the Kubernetes names and labels of the version's resources.
 */
const VERSION_NAME = /^[a-z0-9]([a-z0-9-]{0,29}[a-z0-9])?$/;

/** Row `i`'s id, in the backend's words: present, well formed, and the first of its spelling. */
function idErrors(rows: { id: string }[], i: number, at: string): string[] {
  const id = rows[i].id.trim();
  if (!id) return [`${at}.id: required`];
  if (!ENTRY_ID.test(id)) return [`${at}.id: lowercase letters, digits, _ or -`];
  if (rows.slice(0, i).some((r) => r.id.trim() === id)) return [`${at}.id: ${id} is listed twice`];
  return [];
}

/**
 * The data sources a space or an airlock sets itself, row by row in the backend's words: an id
 * once, a URL, and a user and password unless a stored Secret holds them. Typed credentials
 * replace the Secret, so a user alone asks for the password too.
 */
export function validateDataSources(rows: DataSourceInput[]): string[] {
  return rows.flatMap((row, i) => {
    const at = `data_sources[${i}]`;
    const errors = idErrors(rows, i, at);
    const url = row.url.trim() !== "";
    if (!url) errors.push(`${at}.url: required`);
    const user = (row.username ?? "").trim() !== "";
    const password = (row.password ?? "") !== "";
    if (password && !user) errors.push(`${at}.username: required with password`);
    if (url && !password && (!row.secret_ref || user))
      errors.push(`${at}.password: required with url`);
    return errors;
  });
}

/** The backend's words for an id that breaks {@link ENTRY_ID}, as its loader says them. */
const ENTRY_ID_RULE = "1 to 41 lowercase letters, digits, _ or -, starting with a letter or digit";

/**
 * A tool server's whole address, as the loader's: https or http, a host of letters, digits, dots
 * and dashes, a port of one to five digits, and a path of printable ASCII without a space.
 */
const ADDRESS = /^(https?):\/\/([A-Za-z0-9.-]+)(:[0-9]{1,5})?(\/[!-~]*)?$/;

/** Https anywhere; http only inside the cluster, to a host that ends in .svc or .cluster.local. */
function addressAllowed(url: string): boolean {
  const address = ADDRESS.exec(url);
  if (!address) return false;
  if (address[1] === "https") return true;
  const host = address[2].toLowerCase();
  return host.endsWith(".svc") || host.endsWith(".cluster.local");
}

/** A row's fields in the loader's words, as the backend says them without "spec.". */
function toolServerFieldErrors(rows: ToolServerInput[], i: number): string[] {
  const row = rows[i];
  const at = `toolServers[${i}]`;
  const errors: string[] = [];
  const id = row.id.trim();
  if (!id) errors.push(`${at}.id is required`);
  else if (!ENTRY_ID.test(id)) errors.push(`${at}.id ${id}: ${ENTRY_ID_RULE}`);
  else if (rows.slice(0, i).some((r) => r.id.trim() === id))
    errors.push(`${at}.id ${id} is listed twice`);
  const url = row.url.trim();
  if (!url) errors.push(`${at}.url is required`);
  else if (/[@?#]/.test(url)) errors.push(`${at}.url must hold no user, no query and no fragment`);
  else if (!addressAllowed(url))
    errors.push(`${at}.url must be https, or http for a service inside the cluster`);
  if (!row.audience.trim()) errors.push(`${at}.audience is required`);
  // A blank client id is none, AIsolate's own: only one with a space inside is refused, by the
  // loader's own characters (Java's \s), which leave out the Unicode spaces JavaScript's \s takes.
  if (/[ \t\n\v\f\r]/.test((row.client_id ?? "").trim()))
    errors.push(
      `${at}.clientId must be a client id without spaces; leave it out for AIsolate's own`,
    );
  return errors;
}

/**
 * An airlock's tool servers, as the backend refuses them: every row's fields in the loader's words
 * (`toolServers[0].audience is required`), then every row's secret in the API's, which a new row
 * needs typed and a stored one keeps. A kept secret is asked for again with another client too,
 * which only the backend says: the rows do not hold the client it was stored for.
 */
export function validateToolServers(rows: ToolServerInput[]): string[] {
  return [
    ...rows.flatMap((_, i) => toolServerFieldErrors(rows, i)),
    ...rows.flatMap((row, i) =>
      (row.client_secret ?? "").trim() === "" && !row.secret_ref
        ? [`tool_servers[${i}].client_secret: required`]
        : [],
    ),
  ];
}

/** The name of a space or an airlock: shown everywhere, free to change. */
export function validateName(name: string): string[] {
  return name.trim() ? [] : ["name: required"];
}

/** A model's credentials, in the backend's words: a Bedrock model's URL and two keys, any other's none. */
function credentialErrors(row: LlmInput, at: string): string[] {
  const accessKeyId = (row.access_key_id ?? "").trim() !== "";
  const secretAccessKey = (row.secret_access_key ?? "").trim() !== "";
  if (row.provider !== "bedrock") {
    return accessKeyId || secretAccessKey
      ? [`${at}.access_key_id: only a Bedrock model takes an access key`]
      : [];
  }
  const errors: string[] = [];
  const url = row.url.trim();
  if (url && bedrockRegion(url) === null) errors.push(`${at}.url: ${REGION_RULE}`);
  if ((row.api_key ?? "").trim() !== "")
    errors.push(`${at}.api_key: a Bedrock model takes an access key, not an API key`);
  if (!accessKeyId && !secretAccessKey) {
    if (!row.secret_ref) {
      errors.push(`${at}.access_key_id: required`, `${at}.secret_access_key: required`);
    }
  } else if (!secretAccessKey) errors.push(`${at}.secret_access_key: required with access_key_id`);
  else if (!accessKeyId) errors.push(`${at}.access_key_id: required with secret_access_key`);
  return errors;
}

/**
 * The LLMs one level defines, row by row in the backend's words: an id once, a provider, a URL and a
 * model. An id another level also has is no problem: this one replaces it there.
 */
export function validateLlms(rows: LlmInput[]): string[] {
  return rows.flatMap((row, i) => {
    const at = `llms[${i}]`;
    const errors = idErrors(rows, i, at);
    for (const field of ["provider", "url", "model"] as const) {
      if (!row[field].trim()) errors.push(`${at}.${field}: required`);
    }
    errors.push(...credentialErrors(row, at));
    return errors;
  });
}

/** A new version's LLM: the backend refuses a version without one. */
export const validateMainLlm = (id: string) =>
  id.trim() ? [] : ["llm: name the model that answers, for example granite"];

/**
 * A new version's name, as the backend checks it; an edited version keeps its name. Keyed "name",
 * the field of the form that asks for it.
 */
export function validateVersion(name: string): string[] {
  const trimmed = name.trim();
  if (!trimmed) return ["name: required"];
  if (!VERSION_NAME.test(trimmed)) return ["name: lowercase letters, digits and dashes"];
  // The page that creates a version sits at versions/new: one by that name could not be opened.
  return trimmed === "new" ? ["name: new is reserved"] : [];
}

/** The retention days as typed: 1 to 9 digits, no leading zero, so it always fits the backend's integer. */
const DAYS = /^[1-9]\d{0,8}$/;

/**
 * The idle days of an airlock that keeps conversations, in the backend's words: empty, or a whole
 * number of at least 1 and at most 9 digits. Surrounding spaces are ignored. Unchecked, the field is disabled and its text is not looked at.
 */
export function validateRetentionDays(keep: boolean, days: string): string[] {
  const typed = days.trim();
  if (!keep || typed === "") return [];
  return DAYS.test(typed) ? [] : ["conversations.retention_days: a whole number, at least 1"];
}
