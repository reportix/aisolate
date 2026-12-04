package com.reportix.aisolate.backend.domain.opening;

import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import com.reportix.aisolate.backend.domain.audit.AuditException;
import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.personkey.PersonKey;
import com.reportix.aisolate.backend.domain.personkey.PersonKeyDirectory;
import com.reportix.aisolate.backend.infrastructure.audit.OpeningProperties;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import com.reportix.aisolate.config.Names;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The openings of a person's audit text: a request to read the lines sealed with one person's key
 * for a period, and the reading of the requests and of their record (docs/audit.md). Every step
 * writes its row and its event in one transaction: the record holds every step that happened, and
 * none that did not.
 */
@Service
@RequiredArgsConstructor
public class OpeningService {

  /** The most openings one page lists. */
  static final int MAX_PAGE = 200;

  /** The most characters a reason or a note holds, as a builder's note. */
  static final int MOST_TEXT_CHARS = 2000;

  /** What the approval says where nobody but the requester was asked (decision 6). */
  static final String AT_ONCE = "this install opens a request without a second person";

  /** Who requests in this release: the auditor (plan G adds a space's developers). */
  private static final String AUDITOR = "auditor";

  private static final char NUL = '\u0000';

  private final OpeningRepository openings;
  private final OpeningRecord record;
  private final AuditRepository lines;
  private final PersonKeyDirectory keys;
  private final OpeningProperties properties;
  private final Access access;
  private final TransactionOperations transactions;
  private final Clock clock;

  /**
   * A request of the caller's, the person told by the newest line sealed with the key. Its checks,
   * in decision 17's order: the key id's form (400), a line that carries it (404), then the scope,
   * the period and the reason, every problem among them in one 400. With {@code approvals} 1 it is
   * approved as it is made, both events in its one transaction (decision 6).
   *
   * @throws InvalidFormException 400, each problem naming its field
   * @throws AuditException 404 {@code no audit line carries this key}
   */
  public OpeningDTO request(OpeningRequestDTO form) {
    String keyId = form.keyId();
    if (keyId == null || !PersonKey.KEY_ID.matcher(keyId).matches()) {
      throw new InvalidFormException(
          List.of("key_id: pk_ and 16 hex digits, as a sealed line names the person's key"));
    }
    AuditLine.Columns newest =
        newestUnder(keyId)
            .orElseThrow(
                () -> new AuditException(HttpStatus.NOT_FOUND, "no audit line carries this key"));
    Checked checked = check(form);
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Opening asked =
        new Opening(
            0,
            keyId,
            newest.user(),
            newest.client(),
            checked.from(),
            checked.to(),
            checked.space(),
            checked.airlock(),
            checked.reason(),
            access.callerSubject(),
            access.actor(),
            AUDITOR,
            Opening.State.REQUESTED,
            now,
            null,
            null,
            null,
            null,
            null,
            null);
    Opening stored =
        transactions.execute(status -> {
          Opening row = openings.insert(asked);
          record.append(row.id(), OpeningEvent.Kind.REQUESTED, row.requester(), requested(row));
          if (properties.approvals() == 1) {
            Instant expires = now.plus(Duration.ofHours(properties.hours()));
            row = openings.approve(row.id(), null, null, now, AT_ONCE, expires);
            record.append(row.id(), OpeningEvent.Kind.APPROVED, null, note(AT_ONCE));
          }
          return row;
        });
    return dto(stored, now, new HashMap<>());
  }

  private enum View {
    MINE,
    WAITING,
    ALL
  }

