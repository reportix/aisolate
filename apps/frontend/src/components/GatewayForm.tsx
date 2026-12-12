"use client";

import { Field, Section, Table, Td, Th, Tr, cx, fieldClass } from "@aisolate/ui";
import { useState } from "react";
import { env } from "@/lib/env";
import { type Entry, catalogOf, originLabel } from "@/lib/resolve";
import type { Airlock, AirlockVersion, Llm, Space, VersionForm } from "@/lib/types";
import { validateVersion } from "@/lib/validate";
import { type GatewayDraft, endpointUrl, noLlm, validateGateway, withGateway } from "@/lib/version";
import { CopyButton } from "./CopyButton";
import { MonoChips } from "./Definition";
import { FormColumn, type Labels, useProblems } from "./FormProblems";

export type { GatewayDraft };

/**
 * What a new version is: a chat version, which runs a project's code, a gateway, or a connector,
 * which offers a tool server's tools.
 */
export type Kind = "chat" | "gateway" | "connector";

const KINDS: [Kind, string, string][] = [
  [
    "chat",
    "Chat version",
    "Answers questions with the model you pick; aisolate deploy brings its code and stages from the project.",
  ],
  [
    "gateway",
    "Gateway",
    "Takes OpenAI chat completion requests for the models you pick and records each request and its answer in the audit. It runs no code.",
  ],
  [
    "connector",
    "Connector",
    "Offers the tools of one of this airlock's tool servers, for other airlocks to borrow. It runs no model and no code, and is never asked.",
  ],
];

/** The new-version page's choice of kind, above its form; once created, a version keeps its kind there. */
export function KindChoice({ value, onChange }: { value: Kind; onChange: (kind: Kind) => void }) {
  return (
    <fieldset className="grid max-w-2xl gap-2">
      <legend className="mb-1 text-sm font-medium text-ink">Kind</legend>
      {KINDS.map(([kind, label, help]) => (
        <label key={kind} className="flex items-start gap-2">
          <input
            type="radio"
            name="kind"
            value={kind}
            checked={value === kind}
            onChange={() => onChange(kind)}
            className="mt-0.5 size-4 shrink-0"
          />
          <span className="grid gap-0.5">
            <span className="text-sm font-medium">{label}</span>
            <span className="text-xs text-ink-tertiary">{help}</span>
          </span>
        </label>
      ))}
    </fieldset>
  );
}

const FIELDS: Labels = {
  name: "Name",
  description: "Description",
  "gateway.models": "Models",
  "gateway.on_behalf_of": "Clients that may name the person",
};

/** One client per line as typed: blank lines and surrounding spaces are no client. */
const clientsOf = (typed: string) =>
  typed
    .split("\n")
    .map((c) => c.trim())
    .filter(Boolean);

type Props = {
  initial: GatewayDraft;
  /** An edited gateway's name is fixed. */
  nameReadOnly?: boolean;
  /** The models its airlock sees, nearest first (catalogOf): those it may offer. */
  catalog: Entry<Llm>[];
  /** The primary's words. */
  label: string;
  errors: string[];
  busy: boolean;
  onSubmit: (draft: GatewayDraft) => void;
  onCancel: () => void;
};

/**
 * A gateway's form: its name and description, the models it offers, picked from its airlock's
 * catalogue with each one's provider, and the clients that may name the person, one per line. A
 * model it lists that the catalogue no longer has stays, checked, so it can be taken off. The
 * backend's refusals show under their fields.
 */
