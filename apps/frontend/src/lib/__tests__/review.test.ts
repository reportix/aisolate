import { ApiError } from "@aisolate/ui";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  REQUEST_CHANGED,
  afterReviewError,
  approveAsRead,
  readReview,
  reviewStep,
} from "../review";
import { runtime } from "../env";
import { builtOf } from "./airlock.fixture";
import { testConfig } from "./config.fixture";

// The sign-in needs a browser; nothing here signs in.
vi.mock("../auth", () => ({ forgetAndLogin: vi.fn(async () => {}) }));
vi.mock("../connection", () => ({ reportDown: vi.fn() }));

/** The backend's refusal of an approval that names a read its builder has saved over since. */
const SAVED_SINCE = new ApiError(409, "Saved by someone else", [
  "updated_at: Saved by someone else since you opened it; reload it and save again.",
]);

/** nora's request, as the review page read it. */
const SHOWN = builtOf({ state: "awaiting_approval", updated_at: "2026-12-02T10:15:00.123456Z" });

beforeEach(() => runtime.set(testConfig({ backendUrl: "http://backend.test" })));
afterEach(() => {
  vi.unstubAllGlobals();
  runtime.set(undefined);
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

describe("readReview", () => {
  const BEDROCK = {
    id: "kimi",
    provider: "bedrock",
    url: "https://bedrock-runtime.eu-central-1.amazonaws.com",
    model: "global.moonshotai.kimi-k3",
    from: "global",
  };
  const OLLAMA = {
    id: "granite",
    provider: "ollama",
    url: "http://ollama:11434",
    model: "granite4.1:8b",
    from: "space",
  };

  /** The backend as a reviewer reads it: v1 and trial each answering with `models` says. */
  const backend = (models: Record<string, object | null>, versionsRead = true) =>
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string) => {
        const path = url.replace("http://backend.test/v1", "");
        if (path === "/spaces/acme") return Response.json({ id: "acme", name: "Acme" });
        if (path.endsWith("/counts")) return Response.json({ exchanges: 4 });
        if (path === "/spaces/acme/build/versions/acme-hr/trial") return Response.json(SHOWN);
        const version = /\/airlocks\/acme-hr\/versions\/(\w+)$/.exec(path)?.[1];
        if (version && versionsRead) return Response.json({ main_llm: models[version] ?? null });
        return Response.json({ title: "Forbidden" }, { status: 403 });
      }),
    );

  it.each<[string, Record<string, object | null>, { opened: string | null; built: string | null }]>(
    [
      [
        "the_built_version_on_bedrock",
        { v1: OLLAMA, trial: BEDROCK },
        {
          opened: null,
          built:
            "global.moonshotai.kimi-k3 is a global profile: requests are processed in any commercial AWS Region.",
        },
      ],
      [
        "both_on_bedrock",
        { v1: BEDROCK, trial: BEDROCK },
        {
          opened:
            "global.moonshotai.kimi-k3 is a global profile: requests are processed in any commercial AWS Region.",
          built:
            "global.moonshotai.kimi-k3 is a global profile: requests are processed in any commercial AWS Region.",
        },
      ],
      ["both_on_another_provider", { v1: OLLAMA, trial: OLLAMA }, { opened: null, built: null }],
      ["a_model_that_resolves_to_none", { v1: OLLAMA, trial: null }, { opened: null, built: null }],
    ],
  )(
    "given_%s_when_a_request_is_read_for_its_review_then_where_bedrock_processes_each",
    async (_, models, expected) => {
      // Arrange
      backend(models);

      // Act
      const read = await readReview("token", "acme", "acme-hr", "trial");

      // Assert: main's own sentence, from the model each version resolves to now
      expect(read.residency).toEqual(expected);
      expect(read.exchanges).toBe(4);
    },
  );

  it("given_versions_the_reviewer_cannot_read_when_a_request_is_read_then_no_sentence_and_the_review_stands", async () => {
    // Arrange
    backend({}, false);

    // Act
    const read = await readReview("token", "acme", "acme-hr", "trial");

    // Assert: the models by id and name, as before
    expect(read.residency).toEqual({ opened: null, built: null });
    expect(read.request.version).toBe("trial");
  });
});
