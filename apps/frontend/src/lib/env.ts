import { createRuntimeConfig, type RuntimeConfig } from "@aisolate/ui";
import { parseUiConfig, type UiConfig } from "./config";

/** The values of this install's server, filled by ConfigGate before any page reads them. */
export const runtime: RuntimeConfig<UiConfig> = createRuntimeConfig(parseUiConfig);

export const env = {
  get aisolateUrl(): string {
    return runtime.get().backendUrl;
  },
  get oidcAuthority(): string {
    return runtime.get().oidcAuthority;
  },
  /** Optional: a trace viewer's address with `{trace_id}` in it, for an audit event's View trace. */
  get traceUrl(): string | undefined {
    return runtime.get().traceUrl ?? undefined;
  },
  /** Optional: the sample chat's address, where a built version's Try it opens. */
  get chatUrl(): string | undefined {
    return runtime.get().chatUrl ?? undefined;
  },
  /** The Help menu's Documentation: the docs on the AIsolate website unless the install sets its own. */
  get docsUrl(): string {
    return runtime.get().docsUrl;
  },
  /** The Help menu's Source: where this AIsolate's source lives (AGPL section 13). */
  get sourceUrl(): string {
    return runtime.get().sourceUrl;
  },
  get oidcClientId(): string {
    return runtime.get().oidcClientId;
  },
};
