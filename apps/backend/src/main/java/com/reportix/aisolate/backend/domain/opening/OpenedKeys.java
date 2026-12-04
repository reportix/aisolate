package com.reportix.aisolate.backend.domain.opening;

import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;

/**
 * A person's private key per opening, in memory, until five minutes after its unwrap or the
 * opening's expiry, whichever comes first, or until the opening ends otherwise; a restart keeps
 * none (decision 12). Never written anywhere, never logged. Two openings of one person each hold
 * the key they unwrapped, under their own id, so each unwrap is on its own opening's record.
 *
 * <p>The JDK's RSA private key cannot be destroyed: dropping the last reference is all that ends
 * it. The map's entry is that reference, and the only one: the scheduled removal holds a token of
 * its keeping, never the key, so a key forgotten at its opening's end is held by nothing here.
 */
@Component
public class OpenedKeys {

  /** How long a key is kept after its unwrap: the design's five minutes. */
  public static final Duration KEPT = Duration.ofMinutes(5);

  private final Map<Long, Kept> keys = new ConcurrentHashMap<>();
  private final TaskScheduler scheduler;
  private final Clock clock;

  /**
   * One keeping of a key, compared by identity, and no record: its text would name the key. The
   * removal of an earlier keeping never takes a later one, though the key and the instant be the
   * same, as each has a token of its own.
   */
  private static final class Kept {

    private final RSAPrivateKey key;
    private final Instant until;
    private final Object token;

    Kept(RSAPrivateKey key, Instant until, Object token) {
      this.key = key;
      this.until = until;
      this.token = token;
    }
  }

  public OpenedKeys(TaskScheduler scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * The opening's key while it is kept. One whose time has come is never handed out, whether or not
   * its removal has run yet.
   */
  public Optional<RSAPrivateKey> get(long openingId) {
    Kept kept = keys.get(openingId);
    if (kept == null) {
      return Optional.empty();
    }
    if (!clock.instant().isBefore(kept.until)) {
      keys.remove(openingId, kept);
      return Optional.empty();
    }
    return Optional.of(kept.key);
  }

  /**
   * Keeps the key, in place of any the opening held, until the earlier of {@link #KEPT} after its
   * unwrap and the opening's expiry, and has the scheduler remove it exactly then, or at once when
   * that is past. Only once the read's {@code key_unwrapped} event has committed.
   *
   * @param unwrappedAt the instant read just before the key was unwrapped: the five minutes count
   *     from there, not from the commit that came after
   * @param expiresAt the opening's expiry: the key goes with it, whether or not the job has
   *     recorded it yet
   * @throws org.springframework.core.task.TaskRejectedException the scheduler refuses the removal:
   *     the key is not kept
   */
  public void keep(long openingId, RSAPrivateKey key, Instant unwrappedAt, Instant expiresAt) {
    Instant fiveMinutes = unwrappedAt.plus(KEPT);
    Instant until = expiresAt.isBefore(fiveMinutes) ? expiresAt : fiveMinutes;
    Object token = new Object();
    // Kept first, then its removal scheduled: an until already past (an unwrap that took the five
    // minutes, an expiry passed meanwhile) has the scheduler run the removal at once, on another
    // thread, and it must find the keeping there to take. A scheduler that refuses leaves nothing
    // kept: a keeping without its removal would outlive its bound until the next read of it.
    keys.put(openingId, new Kept(key, until, token));
    try {
      // the removal holds the token alone: holding the keeping, it would hold the key, which a
      // forget at the opening's end would then leave reachable from the scheduler's queue
      scheduler.schedule(() -> remove(openingId, token), until);
    } catch (RuntimeException refused) {
      remove(openingId, token);
      throw refused;
    }
  }

  /** The keeping of this token, when it is still the opening's: never a later one. */
  private void remove(long openingId, Object token) {
    keys.computeIfPresent(openingId, (id, kept) -> kept.token == token ? null : kept);
  }

  /** The opening ended: its key goes now, and its removal later finds nothing of it. */
  public void forget(long openingId) {
    keys.remove(openingId);
  }
}
