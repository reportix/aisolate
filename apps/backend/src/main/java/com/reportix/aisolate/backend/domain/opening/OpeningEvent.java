package com.reportix.aisolate.backend.domain.opening;

import com.reportix.aisolate.backend.domain.audit.AuditLine;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;

/**
 * One event of the record of openings: the canonical JSON its row stores, hashes into the chain and
 * prints to stdout, and the columns read from it. The columns are a function of the body alone, so
 * verify can tell a column changed behind the body's back.
 *
 * @param actor who acted: the e-mail as sent, else the username; null where no person did
 */
public record OpeningEvent(String body, Instant at, long openingId, Kind kind, String actor) {

  /** The events of the design, each stored by its name there. */
  public enum Kind {
    REQUESTED,
    APPROVED,
    DENIED,
    WITHDRAWN,
    LAPSED,
    CLOSED,
    EXPIRED,
    KEY_UNWRAPPED,
    READ,
    UNREADABLE;

    /** The word the column holds and the body says. */
    public String stored() {
      return name().toLowerCase(Locale.ROOT);
    }

    /** Exactly the stored word: a body that says {@code READ} says no event of the record. */
    static Kind of(String stored) {
      for (Kind kind : values()) {
        if (kind.stored().equals(stored)) return kind;
      }
      throw new IllegalArgumentException("event");
    }
  }

  /** The keys the columns are read from; an event's own fields take none of them. */
  private static final Set<String> COLUMNS = Set.of("at", "event", "opening", "actor");

  /**
   * Always six digits: the table keeps microseconds, and a SIEM that sorts the text sorts the time.
   */
  private static final DateTimeFormatter MICROS =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

  /**
   * The canonical body of the event: at (microseconds), event, opening, actor, then the event's own
   * fields.
   *
   * @param at truncated to microseconds, as the table keeps it
   * @param fields the event's own, every one of them, null where empty: texts, numbers, and lists
   *     and maps of them
   * @throws IllegalArgumentException a field named as one of the columns
   */
  public static OpeningEvent of(
      Instant at, long openingId, Kind kind, String actor, Map<String, Object> fields) {
    Instant micros = at.truncatedTo(ChronoUnit.MICROS);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("at", MICROS.format(micros));
    body.put("event", kind.stored());
    body.put("opening", openingId);
    body.put("actor", actor);
    for (Map.Entry<String, Object> field : fields.entrySet()) {
      if (COLUMNS.contains(field.getKey())) {
        throw new IllegalArgumentException(field.getKey() + ": a column, not a field");
      }
      body.put(field.getKey(), field.getValue());
    }
    return new OpeningEvent(
        AuditLine.CANONICAL.writeValueAsString(body), micros, openingId, kind, actor);
  }

  /**
   * The columns a stored body gives, for verify.
   *
   * @throws IllegalArgumentException a body that is no event's: no JSON object, or no instant, no
   *     event of the ten or no whole opening id
   */
  public static OpeningEvent fromBody(String body) {
    Object read;
    try {
      read = AuditLine.CANONICAL.readValue(body, Object.class);
    } catch (JacksonException e) {
      throw new IllegalArgumentException("not JSON");
    }
    if (!(read instanceof Map<?, ?> event)) throw new IllegalArgumentException("not a JSON object");
    if (!(event.get("at") instanceof String at)) throw new IllegalArgumentException("at");
    if (!(event.get("event") instanceof String kind)) throw new IllegalArgumentException("event");
    if (!(event.get("opening") instanceof Integer || event.get("opening") instanceof Long)) {
      throw new IllegalArgumentException("opening");
    }
    Object actor = event.get("actor");
    if (actor != null && !(actor instanceof String)) throw new IllegalArgumentException("actor");
    try {
      return new OpeningEvent(
          body,
          Instant.parse(at),
          ((Number) event.get("opening")).longValue(),
          Kind.of(kind),
          (String) actor);
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException("at");
    }
  }
}