export function GatewayForm({
  initial,
  nameReadOnly,
  catalog,
  label,
  errors,
  busy,
  onSubmit,
  onCancel,
}: Props) {
  const [draft, setDraft] = useState({
    name: initial.name,
    description: initial.description,
    models: initial.models,
    clients: initial.on_behalf_of.join("\n"),
  });
  const known = new Set(catalog.map((m) => m.id));
  const gone = draft.models.filter((id) => !known.has(id));
  const found = [
    ...(nameReadOnly ? [] : validateVersion(draft.name)),
    ...validateGateway(draft.models),
  ];
  const problems = useProblems(FIELDS, found, errors);
  const models = problems.control("gateway.models");
  const toggle = (id: string, on: boolean) =>
    setDraft({
      ...draft,
      models: on ? [...draft.models, id] : draft.models.filter((m) => m !== id),
    });
  const checkbox = (id: string, i: number) => (
    <input
      {...models}
      // The field's id on the first, which its label and a refused submit focus.
      id={i === 0 ? models.id : `${models.id}-${i}`}
      type="checkbox"
      value={id}
      checked={draft.models.includes(id)}
      onChange={(e) => toggle(id, e.target.checked)}
      className="mt-0.5 size-4 shrink-0"
    />
  );

  return (
    <FormColumn
      problems={problems}
      onSubmit={() =>
        onSubmit({
          name: draft.name.trim(),
          description: draft.description.trim(),
          models: draft.models,
          on_behalf_of: clientsOf(draft.clients),
        })
      }
      busy={busy}
      label={label}
      onCancel={onCancel}
    >
      <Field
        {...problems.field("name")}
        label="Name"
        help={
          nameReadOnly ? undefined : "Lowercase letters, digits and dashes; it is in the base URL."
        }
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
      <Field
        {...problems.field("gateway.models")}
        label="Models"
        help="What a request may name in model: the models this airlock sees, its own, its space's and AIsolate's."
      >
        <div role="group" aria-label="Models" className="grid gap-2">
          {catalog.map((m, i) => (
            <label key={m.id} className="flex items-start gap-2">
              {checkbox(m.id, i)}
              <span className="grid gap-0.5">
                <span className="text-sm font-medium">{m.id}</span>
                <span className="text-xs text-ink-tertiary">{`${m.provider} · ${m.model}`}</span>
              </span>
            </label>
          ))}
          {gone.map((id, i) => (
            <label key={id} className="flex items-start gap-2">
              {checkbox(id, catalog.length + i)}
              <span className="grid gap-0.5">
                <span className="text-sm font-medium">{id}</span>
                <span className="text-xs text-error">{"not in this airlock's catalogue"}</span>
              </span>
            </label>
          ))}
          {catalog.length === 0 && gone.length === 0 && (
            <p className="text-sm text-ink-tertiary">
              {"This airlock sees no model: add one on its LLMs page, its space's or AIsolate's."}
            </p>
          )}
        </div>
      </Field>
      <Field
        {...problems.field("gateway.on_behalf_of")}
        label="Clients that may name the person"
        help="Machine clients (azp) that may send AIsolate-On-Behalf-Of with the person's subject, one per line. Any other caller asks as itself."
        optional
      >
        <textarea
          {...problems.control("gateway.on_behalf_of")}
          rows={3}
          className={cx(fieldClass, "resize-y font-mono")}
          placeholder="one client id per line"
          value={draft.clients}
          onChange={(e) => setDraft({ ...draft, clients: e.target.value })}
        />
      </Field>
    </FormColumn>
  );
}

/**
 * A gateway's Edit, under its header: its description, its models, from every one it sees, its
 * own first, and its clients. `onSave` gets the version's form with them, the rest as read.
 */
export function GatewayEdit({
  space,
  airlock,
  version,
  globalLlms,
  errors,
  busy,
  onSave,
  onCancel,
}: {
  space: Space;
  airlock: Airlock;
  version: AirlockVersion;
  /** AIsolate's own models, which every airlock sees. */
  globalLlms: Llm[];
  errors: string[];
  busy: boolean;
  onSave: (form: VersionForm) => void;
  onCancel: () => void;
}) {
  const { form } = version;
  return (
    <GatewayForm
      initial={{
        name: version.version,
        description: version.description,
        models: form.gateway?.models ?? [],
        on_behalf_of: form.gateway?.on_behalf_of ?? [],
      }}
      nameReadOnly
      catalog={catalogOf([
        ["version", form.llms],
        ["airlock", airlock.llms],
        ["space", space.llms],
        ["global", globalLlms],
      ])}
      label="Save"
      errors={errors}
      busy={busy}
      onSubmit={(draft) => onSave(withGateway(form, draft))}
      onCancel={onCancel}
    />
  );
}

/**
 * A gateway's page in place of a chat version's tabs: its OpenAI base URL to copy, its models with
 * their provider and the level that defines each, and the clients that may name the person.
 */
export function GatewayView({
  space,
  airlock,
  version,
}: {
  space: Space;
  airlock: Airlock;
  version: AirlockVersion;
}) {
  // A gateway always has its base URL: only a connector, never asked, has no endpoint.
  const url = endpointUrl(version.endpoint!, env.aisolateUrl);
  const names = { airlock: airlock.name, space: space.name };
  const models = version.gateway_models ?? [];
  return (
    <div className="grid gap-6">
      <Section
        title="OpenAI base URL"
        description="Callers use OpenAI's own client with this base URL, and the person's token or a listed client's."
        action={<CopyButton text={url} />}
      >
        <p className="px-4 py-3">
          <span className="break-all">{url}</span>
        </p>
      </Section>
      <Section
        title="Models"
        description="What a request may name in model, as each resolves from the airlock, the space or the platform."
      >
        <Table>
          <thead>
            <tr>
              <Th>Model</Th>
              <Th>Provider</Th>
              <Th>Name</Th>
              <Th>Level</Th>
            </tr>
          </thead>
          <tbody>
            {models.map((m) => (
              <Tr key={m.id}>
                <Td>{m.id}</Td>
                <Td>{m.provider ?? "—"}</Td>
                <Td className="font-normal">
                  {m.model ?? <span className="text-error">{noLlm(m.id)}</span>}
                </Td>
                <Td className="font-normal">{m.from ? originLabel(m.from, names) : "—"}</Td>
              </Tr>
            ))}
          </tbody>
        </Table>
      </Section>
      <Section
        title="Clients that may name the person"
        description="Machine clients that may send AIsolate-On-Behalf-Of with the person's subject: the lines carry that person, and record the client."
      >
        <div className="px-4 py-3 text-sm">
          <MonoChips
            names={version.form.gateway?.on_behalf_of ?? []}
            none="none: every caller asks as itself"
          />
        </div>
      </Section>
    </div>
  );
}
