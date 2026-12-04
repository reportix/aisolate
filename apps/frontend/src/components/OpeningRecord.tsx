import {
  AlertIcon,
  CheckIcon,
  EmptyRow,
  Section,
  Table,
  Td,
  Th,
  Tr,
  cx,
  rowLinkClass,
} from "@aisolate/ui";
import Link from "next/link";
import { chainLine, utc } from "@/lib/audit";
import { type OpeningRecordEntry, type OpeningsChain, eventLine } from "@/lib/openings";

/** What verify said of the record's chain, or that it runs or could not be read. */
type ChainShown = OpeningsChain | "checking" | "failed";

type Props = {
  /** In any order: listed newest first. Null while they load. */
  events: OpeningRecordEntry[] | null;
  /**
   * The whole record's chain, which one opening's events alone cannot show: given, each event
   * names its opening; absent, the events are one opening's.
   */
  chain?: ChainShown;
};

/**
 * The record of the openings, each event as one sentence, newest first. The whole record shows its
 * chain's state under its title, where a broken chain says at which event it breaks.
 */
export function OpeningRecord({ events, chain }: Props) {
  const whole = chain !== undefined;
  const heads = whole ? ["Time (UTC)", "Opening", "Event"] : ["Time (UTC)", "Event"];
  // The id is the chain's order: the newest is the highest.
  const newest = events && [...events].sort((a, b) => b.id - a.id);
  return (
    <Section
      title="Record"
      description={
        whole ? <ChainState chain={chain} /> : "Every step of this opening, newest first."
      }
      loading={!newest && { rows: 3, cols: heads.length }}
    >
      {newest && (
        <Table>
          <thead>
            <tr>
              {heads.map((h) => (
                <Th key={h} className="whitespace-nowrap">
                  {h}
                </Th>
              ))}
            </tr>
          </thead>
          <tbody>
            {newest.length === 0 && (
              <EmptyRow cols={heads.length}>The record holds no event yet.</EmptyRow>
            )}
            {newest.map((e) => {
              const opening = openingOf(e);
              return (
                <Tr key={e.id} link={whole && opening !== null}>
                  <Td className="font-normal">
                    <time dateTime={e.at}>{utc(e.at)}</time>
                  </Td>
                  {whole && (
                    <Td>
                      {opening === null ? (
                        <span className="font-normal text-ink-tertiary">—</span>
                      ) : (
                        <Link href={`/openings/${opening}`} className={rowLinkClass}>
                          {opening}
                        </Link>
                      )}
                    </Td>
                  )}
                  <Td className="font-normal whitespace-normal!">{eventLine(e.event)}</Td>
                </Tr>
              );
            })}
          </tbody>
        </Table>
      )}
    </Section>
  );
}

/** The opening a row's body names; none for a body that is no event's. */
function openingOf(e: OpeningRecordEntry): number | null {
  const opening = e.event?.opening;
  return typeof opening === "number" ? opening : null;
}

/** The chain's line in chainLine's words, marked ok or broken; or why there is none yet. */
function ChainState({ chain }: { chain: ChainShown }) {
  if (chain === "checking") return <span className="text-ink-tertiary">Checking the chain…</span>;
  if (chain === "failed") {
    return <span className="text-ink-tertiary">Not checked: the chain could not be read.</span>;
  }
  const broken = chain.status === "broken";
  const Icon = broken ? AlertIcon : CheckIcon;
  return (
    <span className={cx("flex items-center gap-1.5", broken ? "text-error" : "text-ok")}>
      <Icon size={16} className="shrink-0" />
      {chainLine(chain)}
    </span>
  );
}
