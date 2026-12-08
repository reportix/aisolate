import { configReader, notSet, type Env } from "@aisolate/ui/runtime-config";

/** This install's addresses: read from the pod's environment on the server, served at /api/config. */
export type UiConfig = {
  backendUrl: string;
  oidcAuthority: string;
  oidcClientId: string;
  /** A trace viewer's address with `{trace_id}` in it, for an audit event's View trace. */
  traceUrl: string | null;
  /** The sample chat's address, where a built version's Try it opens. */
  chatUrl: string | null;
  /** The Help menu's Documentation. */
  docsUrl: string;
  /** The Help menu's Source (AGPL-3.0 section 13): a fork changes the default here or sets it. */
  sourceUrl: string;
};

/** The values, or a ConfigError naming the first variable the pod cannot start with. */
export function readUiConfig(env: Env): UiConfig {
  const read = configReader(env, "AISOLATE_UI_ALLOW_HTTP");
  return {
    backendUrl:
      read.url("AISOLATE_UI_BACKEND_URL", { base: true }) ??
      notSet("AISOLATE_UI_BACKEND_URL", "NEXT_PUBLIC_AISOLATE_URL"),
    oidcAuthority:
      read.url("AISOLATE_UI_OIDC_AUTHORITY", { base: true }) ??
      notSet("AISOLATE_UI_OIDC_AUTHORITY", "NEXT_PUBLIC_OIDC_AUTHORITY"),
    oidcClientId: read.text("AISOLATE_UI_OIDC_CLIENT_ID") ?? "aisolate-ui",
    traceUrl: read.url("AISOLATE_UI_TRACE_URL", { placeholder: "{trace_id}" }),
    chatUrl: read.url("AISOLATE_UI_CHAT_URL", { base: true }),
    docsUrl: read.url("AISOLATE_UI_DOCS_URL") ?? "https://aisolate.ai/docs",
    // A base: the lending help joins the path of its page to it.
    sourceUrl:
      read.url("AISOLATE_UI_SOURCE_URL", { base: true }) ?? "https://github.com/reportix/aisolate",
  };
}

const isText = (value: unknown): value is string => typeof value === "string";
const isTextOrNull = (value: unknown): value is string | null => value === null || isText(value);

/** The browser's check of the answer: the server checked the values, this checks their shape. */
export function parseUiConfig(json: unknown): UiConfig {
  const c = (json ?? {}) as Record<string, unknown>;
  if (
    typeof json !== "object" ||
    !isText(c.backendUrl) ||
    !isText(c.oidcAuthority) ||
    !isText(c.oidcClientId) ||
    !isTextOrNull(c.traceUrl) ||
    !isTextOrNull(c.chatUrl) ||
    !isText(c.docsUrl) ||
    !isText(c.sourceUrl)
  ) {
    throw new Error("/api/config answered an unexpected shape");
  }
  // Only the known keys: nothing else the answer carries reaches the store.
  return {
    backendUrl: c.backendUrl,
    oidcAuthority: c.oidcAuthority,
    oidcClientId: c.oidcClientId,
    traceUrl: c.traceUrl,
    chatUrl: c.chatUrl,
    docsUrl: c.docsUrl,
    sourceUrl: c.sourceUrl,
  };
}
