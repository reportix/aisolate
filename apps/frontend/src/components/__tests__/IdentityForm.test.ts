import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { IdentityForm, type Identity } from "../IdentityForm";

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
