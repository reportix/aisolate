"use client";

import { useRouter, useSearchParams } from "next/navigation";
import { useState } from "react";
import { OpeningRequestForm, REQUEST_FIELDS, requestFromAddress } from "@/components/OpeningForm";
import { PageHeader } from "@/components/PageHeader";
import { SaveBanner } from "@/components/SaveBanner";
import { api } from "@/lib/api";
import { splitErrors } from "@/lib/build";
import { useSave } from "@/lib/scope";

/**
 * A request to read one person's audit text, started from the address of the line it came from
 * (`?key_id=&from=&to=&space=&airlock=`); once made, its opening's page.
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

  return (
    <div className="grid gap-6">
      <PageHeader
        title="New request"
        description="Ask to read the audit text of the person whose key a sealed line names, for a period and a scope. It opens once it is approved (by default by an approver other than you); every step is on the record."
      />
      {problem && <SaveBanner message={problem} />}
      <OpeningRequestForm
        initial={initial}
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
    </div>
  );
}
