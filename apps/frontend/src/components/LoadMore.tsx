import { Button } from "@aisolate/ui";

/** Under a list read a page at a time (usePaged): its next page, appended. */
export function LoadMore({ more, onClick }: { more: boolean; onClick: () => Promise<void> }) {
  return (
    <div>
      <Button variant="secondary" onClick={() => void onClick()} disabled={more}>
        {more ? "Loading…" : "Load more"}
      </Button>
    </div>
  );
}
