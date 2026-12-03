import type { User } from "oidc-client-ts";
import { createElement, type ComponentProps } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { LlmInput } from "@/lib/types";
import { LlmForm, keepsStoredKeys } from "../LlmForm";
import { LlmTable, llmView } from "../LlmTable";
import { SessionProvider } from "../Session";

const OLLAMA: LlmInput = {
  id: "granite",
  provider: "ollama",
  url: "http://ollama:11434",
  model: "granite4.1:8b",
  secret_ref: "",
};

const OPENAI: LlmInput = {
  id: "gpt",
  provider: "openai",
  url: "https://api.openai.com/v1",
  model: "gpt-4o-mini",
  secret_ref: "",
};

const BEDROCK: LlmInput = {
  id: "claude",
  provider: "bedrock",
  url: "https://bedrock-runtime.eu-central-1.amazonaws.com",
  model: "eu.anthropic.claude-haiku-5-5",
  secret_ref: "",
};

const admin = {
  profile: { name: "Jane Doe", realm_access: { roles: ["aisolate-admin"] } },
} as unknown as User;

// Rendered in an admin's session: an edit of a stored key shows no reveal of its own.
const form = (row: LlmInput) =>
  renderToStaticMarkup(
    createElement(
      SessionProvider,
      // createElement passes the children; the prop type wants them in the object.
      { user: admin } as ComponentProps<typeof SessionProvider>,
      createElement(LlmForm, {
        rows: [row],
        index: 0,
        edit: true,
        label: "Save model",
        errors: [],
        busy: false,
        onSubmit: () => undefined,
        onCancel: () => undefined,
      }),
    ),
  );

/**
 * The markup split in two: each help tooltip, shown only once its info button is used, and the rest,
 * what shows without it.
 */
const tooltips = (html: string) => {
  const cut: string[] = [];
  let rest = html;
  for (let start; (start = rest.search(/<span[^>]*role="tooltip"/)) >= 0;) {
    const tag = /<(\/?)span\b[^>]*>/g;
    tag.lastIndex = start;
    let depth = 0;
    let end = rest.length;
    for (let m; (m = tag.exec(rest));) {
      depth += m[1] ? -1 : 1;
      if (depth === 0) {
        end = tag.lastIndex;
        break;
      }
    }
    cut.push(rest.slice(start, end));
    rest = rest.slice(0, start) + rest.slice(end);
  }
  return { cut, rest };
};

const labels = (html: string) => [...html.matchAll(/<label[^>]*>([^<]+)/g)].map((m) => m[1].trim());
const options = (html: string) =>
  [...html.matchAll(/<option[^>]*value="([^"]*)"[^>]*>([^<]+)/g)].map((m) => [m[1], m[2]]);

