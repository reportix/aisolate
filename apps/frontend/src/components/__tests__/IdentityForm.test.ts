import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { testConfig } from "@/lib/__tests__/config.fixture";
import { runtime } from "@/lib/env";
import type { Lending } from "@/lib/types";
import { IdentityForm, type Identity } from "../IdentityForm";
import type { LendingOption } from "../LendingFields";

// A static render keeps no handlers: the column's props hold the submit the form would run. The
// real column still renders, so every test here sees the form as it is.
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

const form = (
  initial: Identity,
  id: "new" | "fixed",
  url = { label: "Space URL", path: "/spaces/" },
  errors: string[] = [],
) =>
  renderToStaticMarkup(
    createElement(IdentityForm, {
      initial,
      id,
      url,
      label: "Save",
      errors,
      busy: false,
      onSubmit: () => undefined,
      onCancel: () => undefined,
    }),
  );

const GRANITE = {
  id: "granite",
  provider: "ollama",
  url: "http://ollama:11434",
  model: "granite4.1:8b",
};

const versionForm = (initial: Identity, nameReadOnly = false) =>
  renderToStaticMarkup(
    createElement(IdentityForm, {
      initial,
      versionName: true,
      nameReadOnly,
      llms: nameReadOnly ? undefined : [GRANITE],
      label: "Save",
      errors: [],
      busy: false,
      onSubmit: () => undefined,
      onCancel: () => undefined,
    }),
  );

const labels = (html: string) => [...html.matchAll(/<label[^>]*>([^<]+)/g)].map((m) => m[1].trim());
const values = (html: string) => [...html.matchAll(/<input[^>]*value="([^"]*)"/g)].map((m) => m[1]);

describe("IdentityForm of a space or an airlock", () => {
  it.each([
    ["Space", { label: "Space URL", path: "/spaces/" }],
    ["Airlock", { label: "Airlock URL", path: "/spaces/acme/airlocks/" }],
  ] as const)("given%s_whenCreated_thenNameThenOptionalDescription_noUrl", (_, url) => {
    // Arrange
    const initial = { id: "", name: "", description: "" };

    // Act
    const html = form(initial, "new", url);

    // Assert
    expect(labels(html)).toEqual(["Name", "Description"]);
    expect(html.match(/\(optional\)/g)).toHaveLength(1);
    expect(html).not.toContain(url.path);
  });

  it.each([
    ["Space", { label: "Space URL", path: "/spaces/" }],
    ["Airlock", { label: "Airlock URL", path: "/spaces/acme/airlocks/" }],
  ] as const)("given%s_whenEdited_thenNameThenReadOnlyUrlThenDescription", (_, url) => {
    // Arrange
    const initial = { id: "x", name: "X", description: "" };

    // Act
    const html = form(initial, "fixed", url);

    // Assert
    expect(labels(html)).toEqual(["Name", url.label, "Description"]);
    expect(html).toContain(url.path);
  });

  it.each([
    ["Space", "acme", "Acme Financial Group"],
    ["Airlock", "hr", "HR"],
  ])("given%s_whenEdited_thenTheNameAndTheReadOnlyIdShow", (_, entityId, name) => {
    // Arrange
    const initial = { id: entityId, name, description: "" };

    // Act
    const html = form(initial, "fixed");

    // Assert
    expect(values(html)).toEqual([name, entityId]);
    const idInput = html.match(new RegExp(`<input[^>]*value="${entityId}"[^>]*>`))?.[0] ?? "";
    expect(idInput.toLowerCase()).toContain("readonly");
  });
});

