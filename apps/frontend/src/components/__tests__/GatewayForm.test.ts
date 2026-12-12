import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { airlockOf, spaceOf, versionOf } from "@/lib/__tests__/airlock.fixture";
import { testConfig } from "@/lib/__tests__/config.fixture";
import { runtime } from "@/lib/env";
import type { Entry } from "@/lib/resolve";
import type { Llm } from "@/lib/types";
import { emptyVersionForm } from "@/lib/version";
import {
  GatewayEdit,
  GatewayForm,
  type GatewayDraft,
  GatewayView,
  KindChoice,
} from "../GatewayForm";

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

const llm = (id: string, provider: string, model: string): Llm => ({
  id,
  provider,
  url: "http://models.test",
  model,
});

/** What the airlock sees, nearest first: one of its own, one of its space's, one of AIsolate's. */
const CATALOG: Entry<Llm>[] = [
  { ...llm("qwen", "ollama", "qwen3.6:27b"), from: "airlock", replaces: null },
  { ...llm("granite", "ollama", "granite4.1:8b"), from: "space", replaces: null },
  { ...llm("claude", "bedrock", "eu.anthropic.claude"), from: "global", replaces: null },
];

const NEW: GatewayDraft = { name: "", description: "", models: [], on_behalf_of: [] };

const form = (
  initial: GatewayDraft,
  { errors = [] as string[], nameReadOnly = false, onSubmit = vi.fn() } = {},
) =>
  renderToStaticMarkup(
    createElement(GatewayForm, {
      initial,
      nameReadOnly,
      catalog: CATALOG,
      label: "Save version",
      errors,
      busy: false,
      onSubmit,
      onCancel: () => undefined,
    }),
  ).replaceAll("&#x27;", "'");

const labels = (html: string) => [...html.matchAll(/<label[^>]*>([^<]+)/g)].map((m) => m[1].trim());
const checkbox = (html: string, id: string) =>
  html.match(new RegExp(`<input[^>]*type="checkbox"[^>]*value="${id}"[^>]*>`))?.[0] ?? "";

describe("KindChoice", () => {
  it.each(["chat", "gateway", "connector"] as const)(
    "given_the_kind_%s_when_rendered_then_every_kind_offered_and_it_picked",
    (kind) => {
      // Arrange / Act
      const html = renderToStaticMarkup(
        createElement(KindChoice, { value: kind, onChange: vi.fn() }),
      );

      // Assert
      expect(html).toContain(">Chat version<");
      expect(html).toContain(">Gateway<");
      expect(html).toContain(">Connector<");
      const radio = html.match(
        new RegExp(`<input[^>]*type="radio"[^>]*value="${kind}"[^>]*>`),
      )?.[0];
      expect(radio).toContain("checked");
      expect(html.match(/checked=""/g)).toHaveLength(1);
    },
  );

  it("given_the_kind_choice_when_rendered_then_three_kinds_the_third_a_connector_with_its_line", () => {
    // Arrange / Act
    const html = renderToStaticMarkup(
      createElement(KindChoice, { value: "chat", onChange: vi.fn() }),
    ).replaceAll("&#x27;", "'");

    // Assert
    const kinds = [...html.matchAll(/<input[^>]*type="radio"[^>]*value="([^"]+)"/g)].map(
      (m) => m[1],
    );
    expect(kinds).toEqual(["chat", "gateway", "connector"]);
    expect(html).toMatch(
      /value="connector"[^>]*>[\s\S]*?>Connector<[\s\S]*?>Offers the tools of one of this airlock's tool servers, for other airlocks to borrow\. It runs no model and no code, and is never asked\.</,
    );
  });
});

describe("GatewayForm", () => {
  it("givenANewGateway_whenRendered_thenItsNameDescriptionModelsAndClients", () => {
    // Arrange / Act
    const html = form(NEW);

    // Assert
    expect(labels(html)).toEqual([
      "Name",
      "Description",
      "Models",
      "Clients that may name the person",
    ]);
    expect(html).toMatch(/<textarea[^>]*id="field-gateway.on_behalf_of"/);
  });

  it("givenTheCatalogue_whenRendered_thenEachModelACheckboxWithItsProvider", () => {
    // Arrange / Act
    const html = form({ ...NEW, models: ["granite"] });

    // Assert
    for (const [id, provider] of [
      ["qwen", "ollama"],
      ["granite", "ollama"],
      ["claude", "bedrock"],
    ]) {
      expect(checkbox(html, id)).not.toBe("");
      expect(html).toMatch(new RegExp(`value="${id}"[\\s\\S]*?${provider}`));
    }
    expect(checkbox(html, "granite")).toContain("checked");
    expect(checkbox(html, "qwen")).not.toContain("checked");
  });

  it("givenAModelTheGatewayListsAndTheCatalogueNoLongerHas_whenEdited_thenItStaysCheckedAndSaysSo", () => {
    // Arrange / Act: so the developer can take it off
    const html = form({ ...NEW, name: "v1", models: ["gone"] }, { nameReadOnly: true });

    // Assert
    expect(checkbox(html, "gone")).toContain("checked");
    expect(html).toContain("not in this airlock's catalogue");
  });

  it("givenTheBackendsRefusals_whenRendered_thenEachUnderItsField", () => {
    // Arrange
    const errors = [
      "gateway.models: no model named gone in this airlock's space or globally",
      "gateway.on_behalf_of: * is no client id",
    ];

    // Act
    const html = form({ ...NEW, models: ["gone"] }, { errors });

    // Assert
    expect(html).toMatch(
      /id="field-gateway.models-error"[^>]*>[\s\S]*?no model named gone in this airlock's space or globally/,
    );
    expect(html).toMatch(/id="field-gateway.on_behalf_of-error"[^>]*>[\s\S]*?\* is no client id/);
  });

  it("givenAGatewaysModelsAndClients_whenSubmitted_thenTheFormSendsThemOneClientPerLine", () => {
    // Arrange
    const onSubmit = vi.fn();
    const html = form(
      { name: "v1", description: "", models: ["qwen"], on_behalf_of: ["reporting", "billing"] },
      { nameReadOnly: true, onSubmit },
    );

    // Act
    columns.at(-1)!.onSubmit();

    // Assert
    expect(html).toMatch(/<textarea[^>]*>reporting\nbilling<\/textarea>/);
    expect(html.match(/<input[^>]*value="v1"[^>]*>/)?.[0].toLowerCase()).toContain("readonly");
    expect(onSubmit).toHaveBeenCalledWith({
      name: "v1",
      description: "",
      models: ["qwen"],
      on_behalf_of: ["reporting", "billing"],
    });
  });
});

