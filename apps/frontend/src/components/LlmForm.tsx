"use client";

import { Field, cx, fieldClass } from "@aisolate/ui";
import { useState } from "react";
import { residencyNotice } from "@/lib/bedrock";
import type { LlmInput } from "@/lib/types";
import { validateLlms } from "@/lib/validate";
import { FormColumn, useProblems, type Labels, type RowFormProps } from "./FormProblems";

/** The model clients an airlock can run, by id with the UI's word for each; the backend refuses any other. */
export const PROVIDERS: Record<string, string> = {
  ollama: "Ollama",
  openai: "OpenAI-compatible",
  bedrock: "Amazon Bedrock",
};

/** The provider's word, a stored one the list lacks as its id. */
export const providerLabel = (id: string) => PROVIDERS[id] ?? id;

/** The provider whose server takes an API key. */
const KEYED = "openai";

/** The provider that takes an access key ID and a secret access key in its place. */
const BEDROCK = "bedrock";

/** A typed credential is for the provider it was typed for: the others' fields are cleared. */
const NO_KEYS = { api_key: "", access_key_id: "", secret_access_key: "" };

const BEDROCK_HELP = "Stored encrypted; an admin can see them from View.";

/**
 * Blank keys keep the stored Secret only while the provider and the URL stay as saved: with a new
 * one the backend asks for the keys again, so the form says to leave them blank only then.
 */
export const keepsStoredKeys = (row: LlmInput, stored: LlmInput) =>
  Boolean(row.secret_ref) &&
  row.provider === stored.provider &&
  row.url.trim() === stored.url.trim();