describe("IdentityForm of a space's people", () => {
  it("given_identity_form_with_builders_list_when_rendered_then_a_Builders_field", () => {
    // Arrange
    const initial = {
      id: "acme",
      name: "Acme",
      description: "",
      developers: ["jasmine@example.com"],
      builders: ["nora@example.com"],
      roles: ["staff"],
    };

    // Act
    const html = renderToStaticMarkup(
      createElement(IdentityForm, {
        initial,
        id: "fixed",
        url: { label: "Space URL", path: "/spaces/" },
        lists: ["developers", "builders", "roles"],
        label: "Save",
        errors: [],
        busy: false,
        onSubmit: () => undefined,
        onCancel: () => undefined,
      }),
    );

    // Assert: under Developers, with the builders the space lists
    expect(labels(html)).toEqual([
      "Name",
      "Space URL",
      "Description",
      "Developers",
      "Builders",
      "Roles",
    ]);
    expect(html).toContain(
      "The e-mails of who builds versions from the versions a developer opened; they see the Build page and nothing else.",
    );
    expect(html).toContain("nora@example.com");
  });

  it.each([
    ["Shown", ["developers", "builders", "roles"] as const, ["nora@example.com"]],
    // A form that does not show them must not send [], which takes every builder off the space.
    ["NotShown", ["developers", "roles"] as const, undefined],
  ])("givenTheBuildersList%s_whenSubmitted_thenTheSaveSendsThemOnlyThen", (_, lists, sent) => {
    // Arrange
    const onSubmit = vi.fn();
    renderToStaticMarkup(
      createElement(IdentityForm, {
        initial: {
          id: "acme",
          name: "Acme",
          description: "",
          developers: ["jasmine@example.com"],
          builders: ["nora@example.com"],
          roles: ["staff"],
        },
        id: "fixed",
        url: { label: "Space URL", path: "/spaces/" },
        lists: [...lists],
        label: "Save",
        errors: [],
        busy: false,
        onSubmit,
        onCancel: () => undefined,
      }),
    );

    // Act
    columns.at(-1)!.onSubmit();

    // Assert
    const identity = onSubmit.mock.calls[0][0] as Identity;
    expect(identity.developers).toEqual(["jasmine@example.com"]);
    expect(identity.builders).toEqual(sent);
    expect("builders" in identity).toBe(sent !== undefined);
  });
});

describe("IdentityForm of a version", () => {
  it("givenANewVersion_whenCreated_thenNameThenTheModelToPickThenOptionalDescription", () => {
    // Arrange
    const initial = { name: "", description: "" };

    // Act
    const html = versionForm(initial);

    // Assert
    expect(labels(html)).toEqual(["Name", "Model", "Description"]);
    expect(html).toContain("granite · granite4.1:8b");
    expect(html).toContain("names it in version");
  });

  it("givenAVersion_whenEdited_thenItsNameIsReadOnlyAndNoModelIsAsked", () => {
    // Arrange
    const initial = { name: "v1", description: "First version." };

    // Act
    const html = versionForm(initial, true);

    // Assert
    expect(labels(html)).toEqual(["Name", "Description"]);
    const nameInput = html.match(/<input[^>]*value="v1"[^>]*>/)?.[0] ?? "";
    expect(nameInput.toLowerCase()).toContain("readonly");
  });
});

