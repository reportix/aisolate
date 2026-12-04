"use client";

import { Banner, buttonClass } from "@aisolate/ui";
import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import { BuildEditor } from "@/components/BuildEditor";
import { EntityLoading, PageHeader } from "@/components/PageHeader";
import { SaveBanner } from "@/components/SaveBanner";
import { useSession } from "@/components/Session";
import { api } from "@/lib/api";
import { actionsOf, formOf, settled, splitErrors, stateLabel, stateSentence } from "@/lib/build";
import { useSave } from "@/lib/scope";
import { useLoad } from "@/lib/useLoad";

/**
 * One built version: what it follows and where it stands, the reviewer's note, and its editor while
 * it is a draft of the viewer's. A save restarts its pods; one that fits repairs an Invalid draft.
 */
export default function BuiltVersionPage() {
  const router = useRouter();
  const {
    space: spaceId,
    airlock: airlockId,
    version: name,
  } = useParams<{ space: string; airlock: string; version: string }>();
  const me = useSession().email ?? "";
  const {
    data: loaded,
    banner,
    setBanner,
  } = useLoad(
    `${spaceId}/${airlockId}/${name}`,
    async (t) => {
      const [version, opened] = await Promise.all([
        api.build.get(t, spaceId, airlockId, name),
        // Whether a new draft can still be built from a published one; without it the version
        // stands, and its sentence holds whether its opened version is open or not.
        settled(api.build.opened(t, spaceId), "Could not read the opened versions"),
      ]);
      return { version, opened: "data" in opened ? opened.data : null };
    },
    "Could not load the version",
  );
  const { errors, busy, save } = useSave(setBanner);
  const split = splitErrors(errors);

  if (!loaded) return <EntityLoading banner={banner} width="w-32" rows={4} cols={1} />;

  const { version: data, opened } = loaded;
  const problem = banner ?? split.banner;
  // Only its builder edits it, and only as a draft; the role decides nothing here.
  const editable = actionsOf(data, me, "builder").includes("edit");

  return (
    <div className="grid gap-6">
      <PageHeader
        title={`Version ${data.version}`}
        description={`Built from ${data.built_from} of ${data.opened.airlock_name} · ${stateLabel(data)}`}
        dates={data}
      />
      {problem && <SaveBanner message={problem} />}
      {data.review_note && (
        <p className="max-w-2xl text-sm whitespace-pre-wrap wrap-anywhere">
          <span className="text-ink-tertiary">The reviewer&apos;s note: </span>
          {data.review_note}
        </p>
      )}
      {editable ? (
        <BuildEditor
          opened={data.opened}
          initial={formOf(data)}
          existing
          builder={data.built_by}
          invalidReason={data.invalid_reason}
          label="Save"
          errors={split.fields}
          busy={busy}
          onSubmit={(form) =>
            void save(
              (t) => api.build.save(t, spaceId, form, data.updated_at),
              () => "/builder",
            )
          }
          onCancel={() => router.push("/builder")}
        />
      ) : (
        <div className="grid justify-items-start gap-3">
          {/* The editor shows the reason on a draft; here it stands alone. */}
          {data.invalid_reason && (
            <Banner message={`Invalid, so it runs nothing: ${data.invalid_reason}.`} />
          )}
          <p className="text-sm text-ink-secondary">{stateSentence(data, me, opened)}</p>
          <Link href="/builder" className={buttonClass("secondary")}>
            Back to Build
          </Link>
        </div>
      )}
    </div>
  );
}
