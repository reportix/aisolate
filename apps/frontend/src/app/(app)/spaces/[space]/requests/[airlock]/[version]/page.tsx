"use client";

import { Banner } from "@aisolate/ui";
import { useParams } from "next/navigation";
import { useState } from "react";
import { EntityLoading, PageHeader } from "@/components/PageHeader";
import { PublicationReview } from "@/components/PublicationReview";
import { SaveBanner } from "@/components/SaveBanner";
import { useSession } from "@/components/Session";
import { STALE, api } from "@/lib/api";
import { reviewActions, settled, splitErrors, stateLabel } from "@/lib/build";
import { useSave } from "@/lib/scope";
import { useLoad } from "@/lib/useLoad";

/** Said when an approval named a read of the request its builder has saved over since. */
const CHANGED =
  "Its builder changed this request since you opened it: here it is as it is now. Read it again before you approve it.";

/** The fields of the review's one form: a refusal's note. */
const NOTE = { note: "Note" };

/**
 * One publication request, as its reviewer reads it (PublicationReview), approved or refused from
 * here. An approval names the read it approves: when the builder saved since, the backend refuses
 * it, and the page reads the request again and shows it, never approving what was not read.
 */
export default function PublicationReviewPage() {
  const {
    space: spaceId,
    airlock: airlockId,
    version: name,
  } = useParams<{ space: string; airlock: string; version: string }>();
  const me = useSession().email ?? "";
  // Each read of the request is its own load: a stale approval reads it again.
  const [reads, setReads] = useState(0);
  const [changed, setChanged] = useState(false);
  const { data, setData, banner, setBanner } = useLoad(
    `${spaceId}/${airlockId}/${name}/${reads}`,
    async (t) => {
      const [space, request, counted] = await Promise.all([
        api.spaces.get(t, spaceId),
        api.build.get(t, spaceId, airlockId, name),
        // The request stands without its count rather than not at all.
        settled(api.build.counts(t, spaceId, airlockId, name), "Could not count its exchanges"),
      ]);
      return { space, request, exchanges: "data" in counted ? counted.data.exchanges : null };
    },
    "Could not load the request",
  );
  const show = (message: string | null) => {
    if (message !== STALE) return setBanner(message);
    // Nothing is shown meanwhile, so nothing read before can be approved again.
    setData(null);
    setChanged(true);
    setReads((n) => n + 1);
  };
  const { errors, busy, save } = useSave(show);
  const split = splitErrors(errors, NOTE);

  if (!data) return <EntityLoading banner={banner} width="w-40" rows={6} cols={2} />;

  const { space, request, exchanges } = data;
  const requests = `/spaces/${spaceId}/requests`;
  const problem = banner ?? split.banner;

  return (
    <div className="grid gap-6">
      <PageHeader
        title={`Publication of ${request.version}`}
        description={`Built from ${request.built_from} of ${request.opened.airlock_name} by ${request.built_by} · ${stateLabel(request)}`}
        dates={request}
        parents={[
          { kind: "Space", name: space.name, href: `/spaces/${space.id}` },
          {
            kind: "Airlock",
            name: request.opened.airlock_name,
            href: `/spaces/${space.id}/airlocks/${request.airlock_id}`,
          },
        ]}
      />
      {changed && <Banner message={CHANGED} />}
      {problem && <SaveBanner message={problem} />}
      <PublicationReview
        request={request}
        exchanges={exchanges}
        actions={reviewActions(request, me, space.caller_role ?? "builder")}
        busy={busy}
        noteErrors={split.fields}
        onApprove={() => {
          setChanged(false);
          void save(
            // What the page shows, read in one call: the approval names that read.
            (t) => api.build.approve(t, spaceId, airlockId, name, request.updated_at),
            () => requests,
          );
        }}
        onRefuse={(note) => {
          setChanged(false);
          void save(
            (t) => api.build.refuse(t, spaceId, airlockId, name, note),
            () => requests,
          );
        }}
      />
    </div>
  );
}
