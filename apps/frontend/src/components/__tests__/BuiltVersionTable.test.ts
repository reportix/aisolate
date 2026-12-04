import { createElement, type ComponentProps } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { actionsOf, reviewActions } from "@/lib/build";
import { builtOf } from "@/lib/__tests__/airlock.fixture";
import { BuiltVersionTable } from "../BuiltVersionTable";

type Props = ComponentProps<typeof BuiltVersionTable>;

const table = (over: Partial<Props> = {}) =>
  renderToStaticMarkup(
    createElement(BuiltVersionTable, {
      spaceId: "acme",
      versions: [builtOf()],
      actionsOf: (v) => actionsOf(v, "nora@example.com", "builder"),
      chatUrl: undefined,
      apiUrl: "http://aisolate.local",
      busy: false,
      onAction: () => undefined,
      onCounts: () => undefined,
      ...over,
    }),
  );

describe("BuiltVersionTable", () => {
  it("given_versions_when_table_rendered_then_state_reviewers_note_and_why_invalid", () => {
    // Arrange
    const versions = [
      builtOf({ version: "trial", review_note: "Say which contract you read" }),
      builtOf({
        version: "short",
        state: "published",
        testers: null,
        invalid_reason: "tools: holidays is not a tool v1 offers",
      }),
    ];

    // Act
    const html = table({ versions });

    // Assert
    expect(html).toMatch(/trial[\s\S]*Draft[\s\S]*Say which contract you read/);
    expect(html).toMatch(
      /short[\s\S]*Invalid · Published[\s\S]*tools: holidays is not a tool v1 offers/,
    );
  });

  it("given_chat_url_when_table_rendered_then_try_it_opens_the_chat_in_a_new_tab", () => {
    // Arrange
    const chatUrl = "https://chat.example.com";

    // Act
    const html = table({ chatUrl });

    // Assert
    const link = html.match(/<a[^>]*>Try it<\/a>/)?.[0] ?? "";
    expect(link).toContain('href="https://chat.example.com/?airlock=acme-hr&amp;version=trial"');
    expect(link).toContain('target="_blank"');
  });

  it("given_no_chat_url_when_table_rendered_then_the_endpoint_to_copy", () => {
    // Arrange / Act
    const html = table({ chatUrl: undefined });

    // Assert
    expect(html).not.toContain(">Try it<");
    expect(html).toContain(
      'title="http://aisolate.local/v1/spaces/acme/airlocks/acme-hr/versions/trial/chat"',
    );
    expect(html).toContain("Copy endpoint");
  });

  it.each([["https://chat.example.com"], [undefined]])(
    "given_invalid_draft_and_chat_url_%s_when_table_rendered_then_nothing_to_try",
    (chatUrl) => {
      // Arrange: it runs nothing, so a chat would answer from another version
      const versions = [builtOf({ invalid_reason: "tools: holidays is not a tool v1 offers" })];

      // Act
      const html = table({ versions, chatUrl });

      // Assert
      expect(html).not.toContain("Try it");
      expect(html).not.toContain("Copy endpoint");
    },
  );

  it("given_published_version_when_table_rendered_then_a_new_draft_is_built_from_it", () => {
    // Arrange
    const versions = [builtOf({ state: "published", testers: null })];

    // Act
    const html = table({ versions });

    // Assert
    const link = html.match(/<a[^>]*>Build a new draft<\/a>/)?.[0] ?? "";
    expect(link).toContain('href="/builder/acme/new?airlock=acme-hr&amp;from=trial"');
  });

  it("given_developers_own_request_when_table_rendered_then_one_review_link", () => {
    // Arrange: jasmine develops the space and built it, so both rows of C3 hold
    const versions = [builtOf({ state: "awaiting_approval", built_by: "jasmine@example.com" })];

    // Act
    const html = table({
      versions,
      actionsOf: (v) => actionsOf(v, "jasmine@example.com", "developer"),
    });

    // Assert
    expect(html.match(/>Review</g)).toHaveLength(1);
    expect(html).toContain('href="/spaces/acme/requests/acme-hr/trial"');
  });

  it("given_publication_requests_when_table_rendered_then_builder_builders_note_and_one_review_link_each", () => {
    // Arrange: a request has no reviewer's note yet; its builder's is what the list shows
    const versions = [
      builtOf({
        state: "awaiting_approval",
        publication_note: "Shorter answers for the help desk.",
      }),
      builtOf({ version: "brief", state: "awaiting_approval", built_by: "ivy@example.com" }),
    ];

    // Act
    const html = table({
      versions,
      builders: true,
      requests: true,
      actionsOf: (v) => reviewActions(v, "jasmine@example.com", "developer"),
      onCounts: undefined,
    });

    // Assert
    expect(html).toContain("Builder&#x27;s note");
    expect(html).not.toContain("Reviewer");
    expect(html).toMatch(/trial[\s\S]*nora@example\.com[\s\S]*Shorter answers for the help desk\./);
    expect(html).toMatch(/brief[\s\S]*ivy@example\.com/);
    expect(html.match(/>Review</g)).toHaveLength(2);
    expect(html).toContain('href="/spaces/acme/requests/acme-hr/brief"');
  });

  it("given_draft_when_table_rendered_then_its_actions_and_its_counts", () => {
    // Arrange / Act
    const html = table();

    // Assert
    const buttons = [...html.matchAll(/<(?:button|a)[^>]*>(?:<svg[\s\S]*?<\/svg>)?([^<]+)</g)].map(
      (m) => m[1],
    );
    expect(buttons).toEqual([
      "trial",
      "Edit",
      "Copy endpoint",
      "Ask for publication",
      "Stop",
      "Withdraw",
      "Counts",
    ]);
  });

  // The page that says what a state means and what comes next is every row's, not only a draft's
  // its builder may edit.
  it.each([
    ["a_published_version", { state: "published" as const, testers: null }],
    ["a_stopped_version", { state: "stopped" as const }],
    ["a_withdrawn_version", { state: "withdrawn" as const }],
    ["another_builders_draft_read_by_a_developer", { built_by: "guest@example.com" }],
  ])("given_%s_when_table_rendered_then_its_name_links_to_its_page", (_, over) => {
    // Arrange
    const versions = [builtOf({ version: "trial", ...over })];

    // Act
    const html = table({
      versions,
      actionsOf: (v) => actionsOf(v, "jasmine@example.com", "developer"),
    });

    // Assert
    const name = html.match(/<a[^>]*>trial<\/a>/)?.[0] ?? "";
    expect(name).toContain('href="/builder/acme/acme-hr/trial"');
  });

  // A note is written in lines, and may hold a word longer than its cell (an address).
  it("given_a_note_in_lines_when_table_rendered_then_its_lines_kept_and_long_words_broken", () => {
    // Arrange
    const versions = [builtOf({ review_note: "Say which contract.\nThen ask again." })];

    // Act
    const html = table({ versions });

    // Assert
    const cell = html.match(/<td[^>]*>Say which contract\.\nThen ask again\.<\/td>/)?.[0] ?? "";
    expect(cell).toContain("whitespace-pre-wrap");
    expect(cell).toContain("wrap-anywhere");
  });
});
