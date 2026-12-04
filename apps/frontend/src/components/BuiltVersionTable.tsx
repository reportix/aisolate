"use client";

import { Button, EmptyRow, Table, Td, Th, Tr, buttonClass, rowLinkClass } from "@aisolate/ui";
import Link from "next/link";
import { newBuildHref, stateLabel, tryItUrl, type Action } from "@/lib/build";
import type { BuiltVersion } from "@/lib/types";
import { endpointUrl } from "@/lib/version";
import { CopyButton } from "./CopyButton";

/** The steps a row's button takes on the page; the others are links. */
export type Step = "ask" | "stop" | "restart" | "withdraw";

const STEPS: Record<Step, string> = {
  ask: "Ask for publication",
  stop: "Stop",
  restart: "Restart",
  withdraw: "Withdraw",
};

type Props = {
  spaceId: string;
  versions: BuiltVersion[];
  /** What each row offers, as actionsOf gives it, in its order. */
  actionsOf: (v: BuiltVersion) => Action[];
  /** On a list of every builder's versions: who built each. */
  builders?: boolean;
  /**
   * On a list of publication requests: its builder's note in place of the reviewer's, which a
   * request has none of until it is refused.
   */
  requests?: boolean;
  /** Where Try it opens (env.chatUrl); without it a row shows its endpoint to copy. */
  chatUrl: string | undefined;
  /** The API's address, which an endpoint may be a path on. */
  apiUrl: string;
  busy: boolean;
  /** A step the page takes, after asking for a note or a confirmation where it asks. */
  onAction: (v: BuiltVersion, step: Step) => void;
  /** A row's Counts, where the page shows them. */
  onCounts?: (v: BuiltVersion) => void;
  /** The empty table's one line. */
  empty?: string;
};

/**
 * Built versions, in the backend's order (by airlock, then name): the version each follows and its
 * airlock, where each stands and why it runs nothing when Invalid, the reviewer's note (a request's
 * builder's), then what may be done to each. Every name links to the version's page, which says
 * what its state means and what comes next: the editor, for a draft its builder may edit.
 */
export function BuiltVersionTable({
  spaceId,
  versions,
  actionsOf,
  builders,
  requests,
  chatUrl,
  apiUrl,
  busy,
  onAction,
  onCounts,
  empty = "There are no built versions yet.",
}: Props) {
  const cols = builders ? 7 : 6;
  return (
    <Table>
      <thead>
        <tr>
          <Th>Version</Th>
          <Th>Built from</Th>
          {builders && <Th>Builder</Th>}
          <Th>State</Th>
          <Th>{requests ? "Builder's note" : "Reviewer's note"}</Th>
          <Th>Why Invalid</Th>
          <Th>
            <span className="sr-only">Actions</span>
          </Th>
        </tr>
      </thead>
      <tbody>
        {versions.length === 0 && <EmptyRow cols={cols}>{empty}</EmptyRow>}
        {versions.map((v) => {
          const actions = actionsOf(v);
          const editor = `/builder/${spaceId}/${v.airlock_id}/${v.version}`;
          const tryIt = tryItUrl(chatUrl, v);
          return (
            <Tr key={`${v.airlock_id}/${v.version}`} link>
              <Td>
                <Link href={editor} className={rowLinkClass}>
                  {v.version}
                </Link>
              </Td>
              <Td>{`${v.built_from} of ${v.opened.airlock_name}`}</Td>
              {builders && <Td>{v.built_by}</Td>}
              <Td>{stateLabel(v)}</Td>
              {/* A note keeps its lines, and a word longer than the cell (an address) breaks. */}
              <Td className="max-w-xs whitespace-pre-wrap! wrap-anywhere">
                {(requests ? v.publication_note : v.review_note) ?? (
                  <span className="text-ink-tertiary">—</span>
                )}
              </Td>
              <Td className="max-w-xs whitespace-normal!">
                {v.invalid_reason ?? <span className="text-ink-tertiary">—</span>}
              </Td>
              <Td>
                <div className="flex flex-wrap justify-end gap-2">
                  {actions.map((a) => {
                    if (a === "edit") {
                      return (
                        <Link key={a} href={editor} className={buttonClass("secondary")}>
                          Edit
                        </Link>
                      );
                    }
                    if (a === "try") {
                      return tryIt ? (
                        <a
                          key={a}
                          href={tryIt}
                          target="_blank"
                          rel="noopener noreferrer"
                          className={buttonClass("secondary")}
                        >
                          Try it
                        </a>
                      ) : (
                        <CopyButton
                          key={a}
                          text={endpointUrl(v.endpoint, apiUrl)}
                          label="Copy endpoint"
                        />
                      );
                    }
                    if (a === "rebuild") {
                      return (
                        <Link
                          key={a}
                          href={newBuildHref(spaceId, v.airlock_id, v.version)}
                          className={buttonClass("secondary")}
                        >
                          Build a new draft
                        </Link>
                      );
                    }
                    // Approving and refusing are the review's, which shows what the request changes.
                    if (a === "approve" || (a === "refuse" && !actions.includes("approve"))) {
                      return (
                        <Link
                          key={a}
                          href={`/spaces/${spaceId}/requests/${v.airlock_id}/${v.version}`}
                          className={buttonClass("secondary")}
                        >
                          Review
                        </Link>
                      );
                    }
                    if (a === "refuse") return null;
                    return (
                      <Button
                        key={a}
                        variant="secondary"
                        disabled={busy}
                        onClick={() => onAction(v, a)}
                      >
                        {STEPS[a]}
                      </Button>
                    );
                  })}
                  {onCounts && (
                    <Button variant="secondary" onClick={() => onCounts(v)}>
                      Counts
                    </Button>
                  )}
                </div>
              </Td>
            </Tr>
          );
        })}
      </tbody>
    </Table>
  );
}
