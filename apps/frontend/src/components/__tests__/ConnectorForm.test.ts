import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import { airlockOf, versionOf } from "@/lib/__tests__/airlock.fixture";
import type { AirlockVersion, Lending, ToolServer } from "@/lib/types";
import { emptyVersionForm } from "@/lib/version";
import { ConnectorEdit, ConnectorForm, type ConnectorDraft, ConnectorView } from "../ConnectorForm";

// A static render keeps no handlers: the column's props hold the submit the form would run.
const columns = vi.hoisted(() => [] as { onSubmit: () => void }[]);
vi.mock("../FormProblems", async (importOriginal) => {
  const real = await importOriginal<typeof import("../FormProblems")>();
  return {
    ...real,
    FormColumn: (props: Parameters<typeof real.FormColumn>[0]) => {
      columns.push(props);
      return real.FormColumn(props);
    },
  };
});

/** The airlock's tool servers: one with a client of its own, one with AIsolate's. */
const ARCHIVE: ToolServer = {
  id: "archive",
  url: "https://archive.internal.example/mcp",
  audience: "archive-api",
  client_id: "records",
  secret_ref: "acme-hr-ts-archive-k3x9pa",
};
const MINUTES: ToolServer = {
  id: "minutes",
  url: "http://minutes.records.svc:8080/mcp",
  audience: "minutes-api",
  client_id: null,
  secret_ref: "acme-hr-ts-minutes-p2m8qd",
};

const NEW: ConnectorDraft = { name: "", description: "", tool_server: "", tools: [] };

const form = (
  initial: ConnectorDraft,
  {
    toolServers = [ARCHIVE, MINUTES],
    errors = [] as string[],
    nameReadOnly = false,
    onSubmit = vi.fn(),
  } = {},
) =>
  renderToStaticMarkup(
    createElement(ConnectorForm, {
      initial,
      nameReadOnly,
      toolServers,
      label: "Save version",
      errors,
      busy: false,
      onSubmit,
      onCancel: () => undefined,
    }),
  ).replaceAll("&#x27;", "'");

const labels = (html: string) => [...html.matchAll(/<label[^>]*>([^<]+)/g)].map((m) => m[1].trim());
const options = (html: string) =>
  [...(html.match(/<select[^>]*>.*?<\/select>/)?.[0] ?? "").matchAll(/<option value="([^"]*)"/g)]
    .map((m) => m[1])
    .filter(Boolean);
/** The text under a field, where the kit's Field puts its errors. */
const under = (html: string, field: string) =>
  html
    .match(new RegExp(`id="field-${field.replace(/[[\].]/g, "\\$&")}-error"[^>]*>(.*?)</div>`))?.[1]
    ?.replace(/<[^>]+>/g, "") ?? null;

/** archive-v1 as its single version's answer reads: a connector of the archive's tools. */
const connectorOf = (over: Partial<AirlockVersion> = {}) =>
  versionOf({
    version: "archive-v1",
    endpoint: null,
    form: {
      ...emptyVersionForm(),
      version: "archive-v1",
      connector: { tool_server: "archive" },
      tools: ["search_minutes", "read_minute"],
    },
    cluster_status: { phase: "Ready", problems: [] },
    ...over,
  });

const view = (version: AirlockVersion, lending: Lending | null = null) =>
  renderToStaticMarkup(
    createElement(ConnectorView, {
      airlock: airlockOf({ tool_servers: [ARCHIVE, MINUTES], lending }),
      version,
    }),
  ).replaceAll("&#x27;", "'");

/** A Section's text, from its heading to its end, its tags taken out. */
const section = (html: string, title: string) =>
  (new RegExp(`>${title}</h2>(.*?)</section>`).exec(html)?.[1] ?? "")
    .replace(/<[^>]+>/g, " ")
    .replace(/\s+/g, " ")
    .trim();

describe("ConnectorForm", () => {
  it("given_a_new_connector_when_rendered_then_its_name_description_tool_server_and_tools", () => {
    // Arrange / Act
    const html = form(NEW);

    // Assert: the airlock's tool servers to choose from, none chosen for the person
    expect(labels(html)).toEqual(["Name", "Description", "Tool server", "Tools"]);
    expect(options(html)).toEqual(["archive", "minutes"]);
    expect(html).toMatch(/<option value="" disabled="" selected="">Choose a tool server<\/option>/);
    expect(html).toMatch(/<textarea[^>]*id="field-tools"/);
    expect(html).toContain(
      "The server's tools this version offers, one per line, by the names the server gives them. Only a tool the server marks read-only is ever offered.",
    );
  });

  it("given_an_airlock_without_tool_servers_when_shown_then_where_to_add_one", () => {
    // Arrange / Act
    const html = form(NEW, { toolServers: [] });

    // Assert
    expect(options(html)).toEqual([]);
    expect(html).toContain("This airlock has no tool server: add one on its Tool servers tab.");
    // The select is described by that sentence
    expect(html).toMatch(/<select[^>]*aria-describedby="[^"]*field-connector\.toolServer-none"/);
    expect(html).toMatch(/<p id="field-connector\.toolServer-none"/);
  });

  it("given_the_backends_refusals_when_shown_then_each_under_its_field", () => {
    // Arrange: the loader's words for the block, no colon after the field, and the API's for tools
    const errors = [
      "connector.toolServer gone is no tool server of this airlock",
      "tools: finance/read_budget is a borrowed tool: a connector borrows nothing",
    ];

    // Act
    const html = form({ ...NEW, name: "v1", tool_server: "gone", tools: ["x"] }, { errors });

    // Assert
    expect(under(html, "connector.toolServer")).toBe(
      "connector.toolServer gone is no tool server of this airlock",
    );
    expect(under(html, "tools")).toBe(
      "finance/read_budget is a borrowed tool: a connector borrows nothing",
    );
    expect(html).toContain(">2 problems<");
  });

  it("given_a_tool_server_the_airlock_no_longer_has_when_edited_then_it_stays_chosen_and_says_so", () => {
    // Arrange / Act: so the developer picks another on purpose
    const html = form(
      { ...NEW, name: "v1", tool_server: "gone", tools: ["x"] },
      { nameReadOnly: true },
    );

    // Assert
    expect(html).toMatch(
      /<option value="gone" selected="">gone \(not a tool server of this airlock\)<\/option>/,
    );
  });

  it("given_its_tools_one_per_line_when_submitted_then_the_draft_with_each", () => {
    // Arrange
    const onSubmit = vi.fn();
    const html = form(
      {
        name: "archive-v1",
        description: " Minutes ",
        tool_server: "archive",
        tools: ["search_minutes", "read_minute"],
      },
      { onSubmit },
    );

    // Act
    columns.at(-1)!.onSubmit();

    // Assert
    expect(html).toMatch(/<textarea[^>]*>search_minutes\nread_minute<\/textarea>/);
    expect(onSubmit).toHaveBeenCalledWith({
      name: "archive-v1",
      description: "Minutes",
      tool_server: "archive",
      tools: ["search_minutes", "read_minute"],
    });
  });
});

