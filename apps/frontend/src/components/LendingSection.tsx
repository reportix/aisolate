import { Button, Chip, EmptyRow, Muted, Section, Table, Td, Th, Tr } from "@aisolate/ui";
import { number } from "@/lib/text";
import { stamp } from "@/lib/time";
import type { Borrower, LendingEvent, LendingModel, LendingOverview } from "@/lib/types";

type Props = {
  overview: LendingOverview;
  /** The record read so far, newest first. */
  events: LendingEvent[];
  /** Whether a next page may follow what is read. */
  hasMore: boolean;
  /** Whether that page is being read. */
  loadingMore: boolean;
  onMore: () => void;
};

/** A borrowing airlock with its space: an id can be freed and taken by another team. */
const at = (b: Borrower) => `${b.space}/${b.airlock}`;
const tools = (names: string[]) => (names.length ? names.join(", ") : "no tools");

const WHY = {
  removed: "taken out of the lending",
  version: "the lending version stopped lending",
  deleted: "the airlock is gone",
} as const;

/** With several models they are joined; with none, the version answers with no model. */
const answers = (models: LendingModel[]) =>
  models.length
    ? `answers with ${models.map((m) => `${m.model} (${m.provider})`).join(", ")}`
    : "answers with no model";

/** A row of the record in words; the row adds who caused it, and only when it knows. */
export function eventText(e: LendingEvent): string {
  const to = e.borrower ? at(e.borrower) : "another airlock";
  switch (e.event) {
    case "lent":
      return `Lent ${tools(e.tools ?? [])} to ${to}`;
    case "tools_changed":
      return `Changed what it lends to ${to} from ${tools(e.tools_before ?? [])} to ${tools(e.tools ?? [])}`;
    case "version_moved":
      return `Moved the lending from version ${e.version_before ?? "none"} to version ${e.version}`;
    case "withdrawn":
      return `Withdrew ${tools(e.tools ?? [])} from ${to}${e.why ? `: ${WHY[e.why]}` : ""}`;
    case "borrower_version":
      return `${to}/${e.borrowing_version ?? ""} ${answers(e.models ?? [])}`;
  }
}

const borrowers = (list: Borrower[]) => list.map(at).join(", ");

/**
 * What an airlock lends, as its lending team reads it: who borrows which tools and the models that
 * answer them, the calls by day as numbers alone, what moving the lending to another version would
 * break, and the record. Nothing at all for an airlock that never lent.
 */
export function LendingSection({ overview, events, hasMore, loadingMore, onMore }: Props) {
  const { lending, borrowers: borrowing, calls, moves } = overview;
  if (!lending && borrowing.length === 0 && events.length === 0) return null;
  return (
    <Section
      title="Lending"
      description="The tools this airlock lends to other airlocks, and who uses them. Numbers alone: no question or answer is shown."
    >
      <div className="grid gap-6 pb-4">
        {lending && (
          <p className="px-4 pt-3 text-sm">
            Lending from version <span className="font-medium">{lending.version}</span>
          </p>
        )}
        {borrowing.map((b) => (
          <div key={at(b)} className="grid gap-2" data-borrower={at(b)}>
            <p className="px-4 text-sm font-medium">
              {at(b)}
              {!b.lends && (
                <span className="font-normal text-ink-tertiary"> (lends nothing now)</span>
              )}
            </p>
            <p className="px-4 text-sm">Tools: {tools(b.tools)}</p>
            <Table>
              <thead>
                <tr>
                  <Th>Version</Th>
                  <Th>Models</Th>
                </tr>
              </thead>
              <tbody>
                {b.versions.length === 0 && <EmptyRow cols={2}>No version borrows yet.</EmptyRow>}
                {b.versions.map((v) => (
                  <Tr key={v.version}>
                    <Td>{v.version}</Td>
                    <Td>
                      {v.models.length
                        ? v.models.map((m) => `${m.model} (${m.provider})`).join(", ")
                        : "no model"}
                    </Td>
                  </Tr>
                ))}
              </tbody>
            </Table>
            <Table>
              <thead>
                <tr>
                  <Th>Day</Th>
                  <Th>Calls</Th>
                  <Th>People</Th>
                </tr>
              </thead>
              <tbody>
                {calls.filter((c) => at(c) === at(b)).length === 0 && (
                  <EmptyRow cols={3}>No call in the last 30 days.</EmptyRow>
                )}
                {calls
                  .filter((c) => at(c) === at(b))
                  .map((c) => (
                    <Tr key={c.day}>
                      <Td>{c.day}</Td>
                      <Td className="tabular-nums">{number(c.calls)}</Td>
                      <Td className="tabular-nums">{number(c.people)}</Td>
                    </Tr>
                  ))}
              </tbody>
            </Table>
          </div>
        ))}
        {moves.length > 0 && (
          <div className="grid gap-2">
            <p className="px-4 text-sm font-medium">If the lending moved to another version</p>
            <Table>
              <thead>
                <tr>
                  <Th>Version</Th>
                  <Th>Lacks</Th>
                  <Th>Has another input schema</Th>
                </tr>
              </thead>
              <tbody>
                {moves.map((m) => (
                  <Tr key={m.version}>
                    <Td>{m.version}</Td>
                    <Td className="whitespace-normal!">
                      {m.lacks.length === 0 && <Muted>nothing</Muted>}
                      {m.lacks.map((x) => (
                        <div key={x.tool}>{`${x.tool}: borrowed by ${borrowers(x.borrowers)}`}</div>
                      ))}
                    </Td>
                    <Td className="whitespace-normal!">
                      {m.changed.length === 0 && <Muted>nothing</Muted>}
                      {m.changed.map((x) => (
                        <div key={x.tool}>{`${x.tool}: borrowed by ${borrowers(x.borrowers)}`}</div>
                      ))}
                    </Td>
                  </Tr>
                ))}
              </tbody>
            </Table>
          </div>
        )}
        <div className="grid gap-2">
          <p className="px-4 text-sm font-medium">Record</p>
          <Table>
            <thead>
              <tr>
                <Th>When</Th>
                <Th>What</Th>
              </tr>
            </thead>
            <tbody>
              {events.length === 0 && <EmptyRow cols={2}>Nothing recorded yet.</EmptyRow>}
              {events.map((e) => (
                <Tr key={e.id}>
                  <Td>{stamp(e.at)}</Td>
                  <Td className="whitespace-normal!">
                    {eventText(e)}
                    {e.actor !== null && ` by ${e.actor}`} {e.unseen === true && <Chip>New</Chip>}
                  </Td>
                </Tr>
              ))}
            </tbody>
          </Table>
          {hasMore && (
            <div className="px-4">
              <Button variant="secondary" onClick={onMore} disabled={loadingMore}>
                {loadingMore ? "Loading…" : "Show older"}
              </Button>
            </div>
          )}
        </div>
      </div>
    </Section>
  );
}