describe("IdentityForm of an airlock's conversations", () => {
  const AIRLOCK_URL = { label: "Airlock URL", path: "/spaces/acme/airlocks/" };
  const airlockForm = (initial: Identity, errors: string[] = []) =>
    form(initial, "fixed", AIRLOCK_URL, errors);

  it("givenNoConversationsSetting_whenRendered_thenNoSuchFieldShows", () => {
    // Arrange
    const initial = { id: "acme", name: "Acme", description: "" };

    // Act
    const html = airlockForm(initial);

    // Assert
    expect(labels(html)).toEqual(["Name", "Airlock URL", "Description"]);
    expect(html).not.toContain("checkbox");
  });

  it("givenAnAirlockThatKeepsNone_whenRendered_thenTheBoxIsClearAndTheDaysDisabled", () => {
    // Arrange
    const initial = {
      id: "hr",
      name: "HR",
      description: "",
      conversations: { keep: false, retention_days: null },
    };

    // Act
    const html = airlockForm(initial);

    // Assert
    expect(labels(html)).toEqual([
      "Name",
      "Airlock URL",
      "Description",
      "Keep conversations",
      "Remove after idle days",
    ]);
    expect(html).toContain("the install&#x27;s default");
    expect(html).not.toMatch(/<input[^>]*type="checkbox"[^>]*checked/);
    expect(html).toMatch(/<input[^>]*type="text"[^>]*disabled/);
  });

  it("givenAnAirlockThatKeeps30Days_whenRendered_thenTheBoxIsCheckedAndTheDaysShow", () => {
    // Arrange
    const initial = {
      id: "hr",
      name: "HR",
      description: "",
      conversations: { keep: true, retention_days: 30 },
    };

    // Act
    const html = airlockForm(initial);

    // Assert
    expect(html).toMatch(/<input[^>]*type="checkbox"[^>]*checked/);
    expect(html).toMatch(/<input[^>]*type="text"[^>]*value="30"/);
    expect(html).not.toMatch(/<input[^>]*type="text"[^>]*disabled/);
  });

  it("givenTheBackendRefusesTheDays_whenRendered_thenTheProblemShowsUnderTheDaysField", () => {
    // Arrange
    const initial = {
      id: "hr",
      name: "HR",
      description: "",
      conversations: { keep: true, retention_days: 0 },
    };

    // Act
    const html = airlockForm(initial, ["conversations.retention_days: at least 1"]);

    // Assert
    const days = html.indexOf('id="field-conversations.retention_days"');
    expect(days).toBeGreaterThan(-1);
    expect(html.indexOf("at least 1", days)).toBeGreaterThan(days);
    expect(html).toContain("1 problem");
  });
});

describe("IdentityForm of an airlock's tool callers", () => {
  const render = (lists: ("roles" | "toolCallers")[], onSubmit = vi.fn()) => {
    const html = renderToStaticMarkup(
      createElement(IdentityForm, {
        initial: {
          id: "hr",
          name: "HR",
          description: "",
          roles: ["staff"],
          tool_callers: ["agents"],
        },
        id: "fixed",
        url: { label: "Airlock URL", path: "/spaces/acme/airlocks/" },
        lists,
        label: "Save",
        errors: [],
        busy: false,
        onSubmit,
        onCancel: () => undefined,
      }),
    );
    return { html, onSubmit };
  };

  it("givenTheToolCallersList_whenRendered_thenAToolCallersFieldWithItsHelpAndPlaceholder", () => {
    // Arrange / Act
    const { html } = render(["roles", "toolCallers"]);

    // Assert
    expect(labels(html)).toEqual(["Name", "Airlock URL", "Description", "Roles", "Tool callers"]);
    expect(html.replaceAll("&#x27;", "'")).toContain(
      "OAuth clients that may call this airlock's tools directly, by their exact client id. Rows leave AIsolate through them. None: the tools stay closed.",
    );
    expect(html).toContain('placeholder="a client id, then Enter"');
    expect(html).toContain("agents");
  });

  it.each([
    ["Shown", ["roles", "toolCallers"] as const, ["agents"]],
    // A form that does not show them must not send [], which closes the tools.
    ["NotShown", ["roles"] as const, undefined],
  ])("givenTheToolCallersList%s_whenSubmitted_thenTheSaveSendsThemOnlyThen", (_, lists, sent) => {
    // Arrange
    const { onSubmit } = render([...lists]);

    // Act
    columns.at(-1)!.onSubmit();

    // Assert
    const identity = onSubmit.mock.calls[0][0] as Identity;
    expect(identity.tool_callers).toEqual(sent);
    expect("tool_callers" in identity).toBe(sent !== undefined);
  });
});

