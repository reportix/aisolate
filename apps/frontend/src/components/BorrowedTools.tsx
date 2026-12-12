import { Muted, Section, Table, Td, Th, Tr } from "@aisolate/ui";
import { toolErrorLabel } from "@/lib/audit";
import type { Borrowed, BorrowedErrors } from "@/lib/types";

/** "lending airlock unreachable: 3, call limit reached: 1"; null when it has no errors. */
function countsOf(airlock: string, errors: BorrowedErrors[]): string | null {
  const counts = Object.entries(errors.find((e) => e.airlock === airlock)?.errors ?? {});
  return counts.length
    ? counts.map(([word, n]) => `${toolErrorLabel(word)}: ${n}`).join(", ")
    : null;
}

/**
 * The tools the version borrows, each with its lending airlock and whether it is lent now; nothing
 * for a version that borrows none. A tool that is not lent reads "no" and no more: the page never
 * says why, nor looks the airlock up. The errors are counted per lending airlock, not per tool, so
 * a second table gives each lending airlock one row rather than repeating it on every tool. Errors
 * the backend could not read (null) are "unknown", never "none", which would say that nothing failed.
 */
export function BorrowedTools({
  borrowed,
  errors,
}: {
  borrowed: Borrowed[];
  errors: BorrowedErrors[] | null;
}) {
  if (borrowed.length === 0) return null;
  const airlocks = [...new Set(borrowed.map((b) => b.airlock))];
  return (
    <Section
      title="Borrowed tools"
      description="Tools other airlocks lend this one, which the version lists as <airlock>/<tool>."
    >
      <Table>
        <thead>
          <tr>
            <Th className="w-60">Tool</Th>
            <Th className="w-50">From</Th>
            <Th>Lent now</Th>
          </tr>
        </thead>
        <tbody>
          {borrowed.map((b) => (
            <Tr key={b.name}>
              {/* The name is `<airlock>/<tool>`: the tool is what follows the airlock's own id */}
              <Td>{b.name.slice(b.airlock.length + 1)}</Td>
              <Td>
                {b.airlock}
                {/* Inline, as Muted is a block of its own */}
                {b.outside && <span className="text-ink-tertiary"> (outside tool server)</span>}
              </Td>
              <Td>{b.lent ? "yes" : "no"}</Td>
            </Tr>
          ))}
        </tbody>
      </Table>
      <div className="mt-6 grid gap-2">
        <h3 className="px-4 text-sm font-medium">Tool errors in the last day</h3>
        <Table>
          <thead>
            <tr>
              <Th className="w-60">Lending airlock</Th>
              <Th>Errors</Th>
            </tr>
          </thead>
          <tbody>
            {airlocks.map((airlock) => {
              const counts = errors === null ? null : countsOf(airlock, errors);
              return (
                <Tr key={airlock}>
                  <Td>{airlock}</Td>
                  <Td className="whitespace-normal!">
                    {counts ?? <Muted>{errors === null ? "unknown" : "none"}</Muted>}
                  </Td>
                </Tr>
              );
            })}
          </tbody>
        </Table>
      </div>
    </Section>
  );
}
