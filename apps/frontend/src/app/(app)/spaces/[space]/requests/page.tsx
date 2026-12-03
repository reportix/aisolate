"use client";

import { Banner, Section } from "@aisolate/ui";
import { useParams } from "next/navigation";
import { BuiltVersionTable } from "@/components/BuiltVersionTable";
import { PageHeader } from "@/components/PageHeader";
import { useSession } from "@/components/Session";
import { api } from "@/lib/api";
import { reviewActions } from "@/lib/build";
import { env } from "@/lib/env";
import { useLoad } from "@/lib/useLoad";

/**
 * A space's publication requests: the versions its builders built that await approval, every
 * builder's, each with its builder's note and a link to its review.
 */
export default function PublicationRequestsPage() {
  const { space: spaceId } = useParams<{ space: string }>();
  const me = useSession().email ?? "";
  const { data, banner } = useLoad(
    `${spaceId}/requests`,
    async (t) => {
      const [space, requests] = await Promise.all([
        api.spaces.get(t, spaceId),
        api.build.list(t, spaceId, { state: "awaiting_approval" }),
      ]);
      return { space, requests };
    },
    "Could not load the publication requests",
  );

  return (
    <div className="grid gap-6">
      <PageHeader
        title="Publication requests"
        description="Versions this space's builders built and ask to publish. Review one to see what it changes from the version it follows, then approve it or refuse it."
      />
      {banner && <Banner message={banner} />}
      {!banner && (
        <Section loading={!data && { rows: 3, cols: 7 }}>
          {data && (
            <BuiltVersionTable
              spaceId={spaceId}
              versions={data.requests}
              // The steps are the review's: each row links to it, and offers nothing else.
              actionsOf={(v) => reviewActions(v, me, data.space.caller_role ?? "builder")}
              builders
              requests
              chatUrl={env.chatUrl}
              apiUrl={env.aisolateUrl}
              busy={false}
              onAction={() => undefined}
              empty="No version awaits approval in this space."
            />
          )}
        </Section>
      )}
    </div>
  );
}
