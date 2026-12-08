import { readUiConfig, type UiConfig } from "../config";

/**
 * An install's values as the tests' backend and identity provider name them; the rest are what
 * the server falls back to, read through readUiConfig so the defaults are written once.
 */
export function testConfig(overrides: Partial<UiConfig> = {}): UiConfig {
  return {
    ...readUiConfig({
      AISOLATE_UI_BACKEND_URL: "http://backend.test",
      AISOLATE_UI_OIDC_AUTHORITY: "http://idp.test/realms/aisolate",
      AISOLATE_UI_ALLOW_HTTP: "true",
    }),
    ...overrides,
  };
}
