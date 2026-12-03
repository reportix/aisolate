"use client";

import { Button, tableFrame } from "@aisolate/ui";
import type { ReactNode } from "react";

type ConfirmProps = {
  title: string;
  /** The primary's words: what it does. */
  action: string;
  busy: boolean;
  onConfirm: () => void;
  onCancel: () => void;
  children: ReactNode;
};

/** A step that asks first, above the list in the frame a row's panels open in. */
export function Confirm({ title, action, busy, onConfirm, onCancel, children }: ConfirmProps) {
  return (
    <section aria-label={title} className={`${tableFrame} grid gap-4 p-5`}>
      <h2 className="text-base font-semibold tracking-snug">{title}</h2>
      {children}
      <div className="flex flex-wrap gap-2">
        <Button disabled={busy} onClick={onConfirm}>
          {action}
        </Button>
        <Button variant="secondary" onClick={onCancel}>
          Cancel
        </Button>
      </div>
    </section>
  );
}

type WithdrawProps = Omit<ConfirmProps, "title" | "action" | "children"> & { version: string };

/** Withdrawing a built version is final, so it is asked first, wherever it is offered. */
export function ConfirmWithdraw({ version, ...rest }: WithdrawProps) {
  return (
    <Confirm title={`Withdraw ${version}?`} action="Withdraw" {...rest}>
      <p className="text-sm text-ink-secondary">
        It runs nothing any more, for good: nobody can ask it, and it cannot be restarted. It stays
        listed for the record.
      </p>
    </Confirm>
  );
}
