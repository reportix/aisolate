import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { stamp } from "@/lib/time";
import type { ConversationStats } from "@/lib/types";
import { ConversationCounts } from "../ConversationCounts";

const stats: ConversationStats = {
  retention_days: 30,
  conversations: 12,
  people: 4,
  exchanges: 1230,
  oldest: "2026-11-20T08:12:44.120Z",
};

const render = (keep: boolean, s: ConversationStats) =>
  renderToStaticMarkup(createElement(ConversationCounts, { keep, stats: s }));

const rows = (html: string) =>
  [...html.matchAll(/<dt[^>]*>([^<]+)<\/dt><dd[^>]*><span[^>]*>([^<]+)<\/span><\/dd>/g)].map(
    (m) => [m[1], m[2]],
  );

describe("ConversationCounts", () => {
  it("given_keep_on_when_rendered_then_the_days_and_the_four_figures", () => {
    // Act
    const html = render(true, stats);

    // Assert
    expect(html).toContain("Kept for 30 idle days");
    expect(rows(html)).toEqual([
      ["Conversations", "12"],
      ["People", "4"],
      ["Exchanges", "1,230"],
      ["Idle longest since", stamp(stats.oldest as string)],
    ]);
    expect(html).toContain("Numbers alone: no question or answer is shown to anyone here.");
  });

  it("given_a_retention_of_one_day_when_rendered_then_day_in_the_singular", () => {
    // Act
    const html = render(true, { ...stats, retention_days: 1 });

    // Assert
    expect(html).toContain("Kept for 1 idle day<");
  });

  it("given_keep_off_and_figures_above_zero_when_rendered_then_the_figures_still_show", () => {
    // Act
    const html = render(false, stats);

    // Assert
    expect(html).toContain("This airlock keeps no conversations");
    expect(html).not.toContain("Kept for");
    expect(rows(html)).toHaveLength(4);
  });

  it("given_keep_off_and_nothing_left_when_rendered_then_no_figures", () => {
    // Act
    const html = render(false, {
      retention_days: 30,
      conversations: 0,
      people: 0,
      exchanges: 0,
      oldest: null,
    });

    // Assert
    expect(html).toContain("This airlock keeps no conversations");
    expect(rows(html)).toEqual([]);
  });

  it("given_no_oldest_when_rendered_then_no_conversation_yet_and_no_question_shown", () => {
    // Act
    const html = render(true, {
      ...stats,
      conversations: 0,
      people: 0,
      exchanges: 0,
      oldest: null,
    });

    // Assert
    expect(html).toContain("No conversation yet");
    expect(html).not.toMatch(/Idle longest/);
    expect(
      html.replace("Numbers alone: no question or answer is shown to anyone here.", ""),
    ).not.toMatch(/question|answer/i);
  });
});
