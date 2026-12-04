import { ApiError } from "@aisolate/ui";
import { api, isStale } from "./api";
import { residencyNotice } from "./bedrock";
import { settled } from "./build";
import type { AirlockVersion, BuiltVersion, Space } from "./types";

/**
 * Where Bedrock processes the requests of the two models a review compares, in main's sentence
 * (residencyNotice): each null when its model is on another provider, or could not be read.
 */
export type Residency = { opened: string | null; built: string | null };

/**
 * What the review page shows, read at once: the space, for who reads it; the request; its test
 * exchanges, null when they could not be counted; and where Bedrock processes either model.
 */
export type Review = {
  space: Space;
  request: BuiltVersion;
  exchanges: number | null;
  residency: Residency;
};

/**
 * Reads a request for its review; one without its count, or without the two versions' models,
 * still stands. The models are read as a developer's and the admin's pages read them, each version
 * with the model it resolves to now, so a model on Amazon Bedrock is said where Bedrock processes
 * it: what the airlock reads goes there once the request is approved.
 */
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
  const [opened, built] = await Promise.all(
    [request.built_from, name].map((version) =>
      settled(api.versions.get(t, spaceId, airlockId, version), "Could not read its model"),
    ),
  );
  return {
    space,
    request,
    exchanges: "data" in counted ? counted.data.exchanges : null,
    residency: { opened: residencyOf(opened), built: residencyOf(built) },
  };
}

/** Main's sentence for the model a version resolves to, when it is on Amazon Bedrock. */
function residencyOf(read: { data: AirlockVersion } | { failed: string }): string | null {
  const llm = "data" in read ? read.data.main_llm : null;
  return llm?.provider === "bedrock" ? residencyNotice(llm.model, llm.url) : null;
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
