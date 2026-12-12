import { EmptyRow, Table, Td, Th, Tr } from "@aisolate/ui";
import type { ComponentProps } from "react";
import type { ToolServer } from "@/lib/types";
import { RowActions, type Actions } from "./RowActions";
import type { SecretView } from "./SecretView";

/** What View opens with, but its Close. */
export type SecretViewProps = Omit<ComponentProps<typeof SecretView>, "onClose">;

/** A tool server without a client of its own: AIsolate's own client makes the exchange. */
const OWN_CLIENT = "AIsolate's own";

/** What View shows of a tool server: its four fields, and its Secret's one key, the secret. */
export const toolServerView = (row: ToolServer): SecretViewProps => ({
  title: "View tool server",
  fields: [
    { label: "Id", value: row.id },
    { label: "Address", value: row.url },
    { label: "Audience", value: row.audience },
    { label: "Client id", value: row.client_id || OWN_CLIENT },
  ],
  secretRef: row.secret_ref || null,
  keys: [{ name: "clientSecret", label: "Client secret" }],
});

type Props<R> = {
  rows: R[];
  /** View on each row; its `edit` where the page edits them. */
  actions: Actions;
};

/** An airlock's tool servers by id; a row's secret never shows, only whether a Secret keeps it. */
export function ToolServerTable<R extends ToolServer>({ rows, actions }: Props<R>) {
  return (
    <Table>
      <thead>
        <tr>
          <Th>Id</Th>
          <Th>Address</Th>
          <Th>Audience</Th>
          <Th>Client</Th>
          {/* The API never returns the secret; it names the Secret that holds it. */}
          <Th>Secret</Th>
          <Th className="text-right">Actions</Th>
        </tr>
      </thead>
      <tbody>
        {rows.length === 0 && <EmptyRow cols={6}>There are no tool servers yet.</EmptyRow>}
        {rows.map((t) => (
          <Tr key={t.id}>
            <Td>{t.id}</Td>
            <Td>{t.url}</Td>
            <Td>{t.audience}</Td>
            <Td>{t.client_id || OWN_CLIENT}</Td>
            <Td>
              {t.secret_ref ? "Kept as a Secret" : <span className="text-ink-tertiary">none</span>}
            </Td>
            <Td className="text-right">
              <RowActions actions={actions} what={{ noun: "tool server", id: t.id }} />
            </Td>
          </Tr>
        ))}
      </tbody>
    </Table>
  );
}
