import { ApiError } from "@aisolate/ui";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { REQUEST_CHANGED, afterReviewError, approveAsRead, reviewStep } from "../review";
import { builtOf } from "./airlock.fixture";

// The sign-in needs a browser; nothing here signs in.
vi.mock("../auth", () => ({ forgetAndLogin: vi.fn(async () => {}) }));
vi.mock("../connection", () => ({ reportDown: vi.fn() }));

/** The backend's refusal of an approval that names a read its builder has saved over since. */
const SAVED_SINCE = new ApiError(409, "Saved by someone else", [
  "updated_at: Saved by someone else since you opened it; reload it and save again.",
]);

/** nora's request, as the review page read it. */
const SHOWN = builtOf({ state: "awaiting_approval", updated_at: "2026-12-02T10:15:00.123456Z" });

beforeEach(() => vi.stubEnv("NEXT_PUBLIC_AISOLATE_URL", "http://backend.test"));
afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("approveAsRead", () => {
  it("given_the_request_the_page_shows_when_approved_then_one_call_naming_its_read", async () => {
    // Arrange
    const fetch = vi.fn(async () => Response.json({ ...SHOWN, state: "published" }));
    vi.stubGlobal("fetch", fetch);

    // Act
    await approveAsRead("token", "acme", SHOWN);

    // Assert: the approval alone, nothing read again before it, naming the read the page shows
    expect(fetch).toHaveBeenCalledTimes(1);
    const [url, init] = fetch.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe("http://backend.test/v1/spaces/acme/build/versions/acme-hr/trial/approve");
    expect(init.method).toBe("POST");
    expect((init.headers as Record<string, string>)["If-Match"]).toBe(
      '"2026-12-02T10:15:00.123456Z"',
    );
  });
});

describe("afterReviewError", () => {
  it.each<[string, "reread" | null, unknown]>([
    // Its builder saved since: what the page shows is not what would go live.
    ["saved_since", "reread", SAVED_SINCE],
    ["a_precondition_failed", "reread", new ApiError(412, "If-Match: does not match")],
    // No longer a request: stopped, put back to draft, or approved by another reviewer meanwhile.
    [
      "no_longer_a_request",
      "reread",
      new ApiError(409, "conflict", ["state: a draft version cannot be approved"]),
    ],
    [
      "invalid_since",
      "reread",
      new ApiError(409, "conflict", ["state: an Invalid version cannot be approved"]),
    ],
    // The request is as shown; the airlock is full: said in the banner.
    [
      "the_limit_on_published_versions",
      null,
      new ApiError(409, "conflict", [
        "state: this airlock has 20 published built versions, the most it may (platform.builder.maxPublished)",
      ]),
    ],
    ["a_note_refused", null, new ApiError(400, "invalid", ["note: required"])],
    ["no_answer", null, new Error("Failed")],
  ])("given_a_step_refused_for_%s_when_judged_then_%s", (_, expected, refusal) => {
    // Arrange / Act
    const next = afterReviewError(refusal);

    // Assert
    expect(next).toBe(expected);
  });
});

describe("reviewStep", () => {
  it.each([
    ["a_stale_approval", SAVED_SINCE],
    // Its builder stopped it while the reviewer wrote why they refuse it.
    [
      "a_refusal_of_a_request_stopped_meanwhile",
      new ApiError(409, "conflict", ["state: a stopped version cannot be refused"]),
    ],
  ])("given_%s_when_taken_then_the_request_read_again_and_why", async (_, refusal) => {
    // Arrange
    const reread = vi.fn(async () => {});

    // Act
    const taken = reviewStep("token", () => Promise.reject(refusal), reread);

    // Assert
    await expect(taken).rejects.toThrow(REQUEST_CHANGED);
    expect(reread).toHaveBeenCalledExactlyOnceWith("token");
  });

  it("given_a_refusal_the_page_shows_as_it_came_when_taken_then_no_new_read", async () => {
    // Arrange
    const full = new ApiError(409, "conflict", [
      "state: this airlock has 20 published built versions, the most it may (platform.builder.maxPublished)",
    ]);
    const reread = vi.fn(async () => {});

    // Act
    const taken = reviewStep("token", () => Promise.reject(full), reread);

    // Assert
    await expect(taken).rejects.toBe(full);
    expect(reread).not.toHaveBeenCalled();
  });

  it("given_a_step_taken_when_answered_then_its_answer_and_no_new_read", async () => {
    // Arrange
    const published = { ...SHOWN, state: "published" as const };
    const reread = vi.fn(async () => {});

    // Act
    const answer = await reviewStep("token", async () => published, reread);

    // Assert
    expect(answer).toBe(published);
    expect(reread).not.toHaveBeenCalled();
  });
});
