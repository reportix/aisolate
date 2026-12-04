"use client";

import { Banner, Section } from "@aisolate/ui";
import { useRouter, useSearchParams } from "next/navigation";
import { useState } from "react";
import { OpeningRequestForm, REQUEST_FIELDS, requestFromAddress } from "@/components/OpeningForm";
import { PageHeader } from "@/components/PageHeader";
import { SaveBanner } from "@/components/SaveBanner";
import { useSession } from "@/components/Session";
import { api } from "@/lib/api";
import { splitErrors } from "@/lib/build";
import { requestableSpaces } from "@/lib/roles";
import { useSave } from "@/lib/scope";
import { useOverview } from "@/lib/useOverview";

/**
 * A request to read one person's audit text, started from the address of the line it came from
 * (`?key_id=&from=&to=&space=&airlock=`), for a scope the requester may name; once made, its
 * opening's page.
 */
export default function NewOpeningPage() {
  const router = useRouter();
  // The router's, not the window's: an audit event's Request opening renders this page before the
  // address bar shows its query.
  const query = useSearchParams();
  const [initial] = useState(() => requestFromAddress(query.toString()));
  const [banner, setBanner] = useState<string | null>(null);
  const { errors, busy, save } = useSave(setBanner);
  const split = splitErrors(errors, REQUEST_FIELDS);
  const problem = banner ?? split.banner;
  const { requester, roles } = useSession();
  const overview = useOverview();
  // An auditor may name any space. A developer's are in the overview, which their form waits for:
  // it chooses its scope once, as it starts.
  const spaces = requester
    ? null
    : overview.data
      ? requestableSpaces(roles, overview.data.spaces)
      : undefined;

  return (
    <div className="grid gap-6">
      <PageHeader
        title="New request"
        description="Ask to read the audit text of the person whose key a sealed line names, for a period and a scope. A developer asks for the lines of one of their spaces. It opens once it is approved (by default by an approver other than you); every step is on the record."
      />
      {problem && <SaveBanner message={problem} />}
      {spaces !== undefined ? (
        <OpeningRequestForm
          initial={initial}
          spaces={spaces}
          errors={split.fields}
          busy={busy}
          onSubmit={(form) =>
            void save(
              (t) => api.openings.request(t, form),
              (opening) => `/openings/${opening.id}`,
            )
          }
          onCancel={() => router.push("/openings")}
        />
      ) : overview.error ? (
        <Banner message={overview.error} />
      ) : (
        <Section loading={{ rows: 4, cols: 2 }} />
      )}
    </div>
  );
}
