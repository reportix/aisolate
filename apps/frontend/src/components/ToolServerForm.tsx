"use client";

import { Field, cx, fieldClass } from "@aisolate/ui";
import { useState } from "react";
import type { ToolServerInput } from "@/lib/types";
import { validateToolServers } from "@/lib/validate";
import { FormColumn, useProblems, type Labels, type RowFormProps } from "./FormProblems";

/** What the form holds: the row as typed, and whether a save of it is out. */
export type Held = { row: ToolServerInput; saving: boolean };

/**
 * The form's hold at a render with `busy`: once a save comes back, refused (a saved one leaves the
 * form), the typed secret is dropped, so none outlives its request; the rest stays to correct. The
 * same hold while nothing changed, so the form sets no state.
 */
export function settled(held: Held, busy: boolean): Held {
  if (held.saving === busy) return held;
  return { row: busy ? held.row : { ...held.row, client_secret: "" }, saving: busy };
}

const clientOf = (row: ToolServerInput) => row.client_id?.trim() ?? "";

/**
 * Whether a blank secret keeps the stored one: it is the secret of the client `client_id` names at
 * the identity provider and goes nowhere else, so a new address or audience keeps it, another
 * client (AIsolate's own included) asks for it again.
 */
export const keepsSecret = (row: ToolServerInput, stored: ToolServerInput) =>
  Boolean(row.secret_ref) && clientOf(row) === clientOf(stored);

/**
 * One outside tool server of an airlock: the id its connectors name, its address, the audience of
 * its tokens, the client of the exchange and that client's secret, typed once and never shown.
 */
export function ToolServerForm({
  rows,
  index,
  edit,
  label,
  errors,
  busy,
  onSubmit,
  onCancel,
}: RowFormProps<ToolServerInput>) {
  const [held, setHeld] = useState<Held>({ row: rows[index], saving: busy });
  const now = settled(held, busy);
  // What makes a refused save drop the typed secret: the settled hold is stored during this render,
  // so the secret is gone from the form's state itself, not only from what this render shows. The
  // test of `settled` it backs: ToolServerForm.test.ts'
  // given_a_refused_save_when_it_comes_back_then_the_typed_secret_is_gone.
  if (now !== held) setHeld(now);
  const { row } = now;
  const set = (patch: Partial<ToolServerInput>) => setHeld({ ...now, row: { ...row, ...patch } });

  // The loader's words for the fields (`toolServers[0].audience is required`, no colon after the
  // field: blocks), the API's for the secret (`tool_servers[0].client_secret: required`).
  const fields = `toolServers[${index}]`;
  const secret = `tool_servers[${index}].client_secret`;
  const labels: Labels = {
    [`${fields}.id`]: "Id",
    [`${fields}.url`]: "Address",
    [`${fields}.audience`]: "Audience",
    [`${fields}.clientId`]: "Client id",
    [secret]: "Client secret",
  };
  const blocks = ["id", "url", "audience", "clientId"].map((f) => `${fields}.${f}`);
  const all = rows.map((r, i) => (i === index ? row : r));
  // The other rows were valid when saved; only this one's problems have a field to show them in.
  const found = validateToolServers(all).filter(
    (e) => e.startsWith(`${fields}.`) || e.startsWith(`${secret}:`),
  );
  const problems = useProblems(labels, found, errors, blocks);
  const keeps = keepsSecret(row, rows[index]);

  return (
    <FormColumn
      problems={problems}
      onSubmit={() => onSubmit(all)}
      busy={busy}
      label={label}
      onCancel={onCancel}
    >
      <Field {...problems.field(`${fields}.id`)} label="Id" help="The name a connector gives it.">
        <input
          {...problems.control(`${fields}.id`)}
          spellCheck={false}
          className={cx(fieldClass, "read-only:bg-desk")}
          readOnly={edit}
          value={row.id}
          onChange={(e) => set({ id: e.target.value })}
        />
      </Field>
      <Field
        {...problems.field(`${fields}.url`)}
        label="Address"
        help="https, or http for a service inside the cluster: a host that ends in .svc or .cluster.local."
      >
        <input
          {...problems.control(`${fields}.url`)}
          spellCheck={false}
          className={fieldClass}
          value={row.url}
          onChange={(e) => set({ url: e.target.value })}
        />
      </Field>
      <Field
        {...problems.field(`${fields}.audience`)}
        label="Audience"
        help="The audience the server's tokens name."
      >
        <input
          {...problems.control(`${fields}.audience`)}
          spellCheck={false}
          className={fieldClass}
          value={row.audience}
          onChange={(e) => set({ audience: e.target.value })}
        />
      </Field>
      <Field
        {...problems.field(`${fields}.clientId`)}
        label="Client id"
        optional
        help="The identity provider's client that exchanges the person's token. Leave it blank for AIsolate's own."
      >
        <input
          {...problems.control(`${fields}.clientId`)}
          spellCheck={false}
          className={fieldClass}
          value={row.client_id ?? ""}
          onChange={(e) => set({ client_id: e.target.value })}
        />
      </Field>
      <Field
        {...problems.field(secret)}
        label="Client secret"
        optional={keeps}
        help={
          keeps
            ? "Leave blank to keep it."
            : "That client's secret at the identity provider. Stored encrypted; an admin can see it from View."
        }
      >
        <input
          {...problems.control(secret)}
          // Not the user's own login: this one is the identity provider's client's.
          autoComplete="new-password"
          type="password"
          className={fieldClass}
          value={row.client_secret ?? ""}
          onChange={(e) => set({ client_secret: e.target.value })}
        />
      </Field>
    </FormColumn>
  );
}
