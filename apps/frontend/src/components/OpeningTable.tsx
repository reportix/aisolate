import { Chip, EmptyRow, Table, Td, Th, Tr, rowLinkClass } from "@aisolate/ui";
import Link from "next/link";
import { utc } from "@/lib/audit";
import { type Opening, STATES, concerns } from "@/lib/openings";

const HEADS = ["Id", "Concerns", "Period", "Scope", "Requester", "State", "Requested (UTC)"];

/** "Every space", the space, or the airlock as `space/airlock`, as the audit list names them. */
const scopeOf = (o: Pick<Opening, "space" | "airlock">) =>
  o.space ? (o.airlock ? `${o.space}/${o.airlock}` : o.space) : "Every space";

/**
 * Openings, newest first as the backend lists them; the id is the link to the opening. The period
 * is whole UTC days, both included.
 */
export function OpeningTable({ openings, empty }: { openings: Opening[]; empty: string }) {
  return (
    <Table>
      <thead>
        <tr>
          {HEADS.map((h) => (
            <Th key={h} className="whitespace-nowrap">
              {h}
            </Th>
          ))}
        </tr>
      </thead>
      <tbody>
        {openings.length === 0 && <EmptyRow cols={HEADS.length}>{empty}</EmptyRow>}
        {openings.map((o) => (
          <Tr key={o.id} link>
            <Td>
              <Link href={`/openings/${o.id}`} className={rowLinkClass}>
                {o.id}
              </Link>
            </Td>
            <Td>{concerns(o)}</Td>
            <Td>{`${o.from} to ${o.to}`}</Td>
            <Td>{scopeOf(o)}</Td>
            <Td>{o.requester}</Td>
            <Td>
              <Chip>{STATES[o.state]}</Chip>
            </Td>
            <Td className="font-normal">
              <time dateTime={o.requested_at} title={`${utc(o.requested_at)} UTC`}>
                {utc(o.requested_at).slice(0, 16)}
              </time>
            </Td>
          </Tr>
        ))}
      </tbody>
    </Table>
  );
}
