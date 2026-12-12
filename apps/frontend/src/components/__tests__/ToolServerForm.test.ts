import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { ToolServerInput } from "@/lib/types";
import { ToolServerForm, keepsSecret, settled } from "../ToolServerForm";

/** A new row: nothing stored yet. */
const NEW: ToolServerInput = {
  id: "archive",
  url: "https://archive.internal.example/mcp",
  audience: "archive-api",
  client_id: null,
  secret_ref: "",
};

// A stand-in, never a secret of any identity provider.
const TYPED = "typed-once-stand-in";

const form = (row: ToolServerInput, errors: string[] = [], edit = false) =>
  renderToStaticMarkup(
    createElement(ToolServerForm, {
      rows: [row],
      index: 0,
      edit,
      label: edit ? "Save tool server" : "Add tool server",
      errors,
      busy: false,
      onSubmit: () => undefined,
      onCancel: () => undefined,
    }),
  ).replaceAll("&#x27;", "'");

/** The text under a field, where the kit's Field puts its errors. */
const under = (html: string, field: string) =>
  html
    .match(new RegExp(`id="field-${field.replace(/[[\].]/g, "\\$&")}-error"[^>]*>(.*?)</div>`))?.[1]
    ?.replace(/<[^>]+>/g, "") ?? null;

const labels = (html: string) => [...html.matchAll(/<label[^>]*>([^<]+)/g)].map((m) => m[1].trim());

describe("ToolServerForm", () => {
  it("given_a_refused_save_when_it_comes_back_then_the_typed_secret_is_gone", () => {
    // Arrange: a secret typed into a new row, and the save that sends it
    const typed = { row: { ...NEW, client_secret: TYPED }, saving: false };
    const out = settled(typed, true);

    // Act: the save comes back refused; a saved one would have left the page
    const back = settled(out, false);

    // Assert: it went with the save; back, only the rest stays to correct
    expect(out.row.client_secret).toBe(TYPED);
    expect(back.row).toStrictEqual({ ...NEW, client_secret: "" });
  });

  it("given_no_save_when_rendered_again_then_the_form_holds_what_it_held", () => {
    // Arrange: a secret typed, nothing sent
    const typed = { row: { ...NEW, client_secret: TYPED }, saving: false };

    // Act
    const same = settled(typed, false);

    // Assert: the same hold, so the form sets no state
    expect(same).toBe(typed);
  });

  it("given_a_backend_sentence_when_shown_then_under_its_field", () => {
    // Arrange: the loader's words for a field, no colon after it, and the API's for the secret
    const errors = [
      "toolServers[0].audience is required",
      "tool_servers[0].client_secret: required",
    ];

    // Act
    const html = form({ ...NEW, audience: "" }, errors);

    // Assert
    expect(under(html, "toolServers[0].audience")).toBe("toolServers[0].audience is required");
    expect(under(html, "tool_servers[0].client_secret")).toBe("required");
    expect(html).toContain(">2 problems<");
  });

  it("given_a_new_row_when_rendered_then_its_fields_and_the_secret_asked_for", () => {
    // Arrange / Act
    const html = form(NEW);

    // Assert: a password field the browser fills with nothing of the user's own
    expect(labels(html)).toEqual(["Id", "Address", "Audience", "Client id", "Client secret"]);
    const secret = html.match(/<input[^>]*type="password"[^>]*>/)?.[0] ?? "";
    expect(secret).toContain('autoComplete="new-password"');
    expect(secret).toContain('value=""');
    expect(html).toContain(
      "That client's secret at the identity provider. Stored encrypted; an admin can see it from View.",
    );
  });

  it.each<[string, Partial<ToolServerInput>, boolean]>([
    ["the_same_client", { client_id: " aisolate " }, true],
    [
      "a_new_address_and_audience",
      { url: "https://minutes.internal.example/mcp", audience: "x" },
      true,
    ],
    ["another_client", { client_id: "records" }, false],
    ["aisolates_own_client", { client_id: "  " }, false],
    ["no_secret_ref", { secret_ref: "" }, false],
  ])(
    "given_a_row_with_%s_when_edited_then_a_blank_secret_keeps_the_stored_one_%s",
    (_, edit, keeps) => {
      // Arrange: the row as stored, its Secret kept for its client; the secret is that client's
      // at the identity provider, and goes nowhere else
      const stored = { ...NEW, client_id: "aisolate", secret_ref: "acme-hr-ts-archive-k3x9pa" };

      // Act
      const kept = keepsSecret({ ...stored, ...edit }, stored);

      // Assert
      expect(kept).toBe(keeps);
    },
  );

  it("given_a_stored_row_when_edited_then_its_id_fixed_and_the_secret_left_blank_to_keep", () => {
    // Arrange
    const stored = { ...NEW, client_id: "aisolate", secret_ref: "acme-hr-ts-archive-k3x9pa" };

    // Act
    const html = form(stored, [], true);

    // Assert
    expect(html.match(/<input[^>]*value="archive"[^>]*>/)?.[0].toLowerCase()).toContain("readonly");
    expect(html).toMatch(/Client secret<span[^>]*> \(optional\)/);
    expect(html).toContain("Leave blank to keep it.");
    expect(html).not.toContain("acme-hr-ts-archive-k3x9pa");
  });
});
