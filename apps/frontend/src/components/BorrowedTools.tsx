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
 * each tool of an airlock shows that airlock's. Errors the backend could not read (null) are
 * "unknown", never "none", which would say that nothing failed.
 */
export function BorrowedTools({
  borrowed,
  errors,
}: {
  borrowed: Borrowed[];
  errors: BorrowedErrors[] | null;
}) {
  if (borrowed.length === 0) return null;
  return (
    <Section
      title="Borrowed tools"
      description="Tools other airlocks lend this one, which the version lists as <airlock>/<tool>. The errors are counted for each lending airlock, not for each tool."
    >
      <Table>
        <thead>
          <tr>
            <Th className="w-60">Tool</Th>
            <Th className="w-50">From</Th>
            <Th className="w-32">Lent now</Th>
            <Th>Tool errors in the last day</Th>
          </tr>
        </thead>
        <tbody>
          {borrowed.map((b) => {
            const counts = errors === null ? null : countsOf(b.airlock, errors);
            return (
              <Tr key={b.name}>
                {/* The name is `<airlock>/<tool>`: the tool is what follows the airlock's own id */}
                <Td>{b.name.slice(b.airlock.length + 1)}</Td>
                <Td>{b.airlock}</Td>
                <Td>{b.lent ? "yes" : "no"}</Td>
                <Td className="whitespace-normal!">
                  {counts ?? <Muted>{errors === null ? "unknown" : "none"}</Muted>}
                </Td>
              </Tr>
            );
          })}
        </tbody>
      </Table>
    </Section>
  );
}
