"use client";

import { useEffect, useState } from "react";
import { api } from "./api";
import { getAccessToken } from "./auth";
import type { TextMode } from "./audit";

/** What the notice of a development install says; the same sentence as Helm's notes. */
export const CLEAR_NOTICE =
  "This install does not seal audit text. Every question, answer and tool argument is kept in clear, and the admin, the auditors and each space's developers read it. Use it for development only.";

// Asked once per sign-in: the mode changes only with a redeploy.
let asked: Promise<TextMode | null> | null = null;

/** The install's audit text mode; null until known, and when the ask failed. */
export function useAuditText(): TextMode | null {
  const [mode, setMode] = useState<TextMode | null>(null);
  useEffect(() => {
    asked ??= getAccessToken()
      .then((t) => api.audit.text(t))
      .then((r) => r.text)
      .catch(() => null);
    let cancelled = false;
    void asked.then((m) => !cancelled && setMode(m));
    return () => {
      cancelled = true;
    };
  }, []);
  return mode;
}
