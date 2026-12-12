"use client";

import { Banner, Button, Skeleton, Tabs } from "@aisolate/ui";
import Link from "next/link";
import { useParams, usePathname } from "next/navigation";
import { useEffect, useState, type ReactNode } from "react";
import { IdentityForm } from "@/components/IdentityForm";
import { lendingVersionsOf } from "@/components/LendingFields";
import { EntityLoading, PageHeader } from "@/components/PageHeader";
import { SaveBanner } from "@/components/SaveBanner";
import { api, orNullWhenRefused } from "@/lib/api";
import { dataErrorMessage } from "@/lib/audit";
import { mayChange } from "@/lib/roles";
import { toolsOpenLine, useSave, writeOwner } from "@/lib/scope";
import { clock } from "@/lib/time";
import type { Airlock } from "@/lib/types";
import { AirlockContext } from "@/lib/useAirlock";
import { useLoad } from "@/lib/useLoad";
import { subscribeOverview } from "@/lib/useOverview";

/**
 * One airlock: its header, then Overview | Models | Data sources | Tool servers over one load of
 * it; its versions have pages of their own.
 */
export default function AirlockLayout({ children }: { children: ReactNode }) {
  const { space: spaceId, id } = useParams<{ space: string; id: string }>();
  // The layout stays across the tabs, so the open tab is read from the path on every render.
  const pathname = usePathname();
  const [editing, setEditing] = useState(false);
  // A tab's save (models, data sources, tool servers) changes the airlock under this header:
  // every save calls reloadOverview(), so the airlock is read again after each.
  const [saves, setSaves] = useState(0);
  useEffect(() => subscribeOverview(() => setSaves((n) => n + 1)), []);
  const { data, setData, banner, setBanner } = useLoad(
    `${spaceId}/${id}/${saves}`,
    async (t) => {
      const [space, airlock, versions, dataError] = await Promise.all([
        api.spaces.get(t, spaceId),
        api.airlocks.get(t, spaceId, id),
        api.versions.list(t, spaceId, id),
        // The airlock shows without it rather than not at all.
        api.audit.dataError(t, spaceId, id).catch(() => null),
      ]);
      return { space, airlock, versions, dataError };
    },
    "Could not load the airlock",
  );
  // What moving the lending would take from whom, read when Edit opens rather than on every visit:
  // the answer counts a month of calls. A read the backend refuses or fails leaves the form without
  // the lending fields, under a banner, and its save sends the airlock's block back as read
  // (writeOwner), so nothing is withdrawn; a lost sign-in or an outage goes where onApiError sends it.
  const { data: lent } = useLoad(
    editing ? `${spaceId}/${id}/lending/${saves}` : "",
    async (t) =>
      editing ? { overview: await orNullWhenRefused(api.lending.get(t, spaceId, id)) } : null,
    "Could not load what this airlock lends",
  );
  const { errors, setErrors, busy, save } = useSave(setBanner);

  if (!data) {
    return <EntityLoading banner={banner} width="w-48" rows={3} cols={5} />;
  }

  const { space, airlock, dataError } = data;
  const base = `/spaces/${spaceId}/airlocks/${id}`;
  const tabs = [
    { href: base, label: "Overview" },
    { href: `${base}/llms`, label: "Models" },
    { href: `${base}/data-sources`, label: "Data sources" },
    { href: `${base}/tool-servers`, label: "Tool servers" },
  ];
  // A section's add or edit page keeps its tab open, as the rail keeps its row lit.
  const open = tabs.find((t) => t.href !== base && pathname.startsWith(`${t.href}/`))?.href;

  return (
    <div className="grid gap-6">
      <PageHeader
        tile={{ id: airlock.id, name: airlock.name }}
        title={airlock.name}
        description={airlock.description || undefined}
        dates={airlock}
        parents={[{ kind: "Space", name: space.name, href: `/spaces/${space.id}` }]}
        actions={
          !editing &&
          mayChange(space, true) && (
            <Button variant="secondary" onClick={() => setEditing(true)}>
              Edit
            </Button>
          )
        }
      />
      {airlock.tool_callers.length > 0 && (
        <p className="text-sm text-ink-secondary">{toolsOpenLine(airlock.tool_callers)}</p>
      )}
      {banner && <SaveBanner message={banner} />}
      {dataError && <Banner message={dataErrorMessage(dataError, clock(dataError.ts))} />}

      {editing && lent && !lent.overview && (
        <Banner message="What this airlock lends could not be read: saving leaves its lending as it is." />
      )}

      {/* Editing hides the tabs, so the form's save stays the page's one primary action. */}
      {editing && !lent ? (
        // The form waits for the lending: its fields start from what the form first holds.
        <Skeleton className="h-64 max-w-2xl" />
      ) : editing ? (
        <IdentityForm
          initial={{
            id: airlock.id,
            name: airlock.name,
            description: airlock.description,
            roles: airlock.roles,
            tool_callers: airlock.tool_callers,
            conversations: airlock.conversations,
            lending: airlock.lending,
          }}
          lists={["roles", "toolCallers"]}
          lending={
            lent?.overview
              ? { versions: lendingVersionsOf(data.versions), moves: lent.overview.moves }
              : undefined
          }
          id="fixed"
          url={{ label: "Airlock URL", path: `/spaces/${space.id}/airlocks/` }}
          label="Save"
          errors={errors}
          busy={busy}
          onSubmit={(identity) =>
            void save(
              // As every tab's save: the airlock as read, the form's fields over it, so its lending
              // goes back unless the form sends its own (scope.test.ts pins it).
              (t) => writeOwner(t, { spaceId, airlockId: id, space, airlock }, identity),
              (saved) => {
                // The route names the airlock, so writeOwner answers the airlock.
                setData({ ...data, airlock: saved as Airlock });
                setEditing(false);
              },
            )
          }
          onCancel={() => {
            setEditing(false);
            setErrors([]);
          }}
        />
      ) : (
        <>
          <Tabs linkAs={Link} label="Airlock" current={open ?? pathname} items={tabs} />
          <AirlockContext value={data}>{children}</AirlockContext>
        </>
      )}
    </div>
  );
}
