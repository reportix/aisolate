import { createElement, type ComponentProps } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { reviewActions } from "@/lib/build";
import { builtOf, openedOf } from "@/lib/__tests__/airlock.fixture";
import type { BuiltVersion } from "@/lib/types";
import { PublicationReview } from "../PublicationReview";

type Props = ComponentProps<typeof PublicationReview>;

/** nora's request to publish trial, built from v1 of HR, read by jasmine, a developer of the space. */
const request = (over: Partial<BuiltVersion> = {}) =>
  builtOf({
    state: "awaiting_approval",
    llm: "gpt",
    testers: ["nora@example.com", "eric@example.com"],
    publication_note: "Shorter answers for the help desk.",
    ...over,
  });

const review = (over: Partial<Props> = {}) => {
  const shown = over.request ?? request();
  return renderToStaticMarkup(
    createElement(PublicationReview, {
      request: shown,
      exchanges: 12,
      residency: { opened: null, built: null },
      actions: reviewActions(shown, "jasmine@example.com", "developer"),
      busy: false,
      noteErrors: [],
      onApprove: () => undefined,
      onRefuse: () => undefined,
      ...over,
    }),
  );
};

describe("PublicationReview", () => {
  it("given_request_when_review_rendered_then_two_prompts_side_by_side_model_tools_builder_testers_and_test_exchanges", () => {
    // Arrange / Act
    const html = review();

    // Assert: the two prompts, v1's first, in one row of two columns
    expect(html).toMatch(
      /grid-cols-2[^>]*>[\s\S]*v1[\s\S]*Answer from the contracts alone\.[\s\S]*trial[\s\S]*Answer from the contracts alone, briefly\./,
    );
    // The model, each by its id and the model it serves, never with a URL
    expect(html).toMatch(/granite — granite4\.1:8b[\s\S]*gpt — granite4\.1:8b/);
    expect(html).not.toContain("http");
    // The tools: kept, then left out
    expect(html).toMatch(/Kept[\s\S]*contracts[\s\S]*Left out[\s\S]*holidays/);
    // The builder, the testers, the builder's note and the test exchanges
    expect(html).toMatch(/Builder[\s\S]*nora@example\.com/);
    expect(html).toMatch(/Testers[\s\S]*nora@example\.com[\s\S]*eric@example\.com/);
    expect(html).toContain("Shorter answers for the help desk.");
    expect(html).toMatch(/Test exchanges[\s\S]*>12</);
    // And the two steps
    expect(html).toMatch(/>Approve<[\s\S]*>Refuse</);
  });

  it("given_invalid_request_when_review_rendered_then_no_approve_and_the_reason", () => {
    // Arrange: a deploy of v1 took a tool trial chose away
    const invalid = request({ invalid_reason: "tools: holidays is not a tool v1 offers" });

    // Act
    const html = review({ request: invalid });

    // Assert: refusing it returns it to nora, who repairs it
    expect(html).not.toMatch(/>Approve</);
    expect(html).toContain("tools: holidays is not a tool v1 offers");
    expect(html).toContain(">Refuse<");
  });

  it("given_request_keeping_a_tool_its_opened_version_no_longer_lists_when_review_rendered_then_said_and_nothing_claimed_of_v1", () => {
    // Arrange: a deploy of v1 took payslips away; whether v1 is still open, the answer does not say
    const invalid = request({
      tools: ["payslips", "contracts"],
      invalid_reason: "tools: payslips is not a tool v1 offers",
    });

    // Act
    const html = review({ request: invalid });

    // Assert
    expect(html).toMatch(/Kept[\s\S]*contracts[\s\S]*payslips[\s\S]*not offered any more/);
    expect(html).toContain("v1, which it follows");
    expect(html).not.toContain("opened for building");
    expect(html).not.toContain("Among those");
  });

  it("given_request_with_the_same_prompt_and_model_when_review_rendered_then_each_said_unchanged", () => {
    // Arrange
    const same = request({ prompt: "Answer from the contracts alone.", llm: "granite" });

    // Act
    const html = review({ request: same });

    // Assert
    expect(html.match(/Unchanged/g)).toHaveLength(2);
  });

  it("given_opened_version_answering_with_a_model_of_its_own_when_review_rendered_then_its_own_model_beside_the_one_chosen", () => {
    // Arrange: the backend sends "" for a model v1 defines itself
    const own = request({ opened: openedOf({ llm: "" }) });

    // Act
    const html = review({ request: own });

    // Assert
    expect(html).toMatch(/v1&#x27;s own model[\s\S]*gpt — granite4\.1:8b/);
  });

  it("given_exchanges_not_counted_when_review_rendered_then_said_so", () => {
    // Arrange / Act
    const html = review({ exchanges: null });

    // Assert
    expect(html).toMatch(/Test exchanges[\s\S]*could not be counted/);
  });

  it("given_a_request_no_longer_awaiting_approval_when_review_rendered_then_no_step_and_where_it_stands", () => {
    // Arrange: another reviewer approved it meanwhile
    const published = request({ state: "published", testers: null });

    // Act
    const html = review({ request: published });

    // Assert
    expect(html).not.toMatch(/>Approve</);
    expect(html).not.toMatch(/>Refuse</);
    expect(html).toContain("It awaits no approval any more: it is Published.");
  });

  it("given_an_invalid_version_no_longer_awaiting_approval_when_review_rendered_then_why_it_runs_nothing_and_no_refusal_promised", () => {
    // Arrange: approved, then a deploy of v1 took a tool it chose away
    const published = request({
      state: "published",
      testers: null,
      invalid_reason: "tools: holidays is not a tool v1 offers",
    });

    // Act
    const html = review({ request: published });

    // Assert
    expect(html).toContain("Invalid, so it runs nothing: tools: holidays is not a tool v1 offers.");
    expect(html).not.toContain("Refusing it");
  });

  it("given_request_with_a_description_when_review_rendered_then_its_description", () => {
    // Arrange
    const described = request({ description: "Answers the help desk in two sentences." });

    // Act
    const html = review({ request: described });

    // Assert
    expect(html).toMatch(/Description[\s\S]*Answers the help desk in two sentences\./);
  });

  // A model on Amazon Bedrock sends what the airlock reads to where Bedrock processes requests: the
  // reviewer who lets it go live sees main's sentence beside it, as whoever defined it did.
  it("given_a_model_on_bedrock_when_review_rendered_then_where_bedrock_processes_it_beside_it", () => {
    // Arrange
    const global =
      "global.moonshotai.kimi-k3 is a global profile: requests are processed in any commercial AWS Region.";

    // Act
    const html = review({ residency: { opened: null, built: global } });

    // Assert: beside the built version's model, and nothing beside v1's
    expect(html).toMatch(/gpt — granite4\.1:8b[\s\S]*is a global profile: requests are processed/);
    expect(html.match(/requests are processed/g)).toHaveLength(1);
  });

  it("given_models_on_another_provider_when_review_rendered_then_no_such_sentence", () => {
    // Arrange / Act: what a reviewer is shown when neither model is on Bedrock, or none was read
    const html = review({ residency: { opened: null, built: null } });

    // Assert
    expect(html).not.toContain("processed");
  });

  it("given_a_description_in_lines_when_review_rendered_then_its_lines_kept_and_long_words_broken", () => {
    // Arrange
    const shown = request({
      description: "Shorter answers.\nSee https://example.com/a-very-long-address",
    });

    // Act
    const html = review({ request: shown });

    // Assert
    const kept = html.match(/<span[^>]*>Shorter answers\.\nSee [^<]*<\/span>/)?.[0] ?? "";
    expect(kept).toContain("whitespace-pre-wrap");
    expect(kept).toContain("wrap-anywhere");
  });
});
