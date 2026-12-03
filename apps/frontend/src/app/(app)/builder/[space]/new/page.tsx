"use client";

import { ApiError, TableSkeleton } from "@aisolate/ui";
import { useParams, useRouter, useSearchParams } from "next/navigation";
import { useState } from "react";
import { BuildEditor } from "@/components/BuildEditor";
import { PageHeader } from "@/components/PageHeader";
import { SaveBanner } from "@/components/SaveBanner";
import { useSession } from "@/components/Session";
import { api } from "@/lib/api";
import { formFrom, rebuildFrom, rebuildRefusal, splitErrors } from "@/lib/build";
import { useSave } from "@/lib/scope";
import { useLoad } from "@/lib/useLoad";

/**
 * A new version built from `?airlock=&from=`: a version opened for building, or a published one the
 * viewer built, which stands for the opened version it follows. The editor starts as a copy of it.
 */
export default function NewBuiltVersionPage() {
  const router = useRouter();
  const { space: spaceId } = useParams<{ space: string }>();
  const query = useSearchParams();
  const airlockId = query.get("airlock") ?? "";
  const from = query.get("from") ?? "";
  const me = useSession().email ?? "";
  const [banner, setBanner] = useState<string | null>(null);
  const { data, banner: loadBanner } = useLoad(
    `${spaceId}/${airlockId}/${from}`,
    async (t) => {
      const all = await api.build.opened(t, spaceId);
      const opened = all.find((o) => o.airlock_id === airlockId && o.version === from);
      if (opened) return { opened, initial: formFrom(opened, me), rebuilt: false };
      // Not opened, so a published version of the viewer's whose opened version is still open, or
      // nothing to build from: said in the backend's words before the editor is filled, whatever
      // the version is or is not.
      const published = await api.build.get(t, spaceId, airlockId, from).catch((e) => {
        if (!(e instanceof ApiError && e.status === 404)) throw e;
        throw new Error(`${from} is not a version of ${airlockId} opened for building`);
      });
      const refusal = rebuildRefusal(published, me, all);
      if (refusal) throw new Error(refusal);
      return { opened: published.opened, initial: rebuildFrom(published, me), rebuilt: true };
    },
    "Could not load the version to build from",
  );
  const { errors, busy, save } = useSave(setBanner);
  const split = splitErrors(errors);
  const problem = banner ?? loadBanner ?? split.banner;

  return (
    <div className="grid gap-6">
      <PageHeader
        title="New version"
        description={
          data
            ? `Built from ${from} of ${data.opened.airlock_name}${data.rebuilt ? `, following ${data.opened.version}` : ""}: its handlers, rules and data sources are ${data.opened.version}'s, always.`
            : undefined
        }
      />
      {problem && <SaveBanner message={problem} />}
      {data ? (
        <BuildEditor
          opened={data.opened}
          initial={data.initial}
          builder={me}
          label="Build version"
          errors={split.fields}
          busy={busy}
          onSubmit={(form) =>
            void save(
              (t) => api.build.create(t, spaceId, form),
              () => "/builder",
            )
          }
          onCancel={() => router.push("/builder")}
        />
      ) : (
        !problem && <TableSkeleton rows={4} cols={1} />
      )}
    </div>
  );
}
