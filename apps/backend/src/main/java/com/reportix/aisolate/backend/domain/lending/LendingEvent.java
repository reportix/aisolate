package com.reportix.aisolate.backend.domain.lending;

import java.time.Instant;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * One row of the lending record ({@link LendingEvents}): a change of what an airlock lends, or of
 * the models a borrowing version answers with, who caused it and when. The airlocks and versions
 * are named as they were when it was written; the record outlives them.
 *
 * @param actor whose save caused it; {@code aisolate} for the backend's own and for a change found
 *     by the schedule. On a {@code borrower_version} row it is a person of the borrowing space,
 *     whose save made the version borrow or change its model: the lending team is told the version
 *     and its model ids (section 7.3 of the lending design) and never who that is, so a developer
 *     of the lending space reads null there. The admin and the auditor read it as stored.
 * @param space the lending airlock's space
 * @param airlock the lending airlock
 * @param version the lending version when written; on {@code version_moved} the new one; on {@code
 *     withdrawn} the one the record held then
 * @param borrower the borrowing airlock with its space; null on {@code version_moved}
 * @param tools what is lent: on {@code lent}, after a {@code tools_changed}, and what was lent on
 *     {@code withdrawn}; null otherwise
 * @param toolsBefore what was lent before a {@code tools_changed}; null otherwise
 * @param versionBefore the version the lending named before a {@code version_moved}; null otherwise
 * @param borrowingVersion the borrowing airlock's version a {@code borrower_version} is about; null
 *     otherwise
 * @param models the model that answers that version, empty when none resolves; null otherwise
 * @param why on {@code withdrawn}, {@code removed}, {@code version} or {@code deleted}; null
 *     otherwise
 * @param unseen whether the developer reading has not been shown the row yet; null when not told
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LendingEvent(
    long id,
    Instant at,
    String actor,
    LendingEvents.Event event,
    String space,
    String airlock,
    String version,
    Borrower borrower,
    List<String> tools,
    List<String> toolsBefore,
    String versionBefore,
    String borrowingVersion,
    List<Model> models,
    String why,
    Boolean unseen) {

  /** The same row, naming that actor; null names nobody. */
  public LendingEvent withActor(String actor) {
    return new LendingEvent(
        id,
        at,
        actor,
        event,
        space,
        airlock,
        version,
        borrower,
        tools,
        toolsBefore,
        versionBefore,
        borrowingVersion,
        models,
        why,
        unseen);
  }

  /** The same row, telling whether the developer reading it has been shown it. */
  public LendingEvent withUnseen(Boolean unseen) {
    return new LendingEvent(
        id,
        at,
        actor,
        event,
        space,
        airlock,
        version,
        borrower,
        tools,
        toolsBefore,
        versionBefore,
        borrowingVersion,
        models,
        why,
        unseen);
  }

  /** A borrowing airlock: its space comes with it, since an id can be freed and taken elsewhere. */
  public record Borrower(String space, String airlock) {}

  /** A model as the record names it: the id the version names and what it resolved to. */
  public record Model(String id, String provider, String model) {}
}
