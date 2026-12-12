"use client";

import { Field, Section, cx, fieldClass } from "@aisolate/ui";
import { useState } from "react";
import type { Airlock, AirlockVersion, Lending, ToolServer, VersionForm } from "@/lib/types";
import { validateVersion } from "@/lib/validate";
import { type ConnectorDraft, validateConnector, withConnector } from "@/lib/version";
import { DefinitionRow, Mono, MonoChips } from "./Definition";
import { FormColumn, type Labels, useProblems } from "./FormProblems";
import { OWN_CLIENT } from "./ToolServerTable";

export type { ConnectorDraft };

const FIELDS: Labels = {
  name: "Name",
  description: "Description",
  "connector.toolServer": "Tool server",
  tools: "Tools",
};

/**
 * The loader's words for the block name a place in it with no colon after it, `connector.toolServer
 * is required`: they go by their prefix.
 */
const BLOCKS = ["connector.toolServer"];

/** One tool per line as typed: blank lines and surrounding spaces are no tool. */
const toolsOf = (typed: string) =>
  typed
    .split("\n")
    .map((t) => t.trim())
    .filter(Boolean);

type Props = {
  initial: ConnectorDraft;
  /** An edited connector's name is fixed. */
  nameReadOnly?: boolean;
  /** Its airlock's tool servers: those it may name. */
  toolServers: ToolServer[];
  /** The primary's words. */
  label: string;
  errors: string[];
  busy: boolean;
  onSubmit: (draft: ConnectorDraft) => void;
  onCancel: () => void;
};

/**
 * A connector's form: its name and description, one of its airlock's tool servers, chosen on
 * purpose, and the tools it offers, one per line, by the server's names. A tool server it names
 * that the airlock no longer has stays chosen and says so. The backend's refusals show under their
 * fields.
 */
export function ConnectorForm({
  initial,
  nameReadOnly,
  toolServers,
  label,
  errors,
  busy,
  onSubmit,
  onCancel,
}: Props) {
  const [draft, setDraft] = useState({
    name: initial.name,
    description: initial.description,
    tool_server: initial.tool_server,
    tools: initial.tools.join("\n"),
  });
  const typed: ConnectorDraft = {
    name: draft.name.trim(),
    description: draft.description.trim(),
    tool_server: draft.tool_server,
    tools: toolsOf(draft.tools),
  };
  const found = [...(nameReadOnly ? [] : validateVersion(draft.name)), ...validateConnector(typed)];
  const problems = useProblems(FIELDS, found, errors, BLOCKS);
  const gone = draft.tool_server !== "" && !toolServers.some((s) => s.id === draft.tool_server);

  return (
    <FormColumn
      problems={problems}
      onSubmit={() => onSubmit(typed)}
      busy={busy}
      label={label}
      onCancel={onCancel}
    >
      <Field
        {...problems.field("name")}
        label="Name"
        help={nameReadOnly ? undefined : "Lowercase letters, digits and dashes."}
      >
        <input
          {...problems.control("name")}
          className={cx(fieldClass, "read-only:bg-desk")}
          readOnly={nameReadOnly}
          value={draft.name}
          onChange={(e) => setDraft({ ...draft, name: e.target.value })}
        />
      </Field>
      <Field {...problems.field("description")} label="Description" optional>
        <textarea
          {...problems.control("description")}
          rows={3}
          className={cx(fieldClass, "resize-y")}
          value={draft.description}
          onChange={(e) => setDraft({ ...draft, description: e.target.value })}
        />
      </Field>
      <Field {...problems.field("connector.toolServer")} label="Tool server">
        <select
          {...problems.control("connector.toolServer")}
          // The sentence under the select is its description too, when it shows.
          aria-describedby={cx(
            "field-connector.toolServer-error field-connector.toolServer-help",
            toolServers.length === 0 && "field-connector.toolServer-none",
          )}
          className={fieldClass}
          value={draft.tool_server}
          onChange={(e) => setDraft({ ...draft, tool_server: e.target.value })}
        >
          {draft.tool_server === "" && (
            <option value="" disabled>
              {toolServers.length > 0 ? "Choose a tool server" : "No tool server yet"}
            </option>
          )}
          {toolServers.map((s) => (
            <option key={s.id} value={s.id}>
              {s.id}
            </option>
          ))}
          {/* The one it names stays chosen when the airlock no longer has it, rather than another. */}
          {gone && (
            <option value={draft.tool_server}>
              {`${draft.tool_server} (not a tool server of this airlock)`}
            </option>
          )}
        </select>
        {toolServers.length === 0 && (
          <p id="field-connector.toolServer-none" className="text-sm text-ink-tertiary">
            {"This airlock has no tool server: add one on its Tool servers tab."}
          </p>
        )}
      </Field>
      <Field
        {...problems.field("tools")}
        label="Tools"
        help="The server's tools this version offers, one per line, by the names the server gives them. Only a tool the server marks read-only is ever offered."
      >
        <textarea
          {...problems.control("tools")}
          rows={4}
          className={cx(fieldClass, "resize-y font-mono")}
          placeholder="one tool per line"
          value={draft.tools}
          onChange={(e) => setDraft({ ...draft, tools: e.target.value })}
        />
      </Field>
    </FormColumn>
  );
}

