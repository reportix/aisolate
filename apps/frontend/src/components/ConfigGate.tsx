"use client";

import { RuntimeConfigGate } from "@aisolate/ui";
import { runtime } from "@/lib/env";

/** The page, the sign-in gate and /callback included, renders only once the addresses are in. */
export function ConfigGate({ children }: { children: React.ReactNode }) {
  return <RuntimeConfigGate config={runtime}>{children}</RuntimeConfigGate>;
}
