import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { ToolServer, ToolServerInput } from "@/lib/types";
import { ToolServerTable, toolServerView } from "../ToolServerTable";

/** A tool server whose own client's secret is kept. */
const ARCHIVE: ToolServer = {
  id: "archive",
  url: "https://archive.internal.example/mcp",
  audience: "archive-api",
  client_id: "aisolate-archive",
  secret_ref: "acme-hr-ts-archive-k3x9pa",
};

/** One exchanged by AIsolate's own client, whose secret is not stored yet. */
const MINUTES: ToolServer = {
  id: "minutes",
  url: "http://minutes.records.svc:8080/mcp",
  audience: "minutes-api",
  client_id: null,
  secret_ref: "",
};

// A stand-in, never a secret of any identity provider.
const TYPED = "typed-once-stand-in";

const actions = {
  onView: () => undefined,
  edit: { onEdit: () => undefined, busy: false, onRemove: () => undefined },
};

const table = (rows: ToolServerInput[]) =>
  renderToStaticMarkup(createElement(ToolServerTable, { rows, actions })).replaceAll("&#x27;", "'");

/** The text of each cell of each body row, without the actions' menu. */
const cells = (html: string) =>
  [...html.matchAll(/<tr[^>]*>(.*?)<\/tr>/g)]
    .slice(1)
    .map((r) =>
      [...r[1].matchAll(/<td[^>]*>(.*?)<\/td>/g)].map((c) => c[1].replace(/<[^>]+>/g, "")),
    );

describe("ToolServerTable", () => {
  it("given_rows_when_shown_then_no_secret_and_the_kept_word", () => {
    // Arrange: a row still holding what was typed, as a form's rows can
    const rows = [{ ...ARCHIVE, client_secret: TYPED }, MINUTES];

    // Act
    const html = table(rows);

    // Assert: the secret and the Secret's name stay out; the Client says whose, the Secret whether
    expect(html).not.toContain(TYPED);
    expect(html).not.toContain(ARCHIVE.secret_ref);
    expect([...html.matchAll(/<th[^>]*>([^<]+)<\/th>/g)].map((m) => m[1])).toEqual([
      "Id",
      "Address",
      "Audience",
      "Client",
      "Secret",
      "Actions",
    ]);
    expect(cells(html).map((r) => r.slice(0, 5))).toEqual([
      ["archive", ARCHIVE.url, "archive-api", "aisolate-archive", "Kept as a Secret"],
      ["minutes", MINUTES.url, "minutes-api", "AIsolate's own", "none"],
    ]);
    expect(html.match(/aria-label="Actions for tool server/g)).toHaveLength(2);
  });

  it("given_none_when_shown_then_the_quiet_row", () => {
    // Arrange / Act
    const html = table([]);

    // Assert
    expect(html).toContain("There are no tool servers yet.");
  });

  it.each<[string, ToolServer, string, string | null]>([
    ["its_own_client", ARCHIVE, "aisolate-archive", ARCHIVE.secret_ref],
    ["aisolates_own_client", MINUTES, "AIsolate's own", null],
  ])(
    "given_a_tool_server_with_%s_when_viewed_then_its_four_fields_and_the_client_secret",
    (_, row, client, ref) => {
      // Arrange / Act
      const view = toolServerView(row);

      // Assert: the reveal answers the Secret's one key, clientSecret
      expect(view).toEqual({
        title: "View tool server",
        fields: [
          { label: "Id", value: row.id },
          { label: "Address", value: row.url },
          { label: "Audience", value: row.audience },
          { label: "Client id", value: client },
        ],
        secretRef: ref,
        keys: [{ name: "clientSecret", label: "Client secret" }],
      });
    },
  );
});
