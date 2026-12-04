import { DefinitionRow } from "@/components/Definition";
import { number } from "@/lib/text";
import { stamp } from "@/lib/time";
import type { ConversationStats } from "@/lib/types";

type Props = {
  /** Whether the airlock keeps conversations now. */
  keep: boolean;
  stats: ConversationStats;
};

/**
 * What an airlock holds of its people's conversations: numbers alone, never a question or an
 * answer. With keeping off, what is left still shows: it goes at the next retention run.
 */
export function ConversationCounts({ keep, stats }: Props) {
  const held = stats.conversations + stats.people + stats.exchanges > 0;
  const rows: [string, string][] = [
    ["Conversations", number(stats.conversations)],
    ["People", number(stats.people)],
    ["Exchanges", number(stats.exchanges)],
  ];
  if (stats.oldest) rows.push(["Idle longest since", stamp(stats.oldest)]);
  return (
    <div className="grid">
      <p className="px-4 py-3 text-sm font-medium">
        {keep
          ? `Kept for ${number(stats.retention_days)} idle ${stats.retention_days === 1 ? "day" : "days"}`
          : "This airlock keeps no conversations"}
      </p>
      {(keep || held) && (
        <>
          <dl className="divide-y divide-hairline border-t border-hairline">
            {rows.map(([label, value]) => (
              <DefinitionRow key={label} label={label}>
                <span className="font-medium tabular-nums">{value}</span>
              </DefinitionRow>
            ))}
          </dl>
          {!stats.oldest && (
            <p className="px-4 py-3 text-sm text-ink-tertiary">No conversation yet</p>
          )}
        </>
      )}
      <p className="border-t border-hairline px-4 py-3 text-sm text-ink-tertiary">
        Numbers alone: no question or answer is shown to anyone here.
      </p>
    </div>
  );
}
