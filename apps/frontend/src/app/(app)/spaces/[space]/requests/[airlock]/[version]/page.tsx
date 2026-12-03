"use client";

import { useParams } from "next/navigation";
import { EntityLoading, PageHeader } from "@/components/PageHeader";
import { PublicationReview } from "@/components/PublicationReview";
import { SaveBanner } from "@/components/SaveBanner";
import { useSession } from "@/components/Session";
import { api } from "@/lib/api";
import { reviewActions, splitErrors, stateLabel } from "@/lib/build";
import { approveAsRead, readReview, reviewStep } from "@/lib/review";
import { useSave } from "@/lib/scope";
import type { BuiltVersion } from "@/lib/types";
import { useLoad } from "@/lib/useLoad";

/** The fields of the review's one form: a refusal's note. */
const NOTE = { note: "Note" };

/**
 * One publication request, as its reviewer reads it (PublicationReview), approved or refused from
 * here. What an approval names and what follows a refused step are lib/review's: approveAsRead
 * and reviewStep, which reads the request again when it is no longer what the page shows.
 */
export default function PublicationReviewPage() {
  const {
    space: spaceId,
    airlock: airlockId,
    version: name,
  } = useParams<{ space: string; airlock: string; version: string }>();
  const me = useSession().email ?? "";
  const { data, setData, banner, setBanner } = useLoad(
    `${spaceId}/${airlockId}/${name}`,
    (t) => readReview(t, spaceId, airlockId, name),
    "Could not load the request",
  );
  const { errors, busy, save } = useSave(setBanner);
  const split = splitErrors(errors, NOTE);

  if (!data) return <EntityLoading banner={banner} width="w-40" rows={6} cols={2} />;

  const { space, request, exchanges, residency } = data;
  const problem = banner ?? split.banner;
  const take = (step: (t: string) => Promise<BuiltVersion>) =>
    void save(
      (t) =>
        reviewStep(t, step, async (again) =>
          setData(await readReview(again, spaceId, airlockId, name)),
        ),
      () => `/spaces/${spaceId}/requests`,
    );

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
      {problem && <SaveBanner message={problem} />}
      <PublicationReview
        request={request}
        exchanges={exchanges}
        residency={residency}
        actions={reviewActions(request, me, space.caller_role ?? "builder")}
        busy={busy}
        noteErrors={split.fields}
        onApprove={() => take((t) => approveAsRead(t, spaceId, request))}
        onRefuse={(note) =>
          take((t) => api.build.refuse(t, spaceId, request.airlock_id, request.version, note))
        }
      />
    </div>
  );
}