/**
 * A connector's Edit, under its header: its description, its tool server among its airlock's, and
 * its tools. `onSave` gets the version's form with them, the rest as read.
 */
export function ConnectorEdit({
  airlock,
  version,
  errors,
  busy,
  onSave,
  onCancel,
}: {
  airlock: Airlock;
  version: AirlockVersion;
  errors: string[];
  busy: boolean;
  onSave: (form: VersionForm) => void;
  onCancel: () => void;
}) {
  const { form } = version;
  return (
    <ConnectorForm
      initial={{
        name: version.version,
        description: version.description,
        tool_server: form.connector?.tool_server ?? "",
        tools: form.tools,
      }}
      nameReadOnly
      toolServers={airlock.tool_servers}
      label="Save"
      errors={errors}
      busy={busy}
      onSubmit={(draft) => onSave(withConnector(form, draft))}
      onCancel={onCancel}
    />
  );
}

/**
 * Whether its airlock lends from the connector, from the airlock's lending as read: a block with
 * no entry lends no tool to anyone.
 */
const lendsFrom = (lending: Lending | null, version: string) => {
  if (!lending || lending.to.length === 0) return "Its airlock lends nothing";
  return lending.version === version
    ? "Its airlock lends from this version"
    : `Its airlock lends from version ${lending.version}`;
};

/**
 * A connector's page in place of a chat version's tabs: its tool server, its tools and its state,
 * and why it cannot be tried here. It has no endpoint to copy, no chat and no Try it: every request
 * to its server carries a person, which an operator's sign-in is not.
 */
export function ConnectorView({ airlock, version }: { airlock: Airlock; version: AirlockVersion }) {
  const id = version.form.connector?.tool_server ?? "";
  const server = airlock.tool_servers.find((s) => s.id === id);
  const status = version.cluster_status;
  return (
    <div className="grid gap-6">
      <Section
        title="Tool server"
        description="The outside server whose tools it offers. Each request carries a token the identity provider exchanges for the person's."
      >
        <dl className="divide-y divide-hairline">
          <DefinitionRow label="Id">
            <span className="flex flex-wrap items-baseline gap-x-2">
              <span className="wrap-anywhere">{id}</span>
              {!server && (
                <span className="text-xs text-error">not a tool server of this airlock</span>
              )}
            </span>
          </DefinitionRow>
          <DefinitionRow label="Address">
            <Mono value={server?.url ?? ""} none="—" />
          </DefinitionRow>
          <DefinitionRow label="Audience">
            <Mono value={server?.audience ?? ""} none="—" />
          </DefinitionRow>
          <DefinitionRow label="Client">
            {server ? server.client_id || OWN_CLIENT : <span className="text-ink-tertiary">—</span>}
          </DefinitionRow>
        </dl>
      </Section>
      <Section
        title="Tools"
        description="What it offers, by the server's names. A tool the server does not list, or lists without its read-only mark, is not offered."
      >
        <div className="px-4 py-3 text-sm">
          <MonoChips names={version.form.tools} />
        </div>
      </Section>
      <Section
        title="State"
        description="What the controller reports, and whether its airlock lends from it."
      >
        <dl className="divide-y divide-hairline">
          <DefinitionRow label="Phase">
            {status ? (
              <span className={cx(status.phase === "Invalid" && "text-error")}>{status.phase}</span>
            ) : (
              <span className="text-ink-tertiary">unknown</span>
            )}
          </DefinitionRow>
          {status && (
            <DefinitionRow label="Problems">
              {status.problems.length > 0 ? (
                <ul className="grid gap-1">
                  {status.problems.map((p) => (
                    <li key={p} className="wrap-anywhere">
                      {p}
                    </li>
                  ))}
                </ul>
              ) : (
                <span className="text-ink-tertiary">none</span>
              )}
            </DefinitionRow>
          )}
          <DefinitionRow label="Lending">
            {lendsFrom(airlock.lending, version.version)}
          </DefinitionRow>
        </dl>
      </Section>
      <p className="max-w-2xl text-sm text-ink-secondary">
        {
          "A connector cannot be tried here: every request to its server carries a person, and this page holds an operator's sign-in. Lend a tool to an airlock of your own and ask there."
        }
      </p>
    </div>
  );
}
