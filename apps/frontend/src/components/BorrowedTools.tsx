import { Muted, Section, Table, Td, Th, Tr } from "@aisolate/ui";
import { toolErrorWords } from "@/lib/audit";
import type { Borrowed, BorrowedErrors } from "@/lib/types";

/** "could not be reached through its airlock: 3, reached the limit…: 1"; none when it has no errors. */
function wordsOf(airlock: string, errors: BorrowedErrors[] | null): string | null {
  const counts = Object.entries(errors?.find((e) => e.airlock === airlock)?.errors ?? {});
  return counts.length
    ? counts.map(([word, n]) => `${toolErrorWords(word)}: ${n}`).join(", ")
    : null;
}

/**
 * The tools the version borrows, each with its lending airlock and whether it is lent now; nothing
 * for a version that borrows none. A tool that is not lent reads "no" and no more: the page never
 * says why, nor looks the airlock up. The errors are counted per lending airlock, not per tool, so
 * each tool of an airlock shows that airlock's.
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
            const words = wordsOf(b.airlock, errors);
            return (
              <Tr key={b.name}>
                {/* The name is `<airlock>/<tool>`: the tool is what follows the airlock's own id */}
                <Td>{b.name.slice(b.airlock.length + 1)}</Td>
                <Td>{b.airlock}</Td>
                <Td>{b.lent ? "yes" : "no"}</Td>
                <Td className="whitespace-normal!">{words ?? <Muted>none</Muted>}</Td>
              </Tr>
            );
          })}
        </tbody>
      </Table>
    </Section>
  );
}
