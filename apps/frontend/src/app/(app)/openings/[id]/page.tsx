"use client";

import { ApiError, Banner } from "@aisolate/ui";
import { useParams } from "next/navigation";
import { useState } from "react";
import { LoadMore } from "@/components/LoadMore";
import { OpeningLines } from "@/components/OpeningLines";
import { OpeningRecord } from "@/components/OpeningRecord";
import { OpeningView } from "@/components/OpeningView";
import { EntityLoading, PageHeader } from "@/components/PageHeader";
import { SaveBanner } from "@/components/SaveBanner";
import { useSession } from "@/components/Session";
import { api } from "@/lib/api";
import { splitErrors } from "@/lib/build";
import { type Opening, STATES, concerns } from "@/lib/openings";
import { useSave } from "@/lib/scope";
import { useLoad, usePaged } from "@/lib/useLoad";

/** The fields of the view's one form: a decision's note. */
const NOTE = { note: "Note" };

/**
 * One opening: its request, its decision, the steps the viewer may take on it, the lines it covers
 * for its requester while it is approved, and its own record, newest first. After a step, or one
 * refused because the opening moved on meanwhile, the opening and its record are read again.
 */
export default function OpeningPage() {
  const { id } = useParams<{ id: string }>();
  const { approver } = useSession();
  const {
    data: opening,
    setData,
    banner,
    setBanner,
  } = useLoad(`openings/${id}`, (t) => api.openings.get(t, id), "Could not load the opening");
  // Every step adds to the record: each one reads it again.
  const [steps, setSteps] = useState(0);
  const record = usePaged(
    `openings/${id}/events/${steps}`,
    async (t, before) => {
      const page = await api.openings.events(t, { opening: id, before });
      return { items: page.events, next: page.next_cursor };
    },
    "Could not load the record of this opening",
  );
  const { errors, setErrors, busy, save } = useSave(setBanner);
  const split = splitErrors(errors, NOTE);

  if (!opening) return <EntityLoading banner={banner} width="w-40" rows={6} cols={2} />;

  const problem = banner ?? split.banner;
  const take = (step: (t: string) => Promise<Opening>) =>
    void save(
      async (t) => {
        try {
          return await step(t);
        } catch (e) {
          // Decided, ended or run out meanwhile: shown as it is now, under the backend's sentence.
          if (e instanceof ApiError && e.status === 409) {
            await api.openings.get(t, id).then(setData, () => undefined);
            setSteps((n) => n + 1);
          }
          throw e;
        }
      },
      (stepped) => {
        setData(stepped);
        setSteps((n) => n + 1);
      },
    );

  return (
    <div className="grid gap-6">
      <PageHeader
        title={`Opening ${opening.id}`}
        description={`${concerns(opening)} · ${opening.from} to ${opening.to} · ${STATES[opening.state]}`}
      />
      {problem && <SaveBanner message={problem} />}
      <OpeningView
        opening={opening}
        approver={approver}
        busy={busy}
        noteErrors={split.fields}
        onApprove={(note) => take((t) => api.openings.approve(t, id, note))}
        onDeny={(note) => take((t) => api.openings.deny(t, id, note))}
        onWithdraw={() => take((t) => api.openings.withdraw(t, id))}
        onClose={() => take((t) => api.openings.close(t, id))}
        onBegin={() => setErrors([])}
      />
      <OpeningLines opening={opening} approver={approver} />
      {record.banner ? (
        <Banner message={record.banner} />
      ) : (
        <OpeningRecord events={record.data?.items ?? null} />
      )}
      {record.data?.next && <LoadMore more={record.more} onClick={record.loadMore} />}
    </div>
  );
}
