import { connection } from "next/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { readUiConfig } from "@/lib/config";
import { GET } from "../route";

// Outside a Next server connection() has no request to wait for; the route only needs it to resolve.
vi.mock("next/server", () => ({ connection: vi.fn(async () => {}) }));

/** A request that names another backend everywhere a caller could put one. */
const forged = () =>
  new Request("http://ui.example.com/api/config?backendUrl=https://evil.test", {
    headers: {
      Host: "evil.test",
      "X-Forwarded-Host": "evil.test",
      Cookie: "backendUrl=https://evil.test",
    },
  });

describe("GET /api/config", () => {
  beforeEach(() => {
    vi.stubEnv("AISOLATE_UI_BACKEND_URL", "https://api.example.com");
    vi.stubEnv("AISOLATE_UI_OIDC_AUTHORITY", "https://id.example.com/realms/aisolate");
    vi.stubEnv("AISOLATE_UI_CHAT_URL", "https://chat.example.com");
    vi.mocked(connection).mockClear();
  });
  afterEach(() => vi.unstubAllEnvs());

  it("givenARequestNamingOtherValues_whenAnswered_thenOnlyTheEnvironmentsValues", async () => {
    // Arrange
    const request = forged();
    // GET takes no request; calling it with one shows nothing a caller sends could reach it.
    const get = GET as (request: Request) => Promise<Response>;

    // Act
    const text = await (await get(request)).text();

    // Assert
    expect(JSON.parse(text)).toEqual(readUiConfig(process.env));
    expect(text).not.toContain("evil");
  });

  it("givenAnyRequest_whenAnswered_thenNotCached", async () => {
    // Arrange / Act
    const res = await GET();

    // Assert: connection() is what keeps the answer from being prerendered at build
    expect(res.headers.get("Cache-Control")).toBe("no-store");
    expect(connection).toHaveBeenCalledOnce();
  });
});
