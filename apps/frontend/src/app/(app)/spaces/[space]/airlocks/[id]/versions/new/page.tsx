"use client";

import { Banner, TableSkeleton } from "@aisolate/ui";
import { useParams, useRouter } from "next/navigation";
import { useState } from "react";
import { GatewayForm, type Kind, KindChoice } from "@/components/GatewayForm";
import { IdentityForm } from "@/components/IdentityForm";
import { PageHeader } from "@/components/PageHeader";
import { api } from "@/lib/api";
import { catalogOf } from "@/lib/resolve";
import { useSave } from "@/lib/scope";
import { useLoad } from "@/lib/useLoad";
import { emptyVersionForm, withGateway } from "@/lib/version";

// The backend names the field "version"; the form asks for it as the name.
const toName = (e: string) => e.replace(/^version:/, "name:");

const SAID: Record<Kind, string> = {
  chat: "A name, the model that answers and a description; aisolate deploy brings its code and stages from the project.",
  gateway:
    "A name, a description, the models a caller may name and the clients that may name the person.",
};

/**
 * A new version of either kind: a chat version (a name, the model that answers and a description;
 * its deploy fills the rest) or a gateway (its models from the airlock's catalogue, and its clients).
 */
export default function NewVersionPage() {
  const router = useRouter();
  const { space: spaceId, id } = useParams<{ space: string; id: string }>();
  const versionsHref = `/spaces/${spaceId}/airlocks/${id}/versions`;
  const [banner, setBanner] = useState<string | null>(null);
  const [kind, setKind] = useState<Kind>("chat");
  // The form reads its initial values once, so it waits for every model the airlock sees.
  const { data, banner: loadBanner } = useLoad(
    `${spaceId}/${id}/llms`,
    async (t) => {
      const [space, airlock, globals] = await Promise.all([
        api.spaces.get(t, spaceId),
        api.airlocks.get(t, spaceId, id),
        api.llms.list(t),
      ]);
      return catalogOf([
        ["airlock", airlock.llms],
        ["space", space.llms],
        ["global", globals],
      ]);
    },
    "Could not load the models",
  );
  const { errors, setErrors, busy, save } = useSave(setBanner, toName);
  const problem = banner ?? loadBanner;
  const done = (created: { version: string }) => `${versionsHref}/${created.version}`;

  return (
    <div className="grid gap-6">
      <PageHeader title="New version" description={SAID[kind]} />
      {problem && <Banner message={problem} />}
      <KindChoice
        value={kind}
        onChange={(k) => {
          // The other kind's form has none of the refused fields.
          setKind(k);
          setErrors([]);
          setBanner(null);
        }}
      />
      {data && kind === "gateway" ? (
        <GatewayForm
          initial={{ name: "", description: "", models: [], on_behalf_of: [] }}
          catalog={data}
          label="Save version"
          errors={errors}
          busy={busy}
          onSubmit={(draft) =>
            void save(
              (t) => api.versions.create(t, spaceId, id, withGateway(emptyVersionForm(), draft)),
              done,
            )
          }
          onCancel={() => router.push(versionsHref)}
        />
      ) : data ? (
        <IdentityForm
          initial={{ name: "", description: "" }}
          versionName
          llms={data}
          label="Save version"
          errors={errors}
          busy={busy}
          onSubmit={({ name, description, llm }) =>
            void save(
              (t) =>
                api.versions.create(t, spaceId, id, {
                  ...emptyVersionForm(),
                  version: name,
                  description,
                  llm: llm ?? "",
                }),
              done,
            )
          }
          onCancel={() => router.push(versionsHref)}
        />
      ) : (
        !problem && <TableSkeleton rows={3} cols={1} />
      )}
    </div>
  );
}
