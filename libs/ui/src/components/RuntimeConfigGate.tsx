"use client";

import { useEffect, useState, type ReactNode } from "react";
import type { RuntimeConfig } from "../lib/runtimeConfig";
import { Banner } from "./Banner";
import { Muted } from "./Muted";

type Status = "loading" | "failed" | "ready";

function loaded<T>(config: RuntimeConfig<T>): boolean {
  try {
    config.get();
    return true;
  } catch {
    return false;
  }
}

/** Renders its children only once the store holds the server's values: none reads it empty. */
export function RuntimeConfigGate<T>({
  config,
  children,
}: {
  config: RuntimeConfig<T>;
  children: ReactNode;
}) {
  const [status, setStatus] = useState<Status>(() => (loaded(config) ? "ready" : "loading"));

  useEffect(() => {
    if (status !== "loading") return;
    let cancelled = false;
    void config.load().then(
      () => {
        if (!cancelled) setStatus("ready");
      },
      () => {
        if (!cancelled) setStatus("failed");
      },
    );
    return () => {
      cancelled = true;
    };
  }, [config, status]);

  return <GateView status={status}>{children}</GateView>;
}

/** What the gate shows in each status, apart from the fetch, so a test can render a failure. */
export function GateView({ status, children }: { status: Status; children: ReactNode }) {
  if (status === "failed") {
    return (
      <div className="flex min-h-screen items-center justify-center p-4">
        <div className="w-full max-w-md">
          <Banner
            message="Can't load this install's settings"
            actionLabel="Try again"
            onAction={() => window.location.reload()}
          />
        </div>
      </div>
    );
  }
  if (status === "loading") {
    return (
      <div className="flex min-h-screen items-center justify-center">
        <Muted>Loading…</Muted>
      </div>
    );
  }
  return <>{children}</>;
}
