package com.reportix.aisolate.backend.infrastructure.audit;

import org.springframework.context.annotation.Configuration;

/**
 * Refuses, at start, settings of the openings that are none: built with the context, so a wrong
 * value stops the backend there, and not at the first request, which it would refuse or open
 * wrongly. Each refusal names the variable an operator sets, not the property it binds.
 */
@Configuration
class OpeningConfig {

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
    requireAtLeastOne(
        "AISOLATE_AUDIT_OPENINGS_LAPSE_DAYS",
        properties.lapseDays(),
        "below 1 every request would lapse before an approver sees it");
  }

  private static void requireAtLeastOne(String variable, int value, String why) {
    if (value < 1) {
      throw new IllegalStateException(
          variable + " must be at least 1, and is " + value + ": " + why);
    }
  }
}