/** One model of AIsolate, a space or an airlock: the id code and aisolate.yaml name, its server and model. */
export function LlmForm({
  rows,
  index,
  edit,
  label,
  errors,
  busy,
  onSubmit,
  onCancel,
}: RowFormProps<LlmInput>) {
  const [row, setRow] = useState<LlmInput>({
    ...rows[index],
    provider: rows[index].provider || Object.keys(PROVIDERS)[0],
  });
  // A save that comes back refused drops the typed key, so none outlives its request.
  const [saving, setSaving] = useState(busy);
  if (busy !== saving) {
    setSaving(busy);
    if (!busy) setRow((r) => ({ ...r, ...NO_KEYS }));
  }
  const set = (patch: Partial<LlmInput>) => setRow({ ...row, ...patch });

  const at = `llms[${index}]`;
  const labels: Labels = {
    [`${at}.id`]: "Id",
    [`${at}.provider`]: "Provider",
    [`${at}.url`]: "URL",
    [`${at}.model`]: "Model",
    [`${at}.api_key`]: "API key",
    [`${at}.access_key_id`]: "Access key ID",
    [`${at}.secret_access_key`]: "Secret access key",
  };
  const all = rows.map((r, i) => (i === index ? row : r));
  // The other rows were valid when saved; only this one's problems have a field to show them in.
  const found = validateLlms(all).filter((e) => e.startsWith(`${at}.`));
  const problems = useProblems(labels, found, errors);
  // A stored provider the list lacks stays listed, so an edit never changes it unseen.
  const providers = [...new Set([...Object.keys(PROVIDERS), rows[index].provider].filter(Boolean))];
  const keyed = row.provider === KEYED;
  const bedrock = row.provider === BEDROCK;
  const keeps = keepsStoredKeys(row, rows[index]);
  const model = problems.field(`${at}.model`).id;
  const notice = bedrock && row.model.trim() ? residencyNotice(row.model.trim(), row.url) : "";
  const trimmed = (r: LlmInput): LlmInput => ({
    ...r,
    id: r.id.trim(),
    url: r.url.trim(),
    model: r.model.trim(),
  });

  return (
    <FormColumn
      problems={problems}
      onSubmit={() => onSubmit(all.map((r, i) => (i === index ? trimmed(r) : r)))}
      busy={busy}
      label={label}
      onCancel={onCancel}
    >
      <Field
        {...problems.field(`${at}.id`)}
        label="Id"
        help="What aisolate.yaml's llm and the code's aisolate.llm(…) name. It cannot change once saved."
      >
        <input
          {...problems.control(`${at}.id`)}
          spellCheck={false}
          className={cx(fieldClass, "read-only:bg-desk")}
          readOnly={edit}
          value={row.id}
          onChange={(e) => set({ id: e.target.value })}
        />
      </Field>
      <Field {...problems.field(`${at}.provider`)} label="Provider">
        <select
          {...problems.control(`${at}.provider`)}
          className={fieldClass}
          value={row.provider}
          // A typed key is for the server it was typed for: another provider takes none.
          onChange={(e) => set({ provider: e.target.value, ...NO_KEYS })}
        >
          {providers.map((p) => (
            <option key={p} value={p}>
              {providerLabel(p)}
            </option>
          ))}
        </select>
      </Field>
      <Field
        {...problems.field(`${at}.url`)}
        label="URL"
        help={
          bedrock
            ? "The Bedrock runtime endpoint of one Region, for example https://bedrock-runtime.eu-central-1.amazonaws.com."
            : keyed
              ? "The server's base URL with its version path, for example https://api.openai.com/v1."
              : "The address of the model server, for example http://ollama:11434."
        }
      >
        <input
          {...problems.control(`${at}.url`)}
          spellCheck={false}
          className={fieldClass}
          value={row.url}
          onChange={(e) => set({ url: e.target.value })}
        />
      </Field>
      <Field
        {...problems.field(`${at}.model`)}
        label="Model"
        help={
          bedrock
            ? "A model id or an inference profile id as Bedrock names it, for example eu.amazon.nova-micro-v1:0."
            : "The model's name as the provider lists it, for example granite4.1:8b."
        }
      >
        <input
          {...problems.control(`${at}.model`)}
          {...(bedrock
            ? { "aria-describedby": `${model}-error ${model}-help ${model}-notice` }
            : {})}
          spellCheck={false}
          className={fieldClass}
          value={row.model}
          onChange={(e) => set({ model: e.target.value })}
        />
        {bedrock && (
          // Where Bedrock processes the requests: shown, not behind the info button, and read out as
          // the id changes.
          <p id={`${model}-notice`} aria-live="polite" className="text-xs text-ink-secondary">
            {notice}
          </p>
        )}
      </Field>
      {keyed && (
        <Field
          {...problems.field(`${at}.api_key`)}
          label="API key"
          optional
          help={
            keeps
              ? "Leave blank to keep it."
              : "Stored encrypted; an admin can see it from View. Leave blank for a server that needs none."
          }
        >
          <input
            {...problems.control(`${at}.api_key`)}
            // Not the user's own login: this one is the model server's.
            autoComplete="new-password"
            type="password"
            className={fieldClass}
            value={row.api_key ?? ""}
            onChange={(e) => set({ api_key: e.target.value })}
          />
        </Field>
      )}
      {bedrock && (
        <>
          <Field
            {...problems.field(`${at}.access_key_id`)}
            label="Access key ID"
            help={keeps ? "Leave both blank to keep them." : BEDROCK_HELP}
          >
            <input
              {...problems.control(`${at}.access_key_id`)}
              autoComplete="off"
              spellCheck={false}
              className={fieldClass}
              value={row.access_key_id ?? ""}
              onChange={(e) => set({ access_key_id: e.target.value })}
            />
          </Field>
          <Field
            {...problems.field(`${at}.secret_access_key`)}
            label="Secret access key"
            help={keeps ? "Leave both blank to keep them." : BEDROCK_HELP}
          >
            <input
              {...problems.control(`${at}.secret_access_key`)}
              autoComplete="new-password"
              type="password"
              className={fieldClass}
              value={row.secret_access_key ?? ""}
              onChange={(e) => set({ secret_access_key: e.target.value })}
            />
          </Field>
        </>
      )}
    </FormColumn>
  );
}
