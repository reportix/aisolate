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
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The openings of a person's audit text: a request to read the lines sealed with one person's key
 * for a period, its decision and its end, and the reading of the requests and of their record
 * (docs/audit.md). Every step writes its row and its event in one transaction: the record holds
 * every step that happened, and none that did not.
 *
 * <p>A step on an opening holds its row's lock ({@code SELECT … FOR UPDATE}) from the read of its
 * state to its commit, so two steps at once make one and the other is told the state the first
 * left. Who may take the step is judged first (403), then the time: an opening whose lapse or
 * expiry is due is ended as such, its event written and committed, before the step is refused as
 * that state allows nothing (409).
 *
 * <p>Every end, a step's or the job's, forgets the opening's key in memory once it has committed
 * (decision 12): a read after it is refused all the same, and the key goes with its opening.
 *
 * <p>An opening is its requester's by the token's {@code sub}, and an approver is told from the
 * requester by it: a request, a step and a list of the caller's own or of what waits for them
 * refuse a token without one (403 {@code forbidden}, {@link Access#requiredSubject}) before
 * anything is written.
 *
 * <p>The auditor requests for any space, a space's developer for that space alone (decisions 6 and
 * 7). The openings' readers ({@link Access#openingsReader}) read every opening and the whole
 * record; a requester who is none of them reads their own requests and the events of their own
 * alone (decision 8).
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

  private static final String OWN_REQUEST = "an approver never decides their own request";
  private static final String NOT_YOURS = "not your opening";

  /** The roles a request is made as, as {@code requester_role} stores them (decision 6). */
  private static final String AS_AUDITOR = "auditor";

  private static final String AS_DEVELOPER = "developer";

  /** A developer's request without a space (decision 7). */
  private static final String SPACE_REQUIRED =
      "space: required: a developer requests for one of their spaces";

  /** A developer's request for a space they do not develop (decision 7). */
  private static final String NOT_THEIR_SPACE = "not a developer of this space";

  private static final char NUL = '\u0000';

  /** The states an opening ends in: none of them reads a line again. */
  private static final Set<Opening.State> ENDS =
      EnumSet.of(
          Opening.State.DENIED,
          Opening.State.WITHDRAWN,
          Opening.State.LAPSED,
          Opening.State.CLOSED,
          Opening.State.EXPIRED);

  private final OpeningRepository openings;
  private final OpeningRecord record;
  private final AuditRepository lines;
  private final PersonKeyDirectory keys;
  private final OpeningProperties properties;
  private final OpenedKeys openedKeys;
  private final Access access;
  private final TransactionOperations transactions;
  private final Clock clock;

  /**
   * A request of the caller's, the person told by the newest line sealed with the key. It is made
   * as the auditor when the caller holds the auditor's role, else as a developer (decision 6). Its
   * checks, in order: the key id's form (400); a developer's space, named (400) and one they
   * develop (403); a line that carries the key (404), any line for the auditor, one within the
   * request's space, and its airlock when named, for a developer, so a developer learns nothing of
   * the person's lines elsewhere (decision 7); then the scope, the period and the reason, every
   * problem among them in one 400. Nothing is written for a refused request. With {@code approvals}
   * 1 it is approved as it is made, both events in its one transaction (decision 6).
   *
   * @throws AuthorizationDeniedException 403, a token without a {@code sub} ({@link
   *     Access#requiredSubject}), before the form is read
   * @throws InvalidFormException 400, each problem naming its field
   * @throws AuditException 403 {@code not a developer of this space}; 404 {@code no audit line
   *     carries this key}
   */
  public OpeningDTO request(OpeningRequestDTO form) {
    String requester = access.requiredSubject();
    String keyId = form.keyId();
    if (keyId == null || !PersonKey.KEY_ID.matcher(keyId).matches()) {
      throw new InvalidFormException(
          List.of("key_id: pk_ and 16 hex digits, as a sealed line names the person's key"));
    }
    // The auditor's role decides: an auditor who also develops a space asks with an auditor's scope
    boolean asAuditor = access.auditor();
    Optional<AuditLine.Columns> found;
    if (asAuditor) {
      found = newestUnder(keyId, null, null);
    } else {
      String space = blankToNull(form.space());
      if (space == null) {
        throw new InvalidFormException(List.of(SPACE_REQUIRED));
      }
      if (!access.requestsFor(space)) {
        throw new AuditException(HttpStatus.FORBIDDEN, NOT_THEIR_SPACE);
      }
      found = newestUnder(keyId, space, blankToNull(form.airlock()));
    }
    AuditLine.Columns newest =
        found.orElseThrow(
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
            requester,
            access.actor(),
            asAuditor ? AS_AUDITOR : AS_DEVELOPER,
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

  /**
   * The request approved by the caller, an approver, open for {@code aisolate.audit.openings.hours}
   * from now.
   *
   * @param note optional; blank is none
   * @throws InvalidFormException 400 for a note that is too long or holds U+0000
   * @throws AuditException 404 {@code unknown opening}; 403 {@code an approver never decides their
   *     own request}; 409 {@code the opening is <state>} for any but a request as of now
   */
  public OpeningDTO approve(long id, String note) {
    String kept = checkedNote(note, false);
    return step(
        id,
        Who.ANOTHER,
        Opening.State.REQUESTED,
        now -> {
          Instant expires = now.plus(Duration.ofHours(properties.hours()));
          Opening approved =
              openings.approve(id, access.callerSubject(), access.actor(), now, kept, expires);
          record.append(id, OpeningEvent.Kind.APPROVED, access.actor(), note(kept));
          return approved;
        });
  }

  /**
   * The request denied by the caller, an approver: decided and ended.
   *
   * @param note required: the requester is told why
   * @throws InvalidFormException 400 for a note missing, too long or holding U+0000
   * @throws AuditException as {@link #approve}
   */
  public OpeningDTO deny(long id, String note) {
    String kept = checkedNote(note, true);
    return step(
        id,
        Who.ANOTHER,
        Opening.State.REQUESTED,
        now -> {
          Opening denied = openings.deny(id, access.callerSubject(), access.actor(), now, kept);
          record.append(id, OpeningEvent.Kind.DENIED, access.actor(), note(kept));
          return denied;
        });
  }

  /**
   * The caller's request taken back before a decision.
   *
   * @throws AuditException 404 {@code unknown opening}; 403 {@code not your opening}; 409 {@code
   *     the opening is <state>} for any but a request as of now
   */
  public OpeningDTO withdraw(long id) {
    return end(id, Opening.State.REQUESTED, Opening.State.WITHDRAWN);
  }

  /**
   * The caller's approved opening ended before its expiry: it serves nothing from now on.
   *
   * @throws AuditException 404 {@code unknown opening}; 403 {@code not your opening}; 409 {@code
   *     the opening is <state>} for any but an opening approved as of now
   */
  public OpeningDTO close(long id) {
    return end(id, Opening.State.APPROVED, Opening.State.CLOSED);
  }

  /**
   * The lapses and expiries due now, each with its event, the backend's own: no person is named. A
   * row a step or a read holds is left for the next run, so the run never waits and never stamps an
   * end with an instant read before a wait; a step that holds one ends it itself. The ended
   * openings' keys are forgotten once the ends have committed.
   *
   * @return how many openings ended
   */
  public int settleDue() {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    List<Opening> ended =
        transactions.execute(status -> {
          List<Opening> due = openings.endDue(now, lapse());
          for (Opening o : due) {
            record.append(o.id(), eventOf(o.state()), null, new HashMap<>());
          }
          return due;
        });
    ended.forEach(o -> openedKeys.forget(o.id()));
    return ended.size();
  }

  /**
   * The caller's opening, approved as of now, read under the row's shared lock in the caller's
   * transaction (Task 6's read, which writes its record in that transaction): a close or a lapse
   * committed before it is seen, a step asked after it waits for the read to commit, and the job
   * leaves the row to its next run. Nothing is written: an expiry the job has not recorded yet is
   * refused all the same, and recorded by the job or the next step.
   *
   * @throws AuditException 404 {@code unknown opening}; 403 {@code not your opening}; 409 {@code
   *     the opening is <state>}; each marks the caller's transaction for rollback
   * @throws org.springframework.transaction.IllegalTransactionStateException no transaction to
   *     join: the lock would end with its own statement
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Opening lockReadable(long id) {
    Opening row =
        openings
            .lockShared(id)
            .orElseThrow(() -> new AuditException(HttpStatus.NOT_FOUND, "unknown opening"));
    if (!row.requesterSub().equals(access.callerSubject())) {
      throw new AuditException(HttpStatus.FORBIDDEN, NOT_YOURS);
    }
    Opening.State now = row.stateAt(clock.instant(), lapse());
    if (now != Opening.State.APPROVED) {
      throw conflict(now);
    }
    return row;
  }

  /**
   * Whether the opening is approved as of now, read without a lock: for a read that kept a key
   * after its commit, to forget it when an end committed in between, whose own forgetting came
   * before there was a key to forget.
   */
  boolean approvedNow(long id) {
    return openings
        .find(id)
        .map(o -> o.stateAt(clock.instant(), lapse()) == Opening.State.APPROVED)
        .orElse(false);
  }

  /** Who may take a step: the requester alone, or anyone but them. */
  private enum Who {
    REQUESTER,
    ANOTHER;

    /** The refusal of {@code caller} on {@code row}; null when they may. */
    AuditException refusal(Opening row, String caller) {
      boolean theirs = row.requesterSub().equals(caller);
      if (this == REQUESTER && !theirs) return new AuditException(HttpStatus.FORBIDDEN, NOT_YOURS);
      if (this == ANOTHER && theirs) return new AuditException(HttpStatus.FORBIDDEN, OWN_REQUEST);
      return null;
    }
  }

  /** What a step writes, its row locked and in the state the step starts from as of {@code now}. */
  @FunctionalInterface
  private interface Step {
    Opening take(Instant now);
  }

  /**
   * The step's outcome, told after its transaction: a refusal after a lapse or an expiry was ended
   * must not roll that end back.
   *
   * @param opening the row as the step left it; null when it was refused before reading its state
   * @param at the instant the step was judged and stamped as of
   */
  private record Outcome(Opening opening, Instant at, AuditException refusal) {

    static Outcome refused(AuditException refusal) {
      return new Outcome(null, null, refusal);
    }

    /** Whether the row is left ended, by this step or by its time running out before it. */
    boolean ended() {
      return opening != null && ENDS.contains(opening.state());
    }
  }

  /**
   * {@code step} on the row, under its lock, when {@code who} may take it and the row is in {@code
   * from} as of now; the row ended first when its time ran out.
   */
  private OpeningDTO step(long id, Who who, Opening.State from, Step step) {
    // No step is taken in nobody's name, and nobody's would pass for anyone's but the requester's
    String caller = access.requiredSubject();
    Outcome outcome =
        transactions.execute(status -> {
          Optional<Opening> locked = openings.lock(id);
          // Read once the lock is held: a step that waited for a read or another step is judged
          // and stamped as of when it acts, so a time that ran out meanwhile is seen, and its end
          // never predates what the record stamped while it waited
          Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
          if (locked.isEmpty()) {
            return Outcome.refused(new AuditException(HttpStatus.NOT_FOUND, "unknown opening"));
          }
          Opening row = locked.get();
          AuditException refused = who.refusal(row, caller);
          if (refused != null) {
            return Outcome.refused(refused);
          }
          Opening.State asOfNow = row.stateAt(now, lapse());
          if (asOfNow != row.state()) {
            row = openings.end(id, row.state(), asOfNow, now);
            record.append(id, eventOf(asOfNow), null, new HashMap<>());
          }
          if (row.state() != from) {
            return new Outcome(row, now, conflict(row.state()));
          }
          return new Outcome(step.take(now), now, null);
        });
    if (outcome.ended()) {
      openedKeys.forget(id);
    }
    if (outcome.refusal() != null) {
      throw outcome.refusal();
    }
    return dto(outcome.opening(), outcome.at(), new HashMap<>());
  }

  /** The requester's own end of their opening: withdrawn or closed. */
  private OpeningDTO end(long id, Opening.State from, Opening.State to) {
    return step(
        id,
        Who.REQUESTER,
        from,
        now -> {
          Opening ended = openings.end(id, from, to, now);
          record.append(id, eventOf(to), access.actor(), new HashMap<>());
          return ended;
        });
  }

  /** The event that records the step into {@code state}: each of the seven is named as it. */
  private static OpeningEvent.Kind eventOf(Opening.State state) {
    return OpeningEvent.Kind.valueOf(state.name());
  }

  /**
   * A decision's note as the row and the record keep it: as written, a blank one none.
   *
   * @throws InvalidFormException its problem
   */
  private static String checkedNote(String note, boolean required) {
    String problem = textProblem("note", note, required);
    if (problem != null) {
      throw new InvalidFormException(List.of(problem));
    }
    return blankToNull(note);
  }

  /** The refusal of a step or a read on an opening in {@code state}: one wording for both. */
  static AuditException conflict(Opening.State state) {
    return new AuditException(HttpStatus.CONFLICT, "the opening is " + state.stored());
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
   * @param limit 1 to {@value #MAX_PAGE}, as sent: read here, after the endpoint's role
   * @throws AuditException 400 naming the parameter that is none of its words
   * @throws AuthorizationDeniedException 403 for {@code mine} and {@code waiting}, a token without
   *     a {@code sub} ({@link Access#requiredSubject}); for {@code waiting} and {@code all}, a
   *     caller who reads no opening but their own (decision 8)
   */
  public OpeningsPage list(String view, String state, String cursor, String limit) {
    View shown = view(view);
    if (shown != View.MINE && !access.openingsReader()) {
      throw new AuthorizationDeniedException(
          "a requester who reads no opening but their own lists their own alone");
    }
    // Whose requests are the caller's, and which are not, is told by the sub alone
    String caller = shown == View.ALL ? access.callerSubject() : access.requiredSubject();
    Opening.State asked = blankToNull(state) == null ? null : state(state);
    String limitRule = "1 to " + MAX_PAGE;
    Long most = number("limit", limit, limitRule);
    if (most == null || most < 1 || most > MAX_PAGE) throw invalid("limit: " + limitRule);
    int pageSize = most.intValue();
    Long before = number("cursor", cursor, "not one this API gave");
    // What waits is in the state requested as of now: any other state asked holds none of it
    if (shown == View.WAITING && asked != null && asked != Opening.State.REQUESTED) {
      return new OpeningsPage(List.of(), null);
    }
    Instant now = clock.instant();
    Opening.State stateNow = shown == View.WAITING ? Opening.State.REQUESTED : asked;
    OpeningRepository.Filter filter =
        new OpeningRepository.Filter(
            shown == View.MINE ? caller : null,
            shown == View.WAITING ? caller : null,
            stateNow,
            now,
            lapse());
    List<Opening> rows = openings.list(filter, before, pageSize + 1);
    boolean more = rows.size() > pageSize;
    List<Opening> page = more ? rows.subList(0, pageSize) : rows;
    Map<String, String> subjects = new HashMap<>();
    return new OpeningsPage(
        page.stream().map(o -> dto(o, now, subjects)).toList(),
        more ? String.valueOf(page.getLast().id()) : null);
  }

  /**
   * @throws AuditException 404 {@code unknown opening}; 403 {@code not your opening} to a caller
   *     who reads no opening but their own
   */
  public OpeningDTO get(long id) {
    return dto(readable(id), clock.instant(), new HashMap<>());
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
   * @throws AuditException 400 for a parameter that is no id, 404 {@code unknown opening}, 403
   *     {@code not your opening} to a caller who reads no opening but their own
   * @throws AuthorizationDeniedException 403 for every opening's, to that caller
   */
  public EventsPage events(String opening, String before) {
    Long id = number("opening", opening, "an opening's id");
    Long older = number("before", before, "not one this API gave");
    if (id != null) {
      readable(id);
    } else if (!access.openingsReader()) {
      throw new AuthorizationDeniedException(
          "a requester who reads no opening but their own reads the events of their own alone");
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
    LocalDate date;
    try {
      date = LocalDate.parse(value);
    } catch (DateTimeParseException e) {
      errors.add(field + ": a date, yyyy-MM-dd (2026-10-16)");
      return null;
    }
    // The parser takes years PostgreSQL's date cannot store, which would fail at the INSERT
    if (date.getYear() < 1 || date.getYear() > 9999) {
      errors.add(field + ": a date from 0001-01-01 to 9999-12-31");
      return null;
    }
    return date;
  }

  /**
   * The newest line under the key within the scope, read as the audit trail's writer as every read
   * of it is.
   *
   * @param space null for every space
   * @param airlock null for every airlock of the space
   */
  private Optional<AuditLine.Columns> newestUnder(String keyId, String space, String airlock) {
    return transactions
        .execute(status -> {
          lines.becomeWriter();
          return lines.newestUnderKey(keyId, space, airlock);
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
   * The opening, which the caller reads: any, for the openings' readers; their own, by the token's
   * {@code sub}, for a requester who is none of them (decision 8). An id that is none is told as
   * the read within an opening and a step tell it.
   *
   * @throws AuditException 404 {@code unknown opening}; 403 {@code not your opening}
   */
  private Opening readable(long id) {
    Opening opening = find(id);
    if (!access.openingsReader() && !opening.requesterSub().equals(access.requiredSubject())) {
      throw new AuditException(HttpStatus.FORBIDDEN, NOT_YOURS);
    }
    return opening;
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

  /**
   * An opening's id as a path names it, read here after the endpoint's role, so a caller the role
   * refuses is told 403 whatever the path holds.
   *
   * @throws AuditException 400 {@code id: an opening's id}
   */
  public static long id(String value) {
    Long id = number("id", value, "an opening's id");
    if (id == null) throw invalid("id: an opening's id");
    return id;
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
