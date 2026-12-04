package com.reportix.aisolate.backend.infrastructure.builder;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The limits an admin bounds builders with ({@code aisolate.builder.*}, the chart's {@code
 * platform.builder.*}). Each is at least 1, or the backend does not start: 0 would refuse every
 * build and a negative value would read as no limit.
 *
 * @param maxDrafts running drafts per builder per space, those awaiting approval included
 * @param maxPublished published built versions per airlock
 * @param idleDays days without an exchange or a tool call before a draft is stopped
 * @param maxPromptChars the longest prompt a builder may write
 */
@ConfigurationProperties("aisolate.builder")
public record BuilderProperties(
    @DefaultValue("3") int maxDrafts,
    @DefaultValue("20") int maxPublished,
    @DefaultValue("7") int idleDays,
    @DefaultValue("8000") int maxPromptChars) {

  public BuilderProperties {
    requireAtLeastOne("max-drafts", maxDrafts);
    requireAtLeastOne("max-published", maxPublished);
    requireAtLeastOne("idle-days", idleDays);
    requireAtLeastOne("max-prompt-chars", maxPromptChars);
  }

  private static void requireAtLeastOne(String key, int value) {
    if (value < 1) {
      throw new IllegalArgumentException("aisolate.builder." + key + ": at least 1, not " + value);
    }
  }
}
