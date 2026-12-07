"use client";

import { Banner, Section, buttonClass } from "@aisolate/ui";
import Link from "next/link";
import { useState } from "react";
import { BuiltVersionTable } from "@/components/BuiltVersionTable";
import { ConfirmWithdraw } from "@/components/Confirm";
import { ConversationCounts } from "@/components/ConversationCounts";
import { LendingSection } from "@/components/LendingSection";
import { useSession } from "@/components/Session";
import { VersionTable } from "@/components/VersionTable";
import { api } from "@/lib/api";
import { actionsOnAirlockPage } from "@/lib/build";
import { env } from "@/lib/env";
import { mayChange } from "@/lib/roles";
import { useSave } from "@/lib/scope";
import { plainErrors } from "@/lib/text";
import type { BuiltVersion } from "@/lib/types";
import { useAirlock } from "@/lib/useAirlock";
import { useLoad, usePaged } from "@/lib/useLoad";

/** What the backend sends of the lending record at most in one page. */
const LENDING_PAGE = 500;

/**
 * The Overview tab: the airlock's versions, each on its own endpoint; under them the versions its
 * space's builders built, every builder's, with where each stands, and each request's review and
 * the withdrawal.
 */
export default function AirlockOverviewPage() {
  const { space, airlock, versions } = useAirlock();
  const me = useSession().email ?? "";
  // Its own load: the developers' versions stand when the built ones cannot be read.
  const {
    data: built,
    setData: setBuilt,
    banner,
    setBanner,
  } = useLoad(
    `${space.id}/${airlock.id}/built`,
    (t) => api.build.list(t, space.id, { airlock: airlock.id }),
    "Could not load the built versions",
  );
  // Its own load too: a failure shows the banner and leaves the versions.
  const { data: stats, banner: statsBanner } = useLoad(
    `${space.id}/${airlock.id}/conversations`,
    (t) => api.airlocks.conversationStats(t, space.id, airlock.id),
    "Could not load the conversation counts",
  );
  // Its own loads too, the overview and the record's pages: one banner for both, the others stand.
  const { data: overview, banner: overviewBanner } = useLoad(
    `${space.id}/${airlock.id}/lending`,
    (t) => api.lending.get(t, space.id, airlock.id),
    "Could not load the lending",
  );
  const record = usePaged(
    `${space.id}/${airlock.id}/lending-events`,
    async (t, cursor) => {
      const rows = await api.lending.events(
        t,
        space.id,
        airlock.id,
        cursor === null ? undefined : Number(cursor),
      );
      // A page holds 500 rows at most: a full one may be followed, a shorter one is the last.
      return {
        items: rows,
        next: rows.length >= LENDING_PAGE ? String(rows[rows.length - 1].id) : null,
      };
    },
    "Could not load the lending record",
  );
  const lendingBanner = overviewBanner ?? record.banner;
  const { errors, busy, save } = useSave(setBanner);
  const [withdrawing, setWithdrawing] = useState<BuiltVersion | null>(null);
  const problem = banner ?? statsBanner ?? lendingBanner ?? (plainErrors(errors) || null);

  const withdraw = (v: BuiltVersion) =>
    void save(
      (t) => api.build.withdraw(t, space.id, v.airlock_id, v.version),
      (saved) => {
        setBuilt((list) => list && list.map((x) => (x.version === saved.version ? saved : x)));
        setWithdrawing(null);
      },
    );

  return (
    <div className="grid gap-6">
      <Section
        title="Versions"
        description="Each on its own endpoint: aisolate deploy brings one, New version starts one by name."
        action={
          mayChange(space, true) && (
            <Link
              href={`/spaces/${space.id}/airlocks/${airlock.id}/versions/new`}
              className={buttonClass()}
            >
              New version
            </Link>
          )
        }
      >
        <VersionTable space={space} airlock={airlock} versions={versions} />
      </Section>
      {problem && <Banner message={problem} />}
      {withdrawing && (
        <ConfirmWithdraw
          key={withdrawing.version}
          version={withdrawing.version}
          busy={busy}
          onConfirm={() => withdraw(withdrawing)}
          onCancel={() => setWithdrawing(null)}
        />
      )}
      {(built || !banner) && (
        <Section
          title="Built versions"
          description="Built by the space's builders from the versions opened for building. Only its testers can ask a draft; once approved, everyone the airlock admits can."
          loading={!built && { rows: 2, cols: 7 }}
        >
          {built && (
            <BuiltVersionTable
              spaceId={space.id}
              versions={built}
              actionsOf={(v) => actionsOnAirlockPage(v, me, space.caller_role ?? "builder")}
              builders
              chatUrl={env.chatUrl}
              apiUrl={env.aisolateUrl}
              busy={busy}
              onAction={(v, step) => {
                if (step === "withdraw") setWithdrawing(v);
              }}
              empty="No version of this airlock was built yet."
            />
          )}
        </Section>
      )}
      {(stats || !statsBanner) && (
        <Section
          title="Conversations"
          description="What this airlock holds of its people's conversations."
          loading={!stats && { rows: 2, cols: 2 }}
        >
          {stats && <ConversationCounts keep={airlock.conversations.keep} stats={stats} />}
        </Section>
      )}
      {overview && record.data && (
        <LendingSection
          overview={overview}
          events={record.data.items}
          hasMore={record.data.next !== null}
          loadingMore={record.more}
          onMore={() => void record.loadMore()}
        />
      )}
    </div>
  );
}
