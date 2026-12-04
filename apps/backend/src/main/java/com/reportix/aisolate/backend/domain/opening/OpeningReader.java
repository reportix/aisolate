package com.reportix.aisolate.backend.domain.opening;

import com.reportix.aisolate.backend.domain.audit.AuditException;
import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.audit.AuditService;
import com.reportix.aisolate.backend.domain.personkey.PersonKey;
import com.reportix.aisolate.backend.domain.personkey.PersonKeyDirectory;
import com.reportix.aisolate.backend.infrastructure.crypto.AuditTextOpener;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.security.GeneralSecurityException;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads a person's lines within an opening (docs/audit.md): the text of the lines it covers, served
 * to its requester alone, while it is open, and never without its record. Every other line is left
 * as it is, sealed.
 *
 * <p>No message here, logged or answered, carries a line's text or a key: the opener's refusals say
 * which part, and the record's events say how many lines and which ids.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpeningReader {

  private static final String WAITING = "waiting for the key service";
  private static final String NO_RECORD = "the record cannot be written";

  /** The reason of an {@code unreadable} event for one line that did not open. */
  private static final String LINE = "line";

  /** The reason of an {@code unreadable} event when the directory has no audit key of that id. */
  private static final String NO_KEY = "no_key";

  private final OpeningService openings;
  private final OpeningRecord record;
  private final OpenedKeys keys;
  private final PersonKeyDirectory directory;
  private final AuditService audit;
  private final Access access;
  private final TransactionOperations transactions;
  private final Clock clock;

  /**
   * The person's key for one read: one kept from an earlier read, one unwrapped for this read from
   * its row ({@code unwrappedFrom}, the instant before the unwrap {@code unwrappedAt}), or none,
   * for the reason an {@code unreadable} event gives.
   */
  private record Held(
      RSAPrivateKey key, PersonKey unwrappedFrom, Instant unwrappedAt, String unreadable) {

    static Held kept(RSAPrivateKey key) {
      return new Held(key, null, null, null);
    }

    static Held none(String reason) {
      return new Held(null, null, null, reason);
    }

    boolean fresh() {
      return unwrappedFrom != null;
    }
  }

  /**
   * The covered lines among rows (bodies given or fetched), by id; the others are absent. Records
   * key_unwrapped, unreadable and read before it answers. In this order:
   *
   * <ol>
   *   <li>the opening as of now: the caller's, approved and not ended;
   *   <li>the rows it covers; none, and the answer is empty, with no key unwrapped and no event;
   *   <li>the person's key: kept from an earlier read, else unwrapped, outside any transaction;
   *   <li>each covered line opened whole, or unreadable;
   *   <li>one transaction: the opening under its shared lock, then the events; refused there by an
   *       end (409), a fresh unwrap is recorded alone in a transaction of its own;
   *   <li>after the commit, a freshly unwrapped key kept.
   * </ol>
   *
   * @throws org.springframework.security.authorization.AuthorizationDeniedException 403 {@code
   *     forbidden} first, a token without a {@code sub}: no opening can be told to be its
   *     requester's ({@link Access#requiredSubject})
   * @throws AuditException decision 10's statuses: 404 {@code unknown opening}, 403 {@code not your
   *     opening}, 409 {@code the opening is <state>}; 503 {@code waiting for the key service},
   *     nothing served or recorded; 503 {@code the record cannot be written}, nothing served and
   *     the key not kept
   * @throws IllegalStateException inside a transaction: the record would commit with the caller,
   *     after the key was kept and the text handed back
   */
  public Map<Long, Opened> read(long openingId, List<AuditRepository.Row> rows) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException(
          "a read within an opening is not made inside a transaction: its record must commit"
              + " before its key is kept and its text served, and its key is unwrapped outside"
              + " any");
    }
    access.requiredSubject();
    Opening opening = transactions.execute(status -> openings.lockReadable(openingId));
    List<AuditRepository.Row> covered =
        rows.stream().filter(row -> opening.covers(row.columns())).toList();
    if (covered.isEmpty()) {
      return Map.of();
    }
    Map<Long, String> bodies = bodies(covered);
    Held held = key(opening);
    Map<Long, Opened> opened = new LinkedHashMap<>();
    for (AuditRepository.Row row : covered) {
      opened.put(
          row.id(),
          held.key() == null ? Opened.UNREADABLE : open(bodies.get(row.id()), held.key()));
    }
    record(openingId, held, opened);
    if (held.fresh()) {
      keys.keep(openingId, held.key(), held.unwrappedAt(), opening.expiresAt());
      // An end that committed after this read's commit and before this keep forgot the key
      // before there was one: the opening is looked at again, now the key is there to forget
      if (!openings.approvedNow(openingId)) {
        keys.forget(openingId);
      }
    }
    return opened;
  }

  /** The covered rows' bodies by id: a page's rows come without them. */
  private Map<Long, String> bodies(List<AuditRepository.Row> covered) {
    Map<Long, String> bodies = new HashMap<>();
    List<Long> missing =
        covered.stream().filter(r -> r.body() == null).map(AuditRepository.Row::id).toList();
    if (!missing.isEmpty()) {
      bodies.putAll(audit.bodies(missing));
    }
    covered.stream().filter(r -> r.body() != null).forEach(r -> bodies.put(r.id(), r.body()));
    return bodies;
  }

  /**
   * The person's key, kept or unwrapped. A key that does not open makes every covered line
   * unreadable (decision 11); a key service that cannot serve now refuses the read.
   *
   * @throws AuditException 503 {@code waiting for the key service}
   */
  private Held key(Opening opening) {
    Optional<RSAPrivateKey> kept = keys.get(opening.id());
    if (kept.isPresent()) {
      return Held.kept(kept.get());
    }
    // the directory finds a key of this id whatever its purpose: only an audit key opens a line
    Optional<PersonKey> row =
        directory
            .findByKeyId(opening.keyId())
            .filter(key -> key.purpose() == KeyPurpose.AUDIT_TEXT);
    if (row.isEmpty()) {
      return Held.none(NO_KEY);
    }
    // read before the unwrap: the five minutes the key is kept count from it
    Instant unwrappedAt = clock.instant();
    byte[] pkcs8;
    try {
      pkcs8 = directory.unwrap(row.get());
    } catch (KeyServiceUnavailableException e) {
      // its message names the service's state, never a key
      log.warn("opening {}: the key service cannot serve now: {}", opening.id(), e.getMessage());
      throw new AuditException(HttpStatus.SERVICE_UNAVAILABLE, WAITING);
    } catch (KeyUnreadableException e) {
      return Held.none(e.reason().name().toLowerCase(Locale.ROOT));
    }
    try {
      return new Held(AuditTextOpener.privateKey(pkcs8), row.get(), unwrappedAt, null);
    } catch (IllegalArgumentException notAKey) {
      // what opened under the master key is no audit key: as damaged as a row whose tag fails
      return Held.none(KeyUnreadableException.Reason.DAMAGED.name().toLowerCase(Locale.ROOT));
    } finally {
      Arrays.fill(pkcs8, (byte) 0);
    }
  }

  /** The line's text opened whole, or unreadable: never a part of it. */
  private static Opened open(String body, RSAPrivateKey key) {
    // a month retention dropped since the page was read: there is no line left to open
    if (body == null) {
      return Opened.UNREADABLE;
    }
    // exact decimals, as the line was written: a grounding's figures are served as sealed
    JsonNode line = AuditLine.CANONICAL.readTree(body);
    try {
      Map<String, JsonNode> parts = AuditTextOpener.open(line, key);
      ObjectNode clear = AuditTextOpener.clear(line, parts);
      return Opened.of(parts, line.path("sealed").path("parts").path("tools").size(), clear);
    } catch (GeneralSecurityException | IllegalArgumentException doesNotOpen) {
      return Opened.UNREADABLE;
    }
  }

  /**
   * The read's events, in one transaction that first takes the opening's shared lock: a close or a
   * lapse committed since the read's first look is seen, and one asked now waits for the commit.
   * The read is judged again as of the instant the record stamps its last event, so none of the
   * events that serve a read is stamped at or after the opening's expiry, nor after an end the job
   * records: the job leaves a row this transaction holds for its next run. The lone key_unwrapped
   * of a read refused here is the exception: written after the refusal, it may be stamped at or
   * after the expiry, and follow the closed or expired event that ended the opening.
   *
   * @throws AuditException the lock's refusals, as they are; 409 {@code the opening is expired}
   *     when its time ran out before the record was stamped; 503 {@code the record cannot be
   *     written} for any other failure. A 409 after a fresh unwrap first records that unwrap alone
   */
  private void record(long openingId, Held held, Map<Long, Opened> opened) {
    try {
      transactions.executeWithoutResult(status -> {
        Opening locked = openings.lockReadable(openingId);
        String actor = access.actor();
        OpeningEvent last = null;
        if (held.fresh()) {
          last = record.append(openingId, OpeningEvent.Kind.KEY_UNWRAPPED, actor, unwrapped(held));
        }
        if (held.unreadable() != null) {
          last =
              record.append(
                  openingId,
                  OpeningEvent.Kind.UNREADABLE,
                  actor,
                  unreadable(held.unreadable(), "lines", opened.size()));
        } else {
          for (Map.Entry<Long, Opened> line : opened.entrySet()) {
            if (!line.getValue().isOpened()) {
              last =
                  record.append(
                      openingId,
                      OpeningEvent.Kind.UNREADABLE,
                      actor,
                      unreadable(LINE, "line_id", line.getKey()));
            }
          }
        }
        List<Long> served =
            opened.entrySet().stream()
                .filter(line -> line.getValue().isOpened())
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
        if (!served.isEmpty()) {
          last = record.append(openingId, OpeningEvent.Kind.READ, actor, read(served));
        }
        if (last != null && !last.at().isBefore(locked.expiresAt())) {
          throw OpeningService.conflict(Opening.State.EXPIRED);
        }
      });
    } catch (AuditException refused) {
      if (held.fresh() && refused.getStatus() == HttpStatus.CONFLICT) {
        unwrappedAlone(openingId, held);
      }
      throw refused;
    } catch (RuntimeException failed) {
      // the events carry counts and ids alone, so nothing of a line can be in what failed
      log.warn("opening {}: the record cannot be written, nothing is served", openingId, failed);
      throw new AuditException(HttpStatus.SERVICE_UNAVAILABLE, NO_RECORD);
    }
  }

  /**
   * The key_unwrapped event of a read refused at its record by an end (409), in a transaction of
   * its own: nothing is served and the key is not kept, but the unwrap happened, and a key
   * service's own log shows it, so the record shows it too. Neither read nor unreadable goes with
   * it: no line was served or answered. One that cannot be written leaves the read's refusal as it
   * is.
   */
  private void unwrappedAlone(long openingId, Held held) {
    try {
      transactions.executeWithoutResult(status ->
          record.append(
              openingId, OpeningEvent.Kind.KEY_UNWRAPPED, access.actor(), unwrapped(held)));
    } catch (RuntimeException failed) {
      log.warn(
          "opening {}: the key's unwrap cannot be recorded, nothing is served", openingId, failed);
    }
  }

  /** Every field of key_unwrapped: who wrapped the key that opened. */
  private static Map<String, Object> unwrapped(Held held) {
    Map<String, Object> fields = new HashMap<>();
    fields.put("provider", held.unwrappedFrom().provider());
    fields.put("master_key_ref", held.unwrappedFrom().masterKeyRef());
    return fields;
  }

  /** Every field of unreadable: its reason, and the line, or how many lines the key left closed. */
  private static Map<String, Object> unreadable(String reason, String field, long value) {
    Map<String, Object> fields = new HashMap<>();
    fields.put("reason", reason);
    fields.put(field, value);
    return fields;
  }

  /**
   * Every field of read: how many lines were served with their text, the lowest id, the highest.
   */
  private static Map<String, Object> read(List<Long> served) {
    Map<String, Object> fields = new HashMap<>();
    fields.put("lines", served.size());
    fields.put("first_id", served.getFirst());
    fields.put("last_id", served.getLast());
    return fields;
  }
}
