"use client";

import { Section, buttonClass } from "@aisolate/ui";
import Link from "next/link";
import { useState } from "react";
import { PageHeader } from "@/components/PageHeader";
import { SaveBanner } from "@/components/SaveBanner";
import { SecretView } from "@/components/SecretView";
import { ToolServerForm } from "@/components/ToolServerForm";
import { ToolServerTable, toolServerView } from "@/components/ToolServerTable";
import { useToolServers } from "@/lib/scope";
import { EditPanel } from "./EditPanel";

/** The outside tool servers of an airlock, by id: its own alone, since no other level has any. */
export default function ToolServersPage() {
  const c = useToolServers();
  // The row whose View is open above the list; Edit opens there too, one of the two at a time.
  const [viewing, setViewing] = useState<string | null>(null);
  const viewed = !c.form && c.rows?.find((r) => r.id === viewing);

  return (
    <div className="grid gap-6">
      <PageHeader
        title="Tool servers"
        description="The outside tool servers this airlock's connectors offer the tools of: the organisation's own servers of the Model Context Protocol. A secret is kept encrypted; an admin sees it from View."
      />
      {c.problem && <SaveBanner message={c.problem} />}
      {c.form && <EditPanel noun="tool server" state={c.form} Form={ToolServerForm} />}
      {viewed && (
        <SecretView key={viewed.id} {...toolServerView(viewed)} onClose={() => setViewing(null)} />
      )}
      {(c.rows || !c.problem) && (
        <Section
          action={
            c.mayChange &&
            c.airlock && (
              <Link href={`${c.base}/tool-servers/new`} className={buttonClass()}>
                Add tool server
              </Link>
            )
          }
          loading={!c.rows && { rows: 3, cols: 6 }}
        >
          {c.rows && (
            <ToolServerTable
              rows={c.rows}
              actions={{
                onView: (id) => {
                  c.edit(null);
                  setViewing(id);
                },
                edit: c.mayChange
                  ? {
                      onEdit: (id) => {
                        setViewing(null);
                        c.edit(id);
                      },
                      busy: c.busy,
                      onRemove: c.remove,
                    }
                  : undefined,
              }}
            />
          )}
        </Section>
      )}
    </div>
  );
}
