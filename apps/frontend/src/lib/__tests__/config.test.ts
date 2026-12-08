import { ConfigError } from "@aisolate/ui/runtime-config";
import { describe, expect, it } from "vitest";
import { parseUiConfig, readUiConfig, type UiConfig } from "../config";

const REQUIRED = {
  AISOLATE_UI_BACKEND_URL: "https://api.example.com",
  AISOLATE_UI_OIDC_AUTHORITY: "https://id.example.com/realms/aisolate",
};

const DEFAULTS: UiConfig = {
  backendUrl: "https://api.example.com",
  oidcAuthority: "https://id.example.com/realms/aisolate",
  oidcClientId: "aisolate-ui",
  traceUrl: null,
  chatUrl: null,
  docsUrl: "https://aisolate.ai/docs",
  sourceUrl: "https://github.com/reportix/aisolate",
};

const refusal = (read: () => unknown) => {
  try {
    read();
  } catch (e) {
    return e as Error;
  }
  throw new Error("expected a refusal");
};

describe("readUiConfig", () => {
  it("givenEveryVariable_whenRead_thenEachValue", () => {
    // Arrange: the chat on http: is allowed by the UI's own flag
    const env = {
      AISOLATE_UI_BACKEND_URL: "https://api.example.com/aisolate/",
      AISOLATE_UI_OIDC_AUTHORITY: "https://id.example.com/realms/aisolate",
      AISOLATE_UI_OIDC_CLIENT_ID: "operators-ui",
      AISOLATE_UI_TRACE_URL: "https://traces.example.com/trace/{trace_id}",
      AISOLATE_UI_CHAT_URL: "http://chat.example.com",
      AISOLATE_UI_DOCS_URL: "https://docs.example.com/aisolate",
      AISOLATE_UI_SOURCE_URL: "https://git.example.com/aisolate",
      AISOLATE_UI_ALLOW_HTTP: "true",
    };

    // Act
    const config = readUiConfig(env);

    // Assert
    expect(config).toEqual({
      backendUrl: "https://api.example.com/aisolate",
      oidcAuthority: "https://id.example.com/realms/aisolate",
      oidcClientId: "operators-ui",
      traceUrl: "https://traces.example.com/trace/{trace_id}",
      chatUrl: "http://chat.example.com",
      docsUrl: "https://docs.example.com/aisolate",
      sourceUrl: "https://git.example.com/aisolate",
    });
  });

  it("givenOnlyTheRequired_whenRead_thenTheDefaults", () => {
    // Arrange / Act
    const config = readUiConfig(REQUIRED);

    // Assert
    expect(config).toEqual(DEFAULTS);
  });

  it("givenEmptyOptionals_whenRead_thenTheDefaults", () => {
    // Arrange: what a chart renders for a value it leaves blank
    const env = {
      ...REQUIRED,
      AISOLATE_UI_OIDC_CLIENT_ID: "",
      AISOLATE_UI_TRACE_URL: "",
      AISOLATE_UI_CHAT_URL: "",
      AISOLATE_UI_DOCS_URL: "",
      AISOLATE_UI_SOURCE_URL: "",
      AISOLATE_UI_ALLOW_HTTP: "",
    };

    // Act
    const config = readUiConfig(env);

    // Assert
    expect(config).toEqual(DEFAULTS);
  });

  it.each([
    ["TheBackendUrl", "AISOLATE_UI_BACKEND_URL", "NEXT_PUBLIC_AISOLATE_URL"],
    ["TheOidcAuthority", "AISOLATE_UI_OIDC_AUTHORITY", "NEXT_PUBLIC_OIDC_AUTHORITY"],
  ])("given%sMissing_whenRead_thenItsBuildArgumentIsNamed", (_, variable, arg) => {
    // Arrange
    const env: Record<string, string> = { ...REQUIRED };
    delete env[variable];

    // Act
    const error = refusal(() => readUiConfig(env));

    // Assert
    expect(error).toBeInstanceOf(ConfigError);
    expect(error.message).toBe(`${variable} is not set (it replaces the build argument ${arg})`);
  });

  it("givenASourceUrlWithAQuery_whenRead_thenRefused", () => {
    // Arrange: the lending help joins a path to the source address, which a query would break
    const env = { ...REQUIRED, AISOLATE_UI_SOURCE_URL: "https://git.example.com/aisolate?tab=x" };

    // Act
    const error = refusal(() => readUiConfig(env));

    // Assert
    expect(error).toBeInstanceOf(ConfigError);
    expect(error.message).toBe("AISOLATE_UI_SOURCE_URL must not carry a query or a fragment");
  });

  it("givenASourceUrlWithATrailingSlash_whenRead_thenTrimmed", () => {
    // Arrange
    const env = { ...REQUIRED, AISOLATE_UI_SOURCE_URL: "https://git.example.com/fork/" };

    // Act
    const config = readUiConfig(env);

    // Assert
    expect(config.sourceUrl).toBe("https://git.example.com/fork");
  });
});

describe("parseUiConfig", () => {
  it("givenTheServersAnswer_whenParsed_thenTheSameValues", () => {
    // Arrange
    const answer = JSON.parse(JSON.stringify(DEFAULTS)) as unknown;

    // Act
    const config = parseUiConfig(answer);

    // Assert
    expect(config).toEqual(DEFAULTS);
  });

  it.each([
    ["Null", null],
    ["AnEmptyObject", {}],
    ["ANumberForAnAddress", { ...DEFAULTS, backendUrl: 1 }],
    ["AnOptionalAddressMissing", { ...DEFAULTS, traceUrl: undefined }],
  ])("given%s_whenParsed_thenRefused", (_, answer) => {
    // Arrange / Act
    const error = refusal(() => parseUiConfig(answer));

    // Assert
    expect(error.message).toBe("/api/config answered an unexpected shape");
  });
});