describe("ConnectorEdit", () => {
  it("given_a_connectors_edit_when_saved_then_the_versions_form_with_its_block_and_tools_and_the_rest_as_read", () => {
    // Arrange
    const connector = connectorOf({ description: "before" });
    const onSave = vi.fn();
    const html = renderToStaticMarkup(
      createElement(ConnectorEdit, {
        airlock: airlockOf({ tool_servers: [ARCHIVE, MINUTES] }),
        version: connector,
        errors: [],
        busy: false,
        onSave,
        onCancel: () => undefined,
      }),
    );

    // Act
    columns.at(-1)!.onSubmit();

    // Assert: its name fixed, its tool server chosen
    expect(html.match(/<input[^>]*value="archive-v1"[^>]*>/)?.[0].toLowerCase()).toContain(
      "readonly",
    );
    expect(html).toMatch(/<option value="archive" selected="">/);
    expect(onSave).toHaveBeenCalledWith({
      ...connector.form,
      description: "before",
      connector: { tool_server: "archive" },
      tools: ["search_minutes", "read_minute"],
    });
  });
});

describe("ConnectorView", () => {
  it("given_a_connector_when_viewed_then_its_tool_server_tools_and_state_and_no_endpoint", () => {
    // Arrange
    const connector = connectorOf({
      cluster_status: {
        phase: "Invalid",
        problems: ["AirlockVersion hr-archive-v1 spec.connector.toolServer: no host mapped"],
      },
    });

    // Act
    const html = view(connector);

    // Assert
    expect(section(html, "Tool server")).toBe(
      "The outside server whose tools it offers. Each request carries a token the identity provider exchanges for the person's. Id archive Address https://archive.internal.example/mcp Audience archive-api Client records",
    );
    expect(section(html, "Tools")).toBe(
      "What it offers, by the server's names. A tool the server does not list, or lists without its read-only mark, is not offered. search_minutes read_minute",
    );
    expect(section(html, "State")).toContain(
      "What the controller reports, and whether its airlock lends from it. Phase Invalid Problems AirlockVersion hr-archive-v1 spec.connector.toolServer: no host mapped",
    );
    expect(html).toContain(
      "A connector cannot be tried here: every request to its server carries a person, and this page holds an operator's sign-in. Lend a tool to an airlock of your own and ask there.",
    );
    // Never asked: nothing to copy, open or try
    expect(html).not.toMatch(/endpoint|base URL|Copy|Try it|Open for building|\/chat/i);
  });

  it("given_a_tool_server_with_aisolates_own_client_when_viewed_then_its_client_says_so", () => {
    // Arrange
    const connector = connectorOf({
      form: { ...connectorOf().form, connector: { tool_server: "minutes" } },
    });

    // Act
    const html = view(connector);

    // Assert
    expect(section(html, "Tool server")).toMatch(/Client AIsolate's own$/);
  });

  it("given_no_cluster_status_when_viewed_then_unknown", () => {
    // Arrange: the controller has not reported on its current spec, or there is no cluster
    const connector = connectorOf({ cluster_status: null });

    // Act
    const html = view(connector);

    // Assert
    expect(section(html, "State")).toBe(
      "What the controller reports, and whether its airlock lends from it. Phase unknown Lending Its airlock lends nothing",
    );
  });

  it.each<[string, Lending | null, string]>([
    ["no_lending", null, "Its airlock lends nothing"],
    ["a_lending_with_no_entry", { version: "archive-v1", to: [] }, "Its airlock lends nothing"],
    [
      "a_lending_from_it",
      {
        version: "archive-v1",
        to: [{ space: "finance", airlock: "planner", tools: ["read_minute"] }],
      },
      "Its airlock lends from this version",
    ],
    [
      "a_lending_from_another_version",
      {
        version: "archive-v2",
        to: [{ space: "finance", airlock: "planner", tools: ["read_minute"] }],
      },
      "Its airlock lends from version archive-v2",
    ],
  ])("given_the_airlocks_lending_when_viewed_then_whether_it_lends: %s", (_, lending, said) => {
    // Arrange
    const connector = connectorOf();

    // Act
    const html = view(connector, lending);

    // Assert
    expect(section(html, "State")).toMatch(new RegExp(`Lending ${said}$`));
  });
});
