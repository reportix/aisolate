package com.reportix.aisolate.backend.domain.builder;

import java.time.Instant;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * One row of the record: a step of a version, who took it and when. The space, the airlock and the
 * version are named as they were when the step was taken; the record outlives all three.
 *
 * @param actor who took the step; {@code aisolate} for the backend's own
 * @param builtBy the version's builder; null on a developer's version, opened or closed
 * @param note what the step carries: the version it was built from, a request's or a refusal's
 *     note, why a version is Invalid, how long a draft was idle; null when it carries nothing
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record VersionEvent(
    long id,
    Instant at,
    String actor,
    VersionEvents.Action action,
    String space,
    String airlock,
    String version,
    String builtBy,
    String note) {}