  /**
   * A page of openings, newest first, each in its state as of now.
   *
   * @param view {@code mine}: the caller's requests; {@code waiting}: the requests awaiting a
   *     decision as of now that are not the caller's, which they could decide; {@code all}
   * @param state only those in this state as of now; null for every state
   * @param cursor a page's {@code next_cursor}; null for the first page
   * @param limit 1 to {@value #MAX_PAGE}
   * @throws AuditException 400 naming the parameter that is none of its words
   */
  public OpeningsPage list(String view, String state, String cursor, int limit) {
    View shown = view(view);
    Opening.State asked = blankToNull(state) == null ? null : state(state);
    if (limit < 1 || limit > MAX_PAGE) throw invalid("limit: 1 to " + MAX_PAGE);
    Long before = number("cursor", cursor, "not one this API gave");
    // What waits is in the state requested as of now: any other state asked holds none of it
    if (shown == View.WAITING && asked != null && asked != Opening.State.REQUESTED) {
      return new OpeningsPage(List.of(), null);
    }
    String caller = access.callerSubject();
    Instant now = clock.instant();
    Opening.State stateNow = shown == View.WAITING ? Opening.State.REQUESTED : asked;
    OpeningRepository.Filter filter =
        new OpeningRepository.Filter(
            shown == View.MINE ? caller : null,
            shown == View.WAITING ? caller : null,
            stateNow,
            now,
            lapse());
    List<Opening> rows = openings.list(filter, before, limit + 1);
    boolean more = rows.size() > limit;
    List<Opening> page = more ? rows.subList(0, limit) : rows;
    Map<String, String> subjects = new HashMap<>();
    return new OpeningsPage(
        page.stream().map(o -> dto(o, now, subjects)).toList(),
        more ? String.valueOf(page.getLast().id()) : null);
  }

  /**
   * @throws AuditException 404 {@code unknown opening}
   */
  public OpeningDTO get(long id) {
    return dto(find(id), clock.instant(), new HashMap<>());
  }

  /**
   * A page of the record, newest first.
   *
   * @param nextCursor what the next page is asked with as {@code before}; null on the last
   */
  public record EventsPage(List<OpeningRecord.Entry> events, String nextCursor) {}

  /**
   * The record of one opening, or of every one, newest first, {@link OpeningRecord#PAGE} at most.
   *
   * @param opening its id; null for every opening's
   * @param before an id: only the events before it; null for the newest
   * @throws AuditException 400 for a parameter that is no id, 404 {@code unknown opening}
   */
  public EventsPage events(String opening, String before) {
    Long id = number("opening", opening, "an opening's id");
    Long older = number("before", before, "not one this API gave");
    if (id != null) {
      find(id);
    }
    List<OpeningRecord.Entry> entries = record.list(id, older);
    // A full page may have more behind it; the next one says whether it had
    String next =
        entries.size() == OpeningRecord.PAGE ? String.valueOf(entries.getLast().id()) : null;
    return new EventsPage(entries, next);
  }

  /** The record's chain walked again, as the audit trail's verify. */
  public OpeningRecord.Verification verify() {
    return record.verify();
  }

  /**
   * A reason or a note as the row and the record keep it: as written, a blank one is none.
   *
   * @param field its name, as the problem says it
   * @param required a request's reason, a refusal's note
   * @return the problem; null for none
   */
  static String textProblem(String field, String text, boolean required) {
    if (text == null || text.isBlank()) {
      return required ? field + ": required" : null;
    }
    // In characters, as a builder's note is measured: a script of two chars a character counts one
    int length = text.codePointCount(0, text.length());
    if (length > MOST_TEXT_CHARS) {
      return field + ": at most " + MOST_TEXT_CHARS + " characters, not " + length;
    }
    if (text.indexOf(NUL) >= 0) {
      return String.format(
          "%s: holds U+%04X, a character AIsolate does not take: remove it", field, (int) NUL);
    }
    return null;
  }

  /** What a request names besides its key, once checked. */
  private record Checked(
      LocalDate from, LocalDate to, String space, String airlock, String reason) {}

