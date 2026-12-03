import { ApiError } from "@aisolate/ui";
import { api, isStale } from "./api";
import { settled } from "./build";
import type { BuiltVersion, Space } from "./types";

/**
 * What the review page shows, read at once: the space, for who reads it; the request; and its test
 * exchanges, null when they could not be counted.
 */
export type Review = { space: Space; request: BuiltVersion; exchanges: number | null };

/** Reads a request for its review; one without its count still stands. */
export async function readReview(
  t: string,
  spaceId: string,
  airlockId: string,
  name: string,
): Promise<Review> {
  const [space, request, counted] = await Promise.all([
    api.spaces.get(t, spaceId),
    api.build.get(t, spaceId, airlockId, name),
    settled(api.build.counts(t, spaceId, airlockId, name), "Could not count its exchanges"),
  ]);
  return { space, request, exchanges: "data" in counted ? counted.data.exchanges : null };
}

/**
 * Approves the request as the page shows it: the approval names that read's `updated_at`, and
 * nothing is read again before it, so what goes live is what its reviewer read (§8). When its
 * builder saved since, the backend refuses it.
 */
export const approveAsRead = (t: string, spaceId: string, request: BuiltVersion) =>
  api.build.approve(t, spaceId, request.airlock_id, request.version, request.updated_at);

/** Said when a review step was refused because the request is no longer what the page showed. */
export const REQUEST_CHANGED =
  "This request changed since you opened it, so nothing was done: here it is as it is now.";

/**
 * What follows a review step the backend refused: "reread" when the page no longer shows what is
 * there, because its builder saved it since (stale) or because it is no longer a request the step
 * starts from (stopped, back to draft, approved by another reviewer, or Invalid since: `state: a
 * draft version cannot be approved`); null for any other refusal, which shows as every page shows
 * one: the limit on published versions, a note.
 */
export function afterReviewError(e: unknown): "reread" | null {
  if (!(e instanceof ApiError)) return null;
  if (isStale(e)) return "reread";
  const moved = e.errors.some((m) => /^state: an? \S+ version cannot be /.test(m));
  return e.status === 409 && moved ? "reread" : null;
}

/**
 * A review step as the review page takes it: when the backend refuses it for a request the page
 * no longer shows as it is, the request is read again (`reread`) and the step fails with
 * REQUEST_CHANGED, so the reviewer reads what is there before any step; any other refusal fails
 * it as it came.
 */
export async function reviewStep<T>(
  t: string,
  step: (t: string) => Promise<T>,
  reread: (t: string) => Promise<void>,
): Promise<T> {
  try {
    return await step(t);
  } catch (e) {
    if (afterReviewError(e) !== "reread") throw e;
    await reread(t);
    throw new Error(REQUEST_CHANGED);
  }
}
