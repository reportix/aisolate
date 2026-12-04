package com.reportix.aisolate.backend.domain.opening;

import java.time.Instant;
import java.time.LocalDate;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * An opening as its readers see it (docs/api.md). Subjects stay in the table: who requested and who
 * decided are named as a record names a person.
 *
 * @param subject the person's subject in the key directory, which a grant of their key names; null
 *     when the directory holds no row for the key
 * @param state as of now ({@link Opening#stateAt}), by its stored word
 * @param mine whether the caller requested it, told by their token's {@code sub}
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OpeningDTO(
    long id,
    String keyId,
    String subject,
    String user,
    String client,
    LocalDate from,
    LocalDate to,
    String space,
    String airlock,
    String reason,
    String requester,
    String requesterRole,
    String state,
    Instant requestedAt,
    String decidedBy,
    Instant decidedAt,
    String note,
    Instant expiresAt,
    Instant endedAt,
    boolean mine) {

  static OpeningDTO of(Opening o, String subject, Opening.State stateNow, boolean mine) {
    return new OpeningDTO(
        o.id(),
        o.keyId(),
        subject,
        o.user(),
        o.client(),
        o.from(),
        o.to(),
        o.space(),
        o.airlock(),
        o.reason(),
        o.requester(),
        o.requesterRole(),
        stateNow.stored(),
        o.requestedAt(),
        o.decidedBy(),
        o.decidedAt(),
        o.note(),
        o.expiresAt(),
        o.endedAt(),
        mine);
  }
}
