import { connection } from "next/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { readChatConfig } from "@/lib/config";
import { GET } from "../route";

// Outside a Next server connection() has no request to wait for; the route only needs it to resolve.
vi.mock("next/server", () => ({ connection: vi.fn(async () => {}) }));

/** A request that names another release everywhere a caller could put one. */
const forged = () =>
  new Request("http://chat.example.com/api/config?releaseUrl=https://evil.test&airlockId=evil", {
    headers: {
      Host: "evil.test",
      "X-Forwarded-Host": "evil.test",
      Cookie: "releaseUrl=https://evil.test",
    },
  });

describe("GET /api/config", () => {
  beforeEach(() => {
    vi.stubEnv("AISOLATE_CHAT_RELEASE_URL", "https://aisolate.example.com");
    vi.stubEnv("AISOLATE_CHAT_AIRLOCK_ID", "acme-hr");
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
    expect(JSON.parse(text)).toEqual(readChatConfig(process.env));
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
