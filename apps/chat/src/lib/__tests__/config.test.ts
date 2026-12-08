import { ConfigError } from "@aisolate/ui/runtime-config";
import { describe, expect, it } from "vitest";
import { parseChatConfig, readChatConfig, type ChatConfig } from "../config";

const RELEASE_URL = "https://aisolate.example.com";

const ANSWER: ChatConfig = { releaseUrl: RELEASE_URL, airlockId: "acme-hr" };

const refusal = (read: () => unknown) => {
  try {
    read();
  } catch (e) {
    return e as Error;
  }
  throw new Error("expected a refusal");
};

describe("readChatConfig", () => {
  it("givenBothVariables_whenRead_thenEachValue", () => {
    // Arrange: the demo's release host on http:, allowed by the chat's own flag
    const env = {
      AISOLATE_CHAT_RELEASE_URL: "http://aisolate.localhost/",
      AISOLATE_CHAT_AIRLOCK_ID: "acme-hr",
      AISOLATE_CHAT_ALLOW_HTTP: "true",
    };

    // Act
    const config = readChatConfig(env);

    // Assert
    expect(config).toEqual({ releaseUrl: "http://aisolate.localhost", airlockId: "acme-hr" });
  });

  it.each([
    ["absent", {}],
    ["empty", { AISOLATE_CHAT_AIRLOCK_ID: "" }],
  ])("givenNoAirlock_whenRead_thenNull_%s", (_, airlock) => {
    // Arrange
    const env = { AISOLATE_CHAT_RELEASE_URL: RELEASE_URL, ...airlock };

    // Act
    const config = readChatConfig(env);

    // Assert
    expect(config).toEqual({ releaseUrl: RELEASE_URL, airlockId: null });
  });

  it("givenNoReleaseUrl_whenRead_thenItsBuildArgumentIsNamed", () => {
    // Arrange
    const env = { AISOLATE_CHAT_AIRLOCK_ID: "acme-hr" };

    // Act
    const error = refusal(() => readChatConfig(env));

    // Assert
    expect(error).toBeInstanceOf(ConfigError);
    expect(error.message).toBe(
      "AISOLATE_CHAT_RELEASE_URL is not set (it replaces the build argument NEXT_PUBLIC_AISOLATE_URL)",
    );
  });

  it.each(["Acme", "a", "acme_hr", "acme-hr-"])(
    "givenAMalformedAirlockId_whenRead_thenRefused_%s",
    (airlockId) => {
      // Arrange
      const env = { AISOLATE_CHAT_RELEASE_URL: RELEASE_URL, AISOLATE_CHAT_AIRLOCK_ID: airlockId };

      // Act
      const error = refusal(() => readChatConfig(env));

      // Assert
      expect(error).toBeInstanceOf(ConfigError);
      expect(error.message).toBe(
        "AISOLATE_CHAT_AIRLOCK_ID must be an airlock id: a-z, 0-9 and -, starting with a letter, 2 to 41 characters",
      );
    },
  );
});

describe("parseChatConfig", () => {
  it("givenTheServersAnswer_whenParsed_thenTheSameValues", () => {
    // Arrange
    const answer = JSON.parse(JSON.stringify(ANSWER)) as unknown;

    // Act
    const config = parseChatConfig(answer);

    // Assert
    expect(config).toEqual(ANSWER);
  });

  it.each([
    ["null", null],
    ["an empty object", {}],
    ["a number for the address", { ...ANSWER, releaseUrl: 1 }],
    ["the airlock missing", { ...ANSWER, airlockId: undefined }],
  ])("givenAMalformedAnswer_whenParsed_thenRefused_%s", (_, answer) => {
    // Arrange / Act
    const error = refusal(() => parseChatConfig(answer));

    // Assert
    expect(error.message).toBe("/api/config answered an unexpected shape");
  });
});
