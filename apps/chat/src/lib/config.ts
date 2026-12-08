import { ConfigError, configReader, notSet, type Env } from "@aisolate/ui/runtime-config";

/** The backend's rule for an airlock's id (`Names.SLUG`). */
export const AIRLOCK_ID = /^[a-z]([a-z0-9-]{0,39}[a-z0-9])$/;

/** This install's addresses: read from the pod's environment on the server, served at /api/config. */
export type ChatConfig = {
  /**
   * The release host, whose ingress serves the airlocks, not the backend's: the chat lists the
   * airlocks there and discovers the identity provider from it.
   */
  releaseUrl: string;
  /** The airlock to preselect; null leaves the person to pick one in the composer. */
  airlockId: string | null;
};

/** The values, or a ConfigError naming the first variable the pod cannot start with. */
export function readChatConfig(env: Env): ChatConfig {
  const read = configReader(env, "AISOLATE_CHAT_ALLOW_HTTP");
  const releaseUrl =
    read.url("AISOLATE_CHAT_RELEASE_URL", { base: true }) ??
    notSet("AISOLATE_CHAT_RELEASE_URL", "NEXT_PUBLIC_AISOLATE_URL");
  const airlockId = read.text("AISOLATE_CHAT_AIRLOCK_ID");
  // Refused, not dropped: an id no airlock can have would preselect nothing, and nobody would know why.
  if (airlockId !== null && !AIRLOCK_ID.test(airlockId)) {
    throw new ConfigError(
      "AISOLATE_CHAT_AIRLOCK_ID",
      "must be an airlock id: a-z, 0-9 and -, starting with a letter, 2 to 41 characters",
    );
  }
  return { releaseUrl, airlockId };
}

/** The browser's check of the answer: the server checked the values, this checks their shape. */
export function parseChatConfig(json: unknown): ChatConfig {
  const c = (json ?? {}) as Record<string, unknown>;
  if (
    typeof json !== "object" ||
    typeof c.releaseUrl !== "string" ||
    !(c.airlockId === null || typeof c.airlockId === "string")
  ) {
    throw new Error("/api/config answered an unexpected shape");
  }
  // Only the known keys: nothing else the answer carries reaches the store.
  return { releaseUrl: c.releaseUrl, airlockId: c.airlockId };
}