describe("LlmForm", () => {
  it("givenAStoredKeyOnEdit_whenRenderedForAnAdmin_thenNoRevealTheListsViewOwnsIt", () => {
    // Arrange
    const row = { ...OPENAI, secret_ref: "aisolate-llm-gpt-abc123" };

    // Act
    const html = form(row);

    // Assert
    expect(html).not.toContain("Stored encrypted");
    expect(html).not.toMatch(/<button[^>]*>.*Show<\/button>/);
  });

  it.each([
    ["Ollama", OLLAMA, ["Id", "Provider", "URL", "Model"]],
    ["OpenAiCompatible", OPENAI, ["Id", "Provider", "URL", "Model", "API key"]],
  ])("given%s_whenShown_thenAnApiKeyFieldOnlyForAnOpenAiCompatibleModel", (_, row, expected) => {
    // Arrange
    const shown = { ...row };

    // Act
    const html = form(shown);

    // Assert
    expect(labels(html)).toEqual(expected);
  });

  it("givenAnyModel_whenShown_thenTheProvidersByTheirWordsWithTheirIdsAsValues", () => {
    // Arrange
    const shown = { ...OLLAMA };

    // Act
    const html = form(shown);

    // Assert
    expect(options(html)).toEqual([
      ["ollama", "Ollama"],
      ["openai", "OpenAI-compatible"],
      ["bedrock", "Amazon Bedrock"],
    ]);
  });

  it.each([
    ["NoStoredKeys", "", "Stored encrypted; an admin can see them from View."],
    ["StoredKeys", "aisolate-llm-claude-a1b2c3", "Leave both blank to keep them."],
  ])("given%s_whenAModelIsBedrock_thenTwoKeyFieldsAndNoApiKey", (_, secretRef, help) => {
    // Arrange
    const shown = { ...BEDROCK, secret_ref: secretRef };

    // Act
    const html = form(shown);

    // Assert
    expect(labels(html)).toEqual([
      "Id",
      "Provider",
      "URL",
      "Model",
      "Access key ID",
      "Secret access key",
    ]);
    expect(html).not.toContain("API key");
    expect(html).toContain(help);
    expect(html).toMatch(/<input[^>]*autoComplete="off"[^>]*>/i);
    expect(html).toMatch(/<input[^>]*autoComplete="new-password"[^>]*type="password"/i);
    expect(html).toContain(
      "The Bedrock runtime endpoint of one Region, for example https://bedrock-runtime.eu-central-1.amazonaws.com.",
    );
  });

  it("givenABedrockModelId_whenShown_thenItsResidencyNoticeUnderTheFieldNotInItsHelp", () => {
    // Arrange
    const shown = { ...BEDROCK, model: "amazon.nova-micro-v1:0" };
    const notice =
      "amazon.nova-micro-v1:0 is a model id: requests are processed in the Region of its URL, eu-central-1.";

    // Act
    const { cut, rest } = tooltips(form(shown));

    // Assert: the notice shows, and is read out as it changes; the help keeps the generic sentence
    expect(cut.join()).not.toContain(notice);
    expect(cut.join()).toContain(
      "A model id or an inference profile id as Bedrock names it, for example eu.amazon.nova-micro-v1:0.",
    );
    expect(rest).toMatch(
      new RegExp(`<p[^>]*aria-live="polite"[^>]*>${notice.replace(/[.:]/g, "\\$&")}</p>`),
    );
  });

  it("givenNoModelYet_whenABedrockFormIsShown_thenNoResidencyNotice", () => {
    // Arrange
    const shown = { ...BEDROCK, model: " " };

    // Act
    const html = form(shown);

    // Assert
    expect(html).not.toContain("requests are processed");
    expect(html).not.toContain("AIsolate can place");
  });

  it.each([
    ["TheStoredProviderAndUrl", {}, true],
    [
      "TheStoredUrlWithSpaces",
      { url: " https://bedrock-runtime.eu-central-1.amazonaws.com " },
      true,
    ],
    ["ANewUrl", { url: "https://bedrock-runtime.us-east-1.amazonaws.com" }, false],
    ["ANewProvider", { provider: "openai" }, false],
    ["NoStoredSecret", { secret_ref: "" }, false],
  ])(
    "given%s_whenTheKeysAreAskedFor_thenLeavingThemBlankKeepsTheSecretOnlyWhileProviderAndUrlStay",
    (_, change, keeps) => {
      // Arrange: the backend asks for the keys again with a new provider or a new url
      const stored = { ...BEDROCK, secret_ref: "aisolate-llm-claude-a1b2c3" };
      const edited = { ...stored, ...change };

      // Act
      const kept = keepsStoredKeys(edited, stored);

      // Assert
      expect(kept).toBe(keeps);
    },
  );

  it("givenAStoredProviderTheListLacks_whenShown_thenItStaysListedByItsId", () => {
    // Arrange
    const shown = { ...OLLAMA, provider: "vllm" };

    // Act
    const html = form(shown);

    // Assert
    expect(options(html).map(([value]) => value)).toEqual(["ollama", "openai", "bedrock", "vllm"]);
  });

  it.each([
    [
      "NoStoredKey",
      "",
      "Stored encrypted; an admin can see it from View. Leave blank for a server that needs none.",
    ],
    ["AStoredKey", "aisolate-llm-gpt-a1b2c3", "Leave blank to keep it."],
  ])("given%s_whenShown_thenTheApiKeySaysSo", (_, secretRef, help) => {
    // Arrange
    const shown = { ...OPENAI, secret_ref: secretRef };

    // Act
    const html = form(shown);

    // Assert
    expect(html).toContain(help);
    expect(html).toMatch(/<input[^>]*type="password"[^>]*>/);
    expect(html).not.toContain(secretRef || "aisolate-llm");
  });
});

