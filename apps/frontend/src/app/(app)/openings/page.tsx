"use client";

import { Banner, Section } from "@aisolate/ui";
import { LoadMore } from "@/components/LoadMore";
import { OpeningRecord } from "@/components/OpeningRecord";
import { OpeningTable } from "@/components/OpeningTable";
import { PageHeader } from "@/components/PageHeader";
import { useSession } from "@/components/Session";
import { api } from "@/lib/api";
import type { OpeningsView } from "@/lib/openings";
import { openingsSectionsOf } from "@/lib/rail";
import { useLoad, usePaged } from "@/lib/useLoad";
import { useOverview } from "@/lib/useOverview";

/**
 * The openings of a person's audit text: the viewer's own requests, those waiting for their
 * decision, every request, and the record of every step with its chain's state; each section for
 * who has it (openingsSectionsOf).
 */
export default function OpeningsPage() {
  const { admin, auditor, approver, requester } = useSession();
  // As the shell counts a developer: who sees a space. A developer's requests show once it says so.
  const developer = Boolean(useOverview().data?.spaces.length);
  const show = openingsSectionsOf({ admin, auditor, approver, developer }, requester);
  return (
    <div className="grid gap-6">
      <PageHeader
        title="Openings"
        description="Requests to read one person's audit text for a period. A request opens once it is approved (by default by an approver other than its requester), and stays open for a limited time. Every step is on the record."
      />
      {show.mine && (
        <OpeningsSection
          view="mine"
          title="My requests"
          description="Your requests, whatever became of them."
          empty="You have requested no opening yet."
          fail="Could not load your requests"
        />
      )}
      {show.waiting && (
        <OpeningsSection
          view="waiting"
          title="Waiting for my approval"
          description="Requests of others that await a decision. Nobody decides their own."
          empty="No request waits for your approval."
          fail="Could not load the requests waiting for your approval"
        />
      )}
      {show.history && (
        <OpeningsSection
          view="all"
          title="History"
          description="Every request, newest first."
          empty="No opening has been requested yet."
          fail="Could not load the history of the openings"
        />
      )}
      {show.history && <RecordSection />}
    </div>
  );
}

type SectionProps = {
  view: OpeningsView;
  title: string;
  description: string;
  empty: string;
  fail: string;
};

/** One view of the openings, newest first, a page at a time. */
function OpeningsSection({ view, title, description, empty, fail }: SectionProps) {
  const { data, banner, more, loadMore } = usePaged(
    `openings/${view}`,
    async (t, cursor) => {
      const page = await api.openings.list(t, { view, cursor });
      return { items: page.openings, next: page.next_cursor };
    },
    fail,
  );
  if (banner) return <Banner message={banner} />;
  return (
    <>
      <Section title={title} description={description} loading={!data && { rows: 3, cols: 7 }}>
        {data && <OpeningTable openings={data.items} empty={empty} />}
      </Section>
      {data?.next && <LoadMore more={more} onClick={loadMore} />}
    </>
  );
}

/** The record of every opening, newest first, a page at a time, under its chain's state. */
function RecordSection() {
  const { data, banner, more, loadMore } = usePaged(
    "openings/events",
    async (t, before) => {
      const page = await api.openings.events(t, { before });
      return { items: page.events, next: page.next_cursor };
    },
    "Could not load the record of the openings",
  );
  // The chain is checked apart: a failure leaves the record readable.
  const verify = useLoad(
    "openings/verify",
    (t) => api.openings.verify(t),
    "Could not check the record's chain",
  );
  if (banner) return <Banner message={banner} />;
  return (
    <>
      <OpeningRecord
        events={data?.items ?? null}
        chain={verify.data ?? (verify.banner ? "failed" : "checking")}
      />
      {data?.next && <LoadMore more={more} onClick={loadMore} />}
    </>
  );
}
