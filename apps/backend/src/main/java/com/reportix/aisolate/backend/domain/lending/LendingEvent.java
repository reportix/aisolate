package com.reportix.aisolate.backend.domain.lending;

import java.time.Instant;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * One row of the lending record ({@link LendingEvents}): a change of what an airlock lends, or of
 * the models a borrowing version answers with and the connectors it reaches, who caused it and
 * when. The airlocks and versions are named as they were when it was written; the record outlives
 * them.
 *
 * @param actor whose save caused it; {@code aisolate} for the backend's own and for a change found
 *     by the schedule. On a {@code borrower_version} row it is a person of the borrowing space,
 *     whose save made the version borrow or change its model or connectors: the lending team is
 *     told the version, its model ids and its connectors (section 7.3 of the lending design) and
 *     never who that is, so a developer of the lending space reads null there. The admin and the
 *     auditor read it as stored.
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
 * @param connectors the lending airlocks that lend that version a tool it lists from a connector
 *     now, by space then airlock, the entry's own lender included when it is one, so that the row
 *     is the same at every lender; empty when none, and on a row written before V14 added the
 *     column; null otherwise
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
    List<Connector> connectors,
    String why,
    Boolean unseen) {

  // The rows LendingRecord appends, each with only its event's fields, so that none breaks V11's
  // or V14's CHECKs. The id and the instant are the table's to give, and unseen is no column.

  /** An entry that lends anew: its borrower is lent {@code tools} from {@code version}. */
  static LendingEvent lent(
      String actor,
      String space,
      String airlock,
      String version,
      Borrower borrower,
      List<String> tools) {
    return new LendingEvent(
        0,
        null,
        actor,
        LendingEvents.Event.LENT,
        space,
        airlock,
        version,
        borrower,
        tools,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  /** An entry that lends other tools: {@code tools} now, {@code before} until now. */
  static LendingEvent toolsChanged(
      String actor,
      String space,
      String airlock,
      String version,
      Borrower borrower,
      List<String> tools,
      List<String> before) {
    return new LendingEvent(
        0,
        null,
        actor,
        LendingEvents.Event.TOOLS_CHANGED,
        space,
        airlock,
        version,
        borrower,
        tools,
        before,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  /** The lending airlock's block names {@code version} in place of {@code before}; no borrower. */
  static LendingEvent versionMoved(
      String actor, String space, String airlock, String version, String before) {
    return new LendingEvent(
        0,
        null,
        actor,
        LendingEvents.Event.VERSION_MOVED,
        space,
        airlock,
        version,
        null,
        null,
        null,
        before,
        null,
        null,
        null,
        null,
        null);
  }

  /**
   * An entry that lends no more: what it lent, and why ({@code removed}, {@code version} or {@code
   * deleted}).
   */
  static LendingEvent withdrawn(
      String actor,
      String space,
      String airlock,
      String version,
      Borrower borrower,
      List<String> tools,
      String why) {
    return new LendingEvent(
        0,
        null,
        actor,
        LendingEvents.Event.WITHDRAWN,
        space,
        airlock,
        version,
        borrower,
        tools,
        null,
        null,
        null,
        null,
        null,
        why,
        null);
  }

  /**
   * A version borrowing from the entry, {@code borrowingVersion}, answers with {@code models} and
   * reaches {@code connectors}.
   */
  static LendingEvent borrowerVersion(
      String actor,
      String space,
      String airlock,
      String version,
      Borrower borrower,
      String borrowingVersion,
      List<Model> models,
      List<Connector> connectors) {
    return new LendingEvent(
        0,
        null,
        actor,
        LendingEvents.Event.BORROWER_VERSION,
        space,
        airlock,
        version,
        borrower,
        null,
        null,
        null,
        borrowingVersion,
        models,
        connectors,
        null,
        null);
  }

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
        connectors,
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
        connectors,
        why,
        unseen);
  }

  /** A borrowing airlock: its space comes with it, since an id can be freed and taken elsewhere. */
  public record Borrower(String space, String airlock) {}

  /** A model as the record names it: the id the version names and what it resolved to. */
  public record Model(String id, String provider, String model) {}

  /**
   * A lending airlock that lends from a connector, an outside tool server's tools: its space comes
   * with it, as a borrower's does.
   */
  public record Connector(String space, String airlock) {}
}