describe("IdentityForm of an airlock's lending", () => {
  // The lending fields' help links the lending page in the install's source, one of its addresses.
  beforeEach(() => runtime.set(testConfig()));
  afterEach(() => runtime.set(undefined));

  const LENDING: Lending = {
    version: "v1",
    to: [
      { space: "finance", airlock: "workforce-cost", tools: ["read_contract_terms"] },
      { space: "ops", airlock: "planner", tools: ["read_contract_terms", "read_leave"] },
    ],
  };
  const OPTION: LendingOption = {
    versions: [{ version: "v1", tools: ["read_contract_terms", "read_leave"] }],
    moves: [],
  };
  const render = (
    lending: LendingOption | undefined,
    errors: string[] = [],
    stored: Lending | null = LENDING,
  ) => {
    const onSubmit = vi.fn();
    const html = renderToStaticMarkup(
      createElement(IdentityForm, {
        initial: { id: "hr", name: "HR", description: "", roles: ["staff"], lending: stored },
        id: "fixed",
        url: { label: "Airlock URL", path: "/spaces/acme/airlocks/" },
        lists: ["roles"],
        lending,
        label: "Save",
        errors,
        busy: false,
        onSubmit,
        onCancel: () => undefined,
      }),
    );
    return { html, onSubmit };
  };

  it.each([
    ["Shown", OPTION, LENDING],
    // A form without the fields must not send the key: the save spreads it over the airlock's own
    // block (airlockFormOf), and null would withdraw every entry.
    ["NotShown", undefined, undefined],
  ])("givenTheLendingOption%s_whenSubmitted_thenTheSaveSendsLendingOnlyThen", (_, option, sent) => {
    // Arrange
    const { onSubmit } = render(option);

    // Act
    columns.at(-1)!.onSubmit();

    // Assert
    const identity = onSubmit.mock.calls[0][0] as Identity;
    expect(identity.lending).toStrictEqual(sent);
    expect("lending" in identity).toBe(sent !== undefined);
  });

  it.each([
    "lending.version is required",
    "lending.version v9 is no version of this airlock",
    "lending.to[0].tools hr-contracts/read is a borrowed tool: no tool is lent onward",
    "lending.to[1].tools read_payroll is not a tool of version v2",
    "lending.to lists planner twice",
  ])("givenAServerErrorStartingWithLending_whenShown_thenUnderTheLendingFields: %s", (error) => {
    // Arrange: some hold no colon, others one late in the sentence: the text before the first
    // colon names no field

    // Act
    const { html } = render(OPTION, [error]);

    // Assert: whole, once, inside the lending's fieldset (each entry's nests in it), and counted
    // as its problem
    const fields = html.indexOf("<legend");
    expect(fields).toBeGreaterThan(-1);
    expect(html.split(error)).toHaveLength(2);
    expect(html.indexOf(error)).toBeGreaterThan(fields);
    expect(html.indexOf(error)).toBeLessThan(html.lastIndexOf("</fieldset>"));
    expect(html).toContain(">1 problem<");
  });

  it("givenAStoredLendingWithNoEntry_whenSubmittedUntouched_thenItGoesBackAsWritten", () => {
    // Arrange: a deploy may write one; only entries removed by hand make the save send null
    const stored: Lending = { version: "v1", to: [] };
    const { onSubmit } = render(OPTION, [], stored);

    // Act
    columns.at(-1)!.onSubmit();

    // Assert
    expect((onSubmit.mock.calls[0][0] as Identity).lending).toStrictEqual(stored);
  });

  it("givenAServerErrorOfAnotherField_whenShown_thenItStaysUnderItsOwnField", () => {
    // Arrange: the lending's prefix rule leaves every other field to the colon

    // Act
    const { html } = render(OPTION, ["name: is already taken"]);

    // Assert
    const name = html.indexOf('id="field-name-error"');
    expect(html.indexOf("is already taken")).toBeGreaterThan(name);
    expect(html.indexOf("is already taken")).toBeLessThan(html.indexOf("<legend"));
  });
});