describe("LlmTable", () => {
  it("givenModelsOfBothProviders_whenListed_thenIdProviderAndModelAlone", () => {
    // Arrange
    const rows = [OLLAMA, { ...OPENAI, secret_ref: "aisolate-llm-gpt-a1b2c3" }];

    // Act
    const html = renderToStaticMarkup(createElement(LlmTable, { rows }));

    // Assert: the URL and the key are the View's
    const cells = [...html.matchAll(/<td[^>]*>(?:<span[^>]*>)?([^<]*)/g)].map((m) => m[1]);
    expect(cells).toEqual([
      "granite",
      "Ollama",
      "granite4.1:8b",
      "gpt",
      "OpenAI-compatible",
      "gpt-4o-mini",
    ]);
    expect(html).not.toContain("Kept as a Secret");
  });

  it("givenActions_whenListed_thenAnActionsColumnWithAMenuOnEveryRowAndEditOnTheOwnersOwn", () => {
    // Arrange
    const rows = [OLLAMA, { ...OPENAI, secret_ref: "aisolate-llm-gpt-a1b2c3" }];
    const actions = {
      onView: () => undefined,
      edit: { onEdit: () => undefined, busy: false, onRemove: () => undefined },
    };

    // Act
    const html = renderToStaticMarkup(
      createElement(LlmTable, { rows, actions, editable: (r) => r.id === "gpt" }),
    );

    // Assert: two menus, one Edit (gpt's)
    expect(html).toMatch(/<th[^>]*>Actions<\/th>/);
    expect(html.match(/aria-label="Actions for model/g)).toHaveLength(2);
    expect(html.match(/>Edit</g)).toHaveLength(1);
  });

  it("givenAModelWithAKey_whenViewed_thenItsFieldsInTheProvidersWordsAndItsKey", () => {
    // Arrange
    const row = { ...OPENAI, secret_ref: "aisolate-llm-gpt-a1b2c3" };

    // Act
    const view = llmView(row);

    // Assert
    expect(view).toEqual({
      title: "View model",
      fields: [
        { label: "Id", value: "gpt" },
        { label: "Provider", value: "OpenAI-compatible" },
        { label: "URL", value: "https://api.openai.com/v1" },
        { label: "Model", value: "gpt-4o-mini" },
      ],
      secretRef: "aisolate-llm-gpt-a1b2c3",
      keys: [{ name: "apiKey", label: "API key" }],
    });
  });

  it("givenABedrockModelWithItsKeys_whenViewed_thenBothKeys", () => {
    // Arrange
    const row = { ...BEDROCK, secret_ref: "aisolate-llm-claude-a1b2c3" };

    // Act
    const view = llmView(row);

    // Assert
    expect(view.keys).toEqual([
      { name: "accessKeyId", label: "Access key ID" },
      { name: "secretAccessKey", label: "Secret access key" },
    ]);
    expect(view.secretRef).toBe("aisolate-llm-claude-a1b2c3");
  });

  it("givenAModelWithoutAKey_whenViewed_thenNoSecretRef", () => {
    // Arrange / Act
    const view = llmView(OLLAMA);

    // Assert
    expect(view.secretRef).toBeNull();
  });
});
