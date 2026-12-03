package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * What a built version's exchanges came to, as its builder reads it: numbers alone. What was asked,
 * what was answered and who asked are the askers' and the audit's, so none of them is a field here.
 *
 * @param exchanges the exchanges it answered; a request it refused is none
 * @param dontKnow those that ended in "I don't know"
 * @param verifications the verdicts its verifiers gave on those answers
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CountsDTO(long exchanges, long dontKnow, Verifications verifications) {

  /** How many verdicts of each kind the verifiers gave, every verifier of every exchange. */
  public record Verifications(long pass, long warn, long fail) {}

  static CountsDTO of(AuditRepository.Counts counts) {
    return new CountsDTO(
        counts.exchanges(),
        counts.dontKnow(),
        new Verifications(counts.pass(), counts.warn(), counts.fail()));
  }
}
