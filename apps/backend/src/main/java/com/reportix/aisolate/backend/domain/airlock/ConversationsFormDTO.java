package com.reportix.aisolate.backend.domain.airlock;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * What an airlock keeps of conversations, as its form says it: whether it keeps each person's
 * earlier questions, and for how many days, null for the install's. Only {@code keep: true} keeps.
 * JSON: {@code {"keep": true, "retention_days": 30}}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ConversationsFormDTO(boolean keep, Integer retentionDays) {

  /** Keeps none: what an airlock saved before the setting reads, and a form that leaves it out. */
  public static final ConversationsFormDTO OFF = new ConversationsFormDTO(false, null);
}