describe("GatewayEdit, a gateway's details form", () => {
  const gateway = versionOf({
    description: "before",
    form: {
      ...emptyVersionForm(),
      version: "v1",
      description: "before",
      gateway: { models: ["qwen"], on_behalf_of: ["reporting"] },
    },
  });
  const edit = (onSave = vi.fn()) =>
    renderToStaticMarkup(
      createElement(GatewayEdit, {
        space: spaceOf({ llms: [llm("granite", "ollama", "granite4.1:8b")] }),
        airlock: airlockOf({ llms: [llm("qwen", "ollama", "qwen3.6:27b")] }),
        version: gateway,
        globalLlms: [llm("claude", "bedrock", "eu.anthropic.claude")],
        errors: [],
        busy: false,
        onSave,
        onCancel: () => undefined,
      }),
    );

  it("givenAGateway_whenEdited_thenItsModelsAmongEveryOneItSeesAndItsClients", () => {
    // Arrange / Act
    const html = edit();

    // Assert
    expect(checkbox(html, "qwen")).toContain("checked");
    expect(checkbox(html, "granite")).not.toContain("checked");
    expect(checkbox(html, "claude")).not.toContain("checked");
    expect(html).toMatch(/<textarea[^>]*>reporting<\/textarea>/);
    expect(html.match(/<input[^>]*value="v1"[^>]*>/)?.[0].toLowerCase()).toContain("readonly");
  });

  it("givenAGatewaysEdit_whenSaved_thenTheVersionsFormWithItsModelsAndClientsAndTheRestAsRead", () => {
    // Arrange
    const onSave = vi.fn();
    edit(onSave);

    // Act
    columns.at(-1)!.onSubmit();

    // Assert
    expect(onSave).toHaveBeenCalledWith({
      ...gateway.form,
      gateway: { models: ["qwen"], on_behalf_of: ["reporting"] },
    });
  });
});

describe("GatewayView", () => {
  beforeEach(() => runtime.set(testConfig({ backendUrl: "http://aisolate.local" })));
  afterEach(() => runtime.set(undefined));

  const BASE_URL = "http://aisolate.local/v1/spaces/acme/airlocks/hr/versions/v1/openai/v1";
  const gateway = versionOf({
    endpoint: BASE_URL,
    form: {
      ...emptyVersionForm(),
      version: "v1",
      gateway: { models: ["qwen", "granite", "gone"], on_behalf_of: ["reporting"] },
    },
    gateway_models: [
      { ...llm("qwen", "ollama", "qwen3.6:27b"), from: "airlock" },
      { ...llm("granite", "ollama", "granite4.1:8b"), from: "global" },
      { id: "gone", provider: null, url: null, model: null, from: null },
    ],
  });

  const view = () =>
    renderToStaticMarkup(
      createElement(GatewayView, {
        space: spaceOf(),
        airlock: airlockOf(),
        version: gateway,
      }),
    ).replaceAll("&#x27;", "'");

  it("givenAGateway_whenShown_thenItsOpenAiBaseUrlWithACopyButton", () => {
    // Arrange / Act
    const html = view();

    // Assert
    expect(html).toContain(">OpenAI base URL</h2>");
    expect(html).toContain(`>${BASE_URL}<`);
    expect(html).toContain(`title="${BASE_URL}"`);
  });

  it("givenAGateway_whenShown_thenEachModelWithItsProviderAndLevel", () => {
    // Arrange / Act
    const html = view();

    // Assert
    expect(html).toMatch(/>qwen<[\s\S]*?>ollama<[\s\S]*?qwen3\.6:27b[\s\S]*?Inherited from HR/);
    expect(html).toMatch(/>granite<[\s\S]*?>ollama<[\s\S]*?Inherited from the platform/);
    expect(html).toContain("no model named gone in this airlock's space or globally");
  });

  it("givenAGateway_whenShown_thenTheClientsThatMayNameThePerson", () => {
    // Arrange / Act
    const html = view();

    // Assert
    expect(html).toContain(">Clients that may name the person</h2>");
    expect(html).toContain(">reporting<");
  });
});
