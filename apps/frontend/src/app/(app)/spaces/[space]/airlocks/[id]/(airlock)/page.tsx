"use client";

import { Banner, Section, buttonClass } from "@aisolate/ui";
import Link from "next/link";
import { useState } from "react";
import { BuiltVersionTable } from "@/components/BuiltVersionTable";
import { ConfirmWithdraw } from "@/components/Confirm";
import { ConversationCounts } from "@/components/ConversationCounts";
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
import { useLoad } from "@/lib/useLoad";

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
  const { errors, busy, save } = useSave(setBanner);
  const [withdrawing, setWithdrawing] = useState<BuiltVersion | null>(null);
  const problem = banner ?? statsBanner ?? (plainErrors(errors) || null);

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
    </div>
  );
}