  /**
   * The scope, the period and the reason. A space and an airlock are not looked for among the
   * spaces: a scope that holds no line opens nothing. Their form is checked, as their ids have one.
   */
  private Checked check(OpeningRequestDTO form) {
    List<String> errors = new ArrayList<>();
    String space = blankToNull(form.space());
    String airlock = blankToNull(form.airlock());
    if (space != null && !Names.SLUG.matcher(space).matches()) {
      errors.add("space: a space's id: " + Names.SLUG_RULE);
    }
    if (airlock != null && space == null) {
      errors.add("airlock: only with its space");
    } else if (airlock != null && !Names.SLUG.matcher(airlock).matches()) {
      errors.add("airlock: an airlock's id: " + Names.SLUG_RULE);
    }
    LocalDate from = date("from", form.from(), errors);
    LocalDate to = date("to", form.to(), errors);
    if (from != null && to != null) {
      long days = ChronoUnit.DAYS.between(from, to) + 1;
      if (to.isBefore(from)) {
        errors.add("to: not before from");
      } else if (days > properties.maxDays()) {
        errors.add(
            "to: a period holds at most "
                + properties.maxDays()
                + " days, from and to both counted, not "
                + days);
      }
    }
    String reasonProblem = textProblem("reason", form.reason(), true);
    if (reasonProblem != null) {
      errors.add(reasonProblem);
    }
    if (!errors.isEmpty()) {
      throw new InvalidFormException(errors);
    }
    return new Checked(from, to, space, airlock, form.reason());
  }

  private static LocalDate date(String field, String value, List<String> errors) {
    if (blankToNull(value) == null) {
      errors.add(field + ": required, a date (2026-10-16)");
      return null;
    }
    try {
      return LocalDate.parse(value);
    } catch (DateTimeParseException e) {
      errors.add(field + ": a date, yyyy-MM-dd (2026-10-16)");
      return null;
    }
  }

  /** The newest line under the key, read as the audit trail's writer as every read of it is. */
  private Optional<AuditLine.Columns> newestUnder(String keyId) {
    return transactions
        .execute(status -> {
          lines.becomeWriter();
          return lines.newestUnderKey(keyId);
        })
        .map(AuditRepository.Row::columns);
  }

  /** Every field of the requested event, null where empty. */
  private static Map<String, Object> requested(Opening o) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("role", o.requesterRole());
    fields.put("key_id", o.keyId());
    fields.put("user", o.user());
    fields.put("client", o.client());
    fields.put("from", o.from().toString());
    fields.put("to", o.to().toString());
    fields.put("space", o.space());
    fields.put("airlock", o.airlock());
    fields.put("reason", o.reason());
    return fields;
  }

  /** The approved event's and the denied event's one field. */
  private static Map<String, Object> note(String note) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("note", note);
    return fields;
  }

  private Opening find(long id) {
    return openings
        .find(id)
        .orElseThrow(() -> new AuditException(HttpStatus.NOT_FOUND, "unknown opening"));
  }

  /**
   * The opening as its readers see it, as of {@code now}.
   *
   * @param subjects the key directory's answers this answer has had, by key id: a page asks once a
   *     person
   */
  private OpeningDTO dto(Opening o, Instant now, Map<String, String> subjects) {
    if (!subjects.containsKey(o.keyId())) {
      subjects.put(o.keyId(), keys.findByKeyId(o.keyId()).map(PersonKey::subject).orElse(null));
    }
    return OpeningDTO.of(
        o,
        subjects.get(o.keyId()),
        o.stateAt(now, lapse()),
        o.requesterSub().equals(access.callerSubject()));
  }

  private Duration lapse() {
    return Duration.ofDays(properties.lapseDays());
  }

  private static View view(String view) {
    for (View v : View.values()) {
      if (v.name().toLowerCase(Locale.ROOT).equals(view)) return v;
    }
    throw invalid("view: mine, waiting or all");
  }

  private static Opening.State state(String state) {
    try {
      return Opening.State.of(state);
    } catch (IllegalArgumentException e) {
      throw invalid(
          "state: "
              + Arrays.stream(Opening.State.values())
                  .map(Opening.State::stored)
                  .collect(Collectors.joining(", ")));
    }
  }

  private static Long number(String name, String value, String what) {
    if (blankToNull(value) == null) return null;
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException e) {
      throw invalid(name + ": " + what);
    }
  }

  private static AuditException invalid(String detail) {
    return new AuditException(HttpStatus.BAD_REQUEST, detail);
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s;
  }
}
