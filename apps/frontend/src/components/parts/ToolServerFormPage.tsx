"use client";

import { useParams } from "next/navigation";
import { ToolServerForm } from "@/components/ToolServerForm";
import { useScopeForm } from "@/lib/scope";
import { RowFormPage } from "./RowFormPage";

/**
 * One outside tool server of an airlock: a new row at tool-servers/new, the row `tsId` at its edit
 * page. A save sends the whole airlock back with the row added or changed.
 */
export default function ToolServerFormPage() {
  const { tsId } = useParams<{ tsId?: string }>();
  const state = useScopeForm("tool-servers", "tool_servers", tsId, {
    id: "",
    url: "",
    audience: "",
    client_id: null,
    secret_ref: "",
  });

  return (
    <RowFormPage
      noun="tool server"
      id={tsId}
      description={`An outside tool server of ${state.name}: a connector offers its tools by its id.`}
      state={state}
      Form={ToolServerForm}
    />
  );
}
