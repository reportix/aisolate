import { required } from "@aisolate/ui";

// Literal process.env.NEXT_PUBLIC_* member access is required: Next inlines these at build time.
export const env = {
  get aisolateUrl() {
    return required("NEXT_PUBLIC_AISOLATE_URL", process.env.NEXT_PUBLIC_AISOLATE_URL);
  },
  get oidcAuthority() {
    return required("NEXT_PUBLIC_OIDC_AUTHORITY", process.env.NEXT_PUBLIC_OIDC_AUTHORITY);
  },
  /** Optional: a trace viewer's address with `{trace_id}` in it, for an audit event's View trace. */
  get traceUrl() {
    return process.env.NEXT_PUBLIC_TRACE_URL || undefined;
  },
  /** Optional: the sample chat's address, where a built version's Try it opens. */
  get chatUrl() {
    return process.env.NEXT_PUBLIC_CHAT_URL || undefined;
  },
  /** The Help menu's Documentation: the docs on the AIsolate website. */
  get docsUrl() {
    return process.env.NEXT_PUBLIC_AISOLATE_DOCS_URL || "https://aisolate.ai/docs";
  },
  /** The Help menu's Source: where this AIsolate's source lives (AGPL section 13); a fork's build points it at the fork. */
  get sourceUrl() {
    return process.env.NEXT_PUBLIC_AISOLATE_SOURCE_URL || "https://github.com/reportix/aisolate";
  },
  get oidcClientId() {
    return required("NEXT_PUBLIC_OIDC_CLIENT_ID", process.env.NEXT_PUBLIC_OIDC_CLIENT_ID);
  },
};
