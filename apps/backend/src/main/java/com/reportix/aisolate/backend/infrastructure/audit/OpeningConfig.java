package com.reportix.aisolate.backend.infrastructure.audit;

import org.springframework.context.annotation.Configuration;

/**
 * Refuses, at start, settings of the openings that are none: built with the context, so a wrong
 * value stops the backend there, and not at the first request, which it would refuse or open
 * wrongly. Each refusal names the variable an operator sets, not the property it binds.
 */
@Configuration
class OpeningConfig {

  /**
   * The most days a request may wait for a decision: a hundred years. The lapse is counted back
   * from now in the database, and much further back the instant falls before the earliest
   * PostgreSQL holds: the job would end nothing and the lists of requests would fail.
   */
  static final int MOST_LAPSE_DAYS = 36_500;

  OpeningConfig(OpeningProperties properties) {
    if (properties.approvals() != 1 && properties.approvals() != 2) {
      throw new IllegalStateException(
          "AISOLATE_AUDIT_OPENINGS_APPROVALS must be 1 or 2, and is "
              + properties.approvals()
              + ": 2 asks an approver other than the requester, 1 approves a request as it is"
              + " made, and no other number of people is asked for");
    }
    requireAtLeastOne(
        "AISOLATE_AUDIT_OPENINGS_MAX_DAYS",
        properties.maxDays(),
        "below 1 no period would be short enough to request");
    requireAtLeastOne(
        "AISOLATE_AUDIT_OPENINGS_HOURS",
        properties.hours(),
        "below 1 an approved opening would be over before it is read");
    int lapseDays = properties.lapseDays();
    if (lapseDays < 1 || lapseDays > MOST_LAPSE_DAYS) {
      throw new IllegalStateException(
          "AISOLATE_AUDIT_OPENINGS_LAPSE_DAYS must be from 1 to "
              + MOST_LAPSE_DAYS
              + ", and is "
              + lapseDays
              + ": below 1 every request would lapse before an approver sees it, and above "
              + MOST_LAPSE_DAYS
              + " the lapse would count back to an instant the database does not hold");
    }
  }

  private static void requireAtLeastOne(String variable, int value, String why) {
    if (value < 1) {
      throw new IllegalStateException(
          variable + " must be at least 1, and is " + value + ": " + why);
    }
  }
}
