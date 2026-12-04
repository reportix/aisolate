import { AlertIcon } from "./icons";

type Props = {
  message: string;
  actionLabel?: string;
  onAction?: () => void;
  /** A warning is for what is true of the whole install, not for what failed. */
  kind?: "error" | "warning";
};

const KINDS = {
  error: {
    box: "border-error-border bg-error-wash text-error",
    button: "border-error-border text-error hover:bg-error-wash",
  },
  warning: {
    box: "border-warn bg-warn/10 text-warn",
    button: "border-warn text-warn hover:bg-warn/10",
  },
};

/** Error banner, or a warning. The only place red is allowed: errors are not verdicts. */
export function Banner({ message, actionLabel, onAction, kind = "error" }: Props) {
  return (
    <div
      role="alert"
      className={`flex flex-wrap items-center justify-between gap-2 rounded-lg border px-4 py-3 text-sm ${KINDS[kind].box}`}
    >
      <span className="flex items-center gap-2">
        <AlertIcon size={16} className="shrink-0" />
        {message}
      </span>
      {onAction && actionLabel && (
        <button
          type="button"
          onClick={onAction}
          className={`inline-flex h-8 items-center rounded border bg-paper px-3 text-sm font-medium ${KINDS[kind].button}`}
        >
          {actionLabel}
        </button>
      )}
    </div>
  );
}
