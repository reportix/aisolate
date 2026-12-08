// Imported by each image's Next server (route handlers, instrumentation.ts): no React, nothing of
// the browser. Node's types, for process.exit: TypeScript 6 includes them only when asked.
/// <reference types="node" />
import { trimSlash } from "./lib/http";

/** A variable the pod cannot start with: names the variable and the rule, never the value. */
export class ConfigError extends Error {
  readonly variable: string;
  constructor(variable: string, rule: string) {
    super(`${variable} ${rule}`);
    this.name = "ConfigError";
    this.variable = variable;
  }
}

export type Env = Record<string, string | undefined>;

type UrlOptions = {
  /** An address paths are joined to: no query or fragment, no trailing slash. */
  base?: boolean;
  /** Text the value must contain, kept literally, standing for a value the page fills in. */
  placeholder?: string;
};

export type ConfigReader = {
  /** The value, checked against the URL rules; null when the variable is absent or blank. */
  url(variable: string, opts?: UrlOptions): string | null;
  text(variable: string): string | null;
  flag(variable: string): boolean;
};

/** A trace id as the tracer writes one, so a template is checked as the link it becomes. */
const SAMPLE_TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

export function configReader(env: Env, allowHttpVariable: string): ConfigReader {
  const text = (variable: string) => env[variable]?.trim() || null;

  const flag = (variable: string) => {
    const value = text(variable)?.toLowerCase();
    if (value === undefined || value === "false") return false;
    if (value === "true") return true;
    throw new ConfigError(variable, "must be true or false");
  };

  // Read at once: a malformed value is refused even when every address is https:.
  const allowHttp = flag(allowHttpVariable);

  const url = (variable: string, { base = false, placeholder }: UrlOptions = {}) => {
    const value = text(variable);
    if (value === null) return null;
    const checked = placeholder ? value.replaceAll(placeholder, SAMPLE_TRACE_ID) : value;
    let parsed: URL;
    try {
      parsed = new URL(checked);
    } catch {
      throw new ConfigError(variable, "must be a URL with a host");
    }
    if (!parsed.host) throw new ConfigError(variable, "must be a URL with a host");
    // The scheme rule also keeps javascript: out of the links the pages render.
    if (parsed.protocol !== "https:" && !(parsed.protocol === "http:" && allowHttp)) {
      throw new ConfigError(
        variable,
        `must be an https: URL (http: needs ${allowHttpVariable}=true)`,
      );
    }
    if (parsed.username || parsed.password) {
      throw new ConfigError(variable, "must not carry a user or a password");
    }
    // The href, not search and hash: a bare "?" or "#" leaves both empty, yet still breaks a join.
    if (base && /[?#]/.test(parsed.href)) {
      throw new ConfigError(variable, "must not carry a query or a fragment");
    }
    if (placeholder) {
      // The href, so the link checked is the link rendered: a browser resolves the raw text of
      // "https:host/…" against the page, and parsing drops a placeholder a "/.." after it removes.
      if (!parsed.href.includes(SAMPLE_TRACE_ID)) {
        throw new ConfigError(variable, `must contain ${placeholder}`);
      }
      // The sample id goes back to the placeholder.
      return parsed.href.replaceAll(SAMPLE_TRACE_ID, placeholder);
    }
    return base ? trimSlash(parsed.href) : parsed.href;
  };

  return { url, text, flag };
}

/** A required variable is absent: names the build argument an older install may still pass. */
export function notSet(variable: string, buildArgument: string): never {
  throw new ConfigError(variable, `is not set (it replaces the build argument ${buildArgument})`);
}

/** The answer of GET /api/config; no-store, so no cache serves values a restart has changed. */
export function configResponse(values: unknown): Response {
  return Response.json(values, { headers: { "Cache-Control": "no-store" } });
}

/** At the server's start: a configuration that cannot be read stops the pod before it serves. */
export function failStartOn(read: () => unknown): void {
  try {
    read();
  } catch (e) {
    // Only a ConfigError's message is known to carry no value; any other may quote one.
    console.error(
      e instanceof ConfigError
        ? `AIsolate: ${e.message}`
        : "AIsolate: the configuration could not be read",
    );
    process.exit(1);
  }
}
