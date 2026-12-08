import { createRuntimeConfig, type RuntimeConfig } from "@/ui";
import { parseChatConfig, type ChatConfig } from "./config";

/** The values of this install's server, filled by ConfigGate before any page reads them. */
export const runtime: RuntimeConfig<ChatConfig> = createRuntimeConfig(parseChatConfig);

export const env = {
  /** The release host, where the airlocks answer. */
  get aisolateUrl(): string {
    return runtime.get().releaseUrl;
  },
  /** The airlock to preselect; "" leaves the person to pick one in the composer. */
  get airlockId(): string {
    return runtime.get().airlockId ?? "";
  },
};
