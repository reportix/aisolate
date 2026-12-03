"use client";

import { useSyncExternalStore } from "react";

/** A save the cluster did not take yet: stored, and the backend applies every space again. */
export const NOT_APPLIED =
  "Saved, not in effect yet: AIsolate tries again within five minutes. Until then the previous settings apply.";

/** The page a save the cluster did not take landed on, and what that page says about it. */
export type Notice = { on: string; message: string };

// The notice shows there until the user moves on.
let shown: Notice | null = null;
const listeners = new Set<() => void>();

/** Where a save's notice shows: nowhere once the cluster took it, else the page the save lands on. */
export const notAppliedPath = (applied: boolean, next: string | void, pathname: string) =>
  applied ? null : next || pathname;

/** Shows `message` on `path`, or nothing for a null path; a write the pages have a reason for says why. */
export function setNotAppliedOn(path: string | null, message: string = NOT_APPLIED): void {
  if (path === (shown?.on ?? null) && (!path || message === shown?.message)) return;
  shown = path ? { on: path, message } : null;
  listeners.forEach((l) => l());
}

export function useNotAppliedOn(): Notice | null {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    () => shown,
    () => null,
  );
}
