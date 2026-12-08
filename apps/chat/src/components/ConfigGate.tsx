"use client";

import { RuntimeConfigGate } from "@/ui";
import { runtime } from "@/lib/env";

/** The page, the sign-in and /callback included, renders only once the release's address is in. */
export function ConfigGate({ children }: { children: React.ReactNode }) {
  return <RuntimeConfigGate config={runtime}>{children}</RuntimeConfigGate>;
}
