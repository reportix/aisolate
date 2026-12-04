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
 * A person's private key per opening, in memory, until {@link #KEPT} after its unwrap or the
 * opening's end, whichever comes first (decision 12); a restart keeps none. Never written anywhere,
 * never logged. Two openings of one person each hold the key they unwrapped, under their own id, so
 * each unwrap is on its own opening's record.
 *
 * <p>The JDK's RSA private key cannot be destroyed: removing the last reference is all that ends
 * it, which is why no other class holds one longer than a read.
 */
@Component
public class OpenedKeys {

  /** How long a key is kept after its unwrap: the design's five minutes. */
  public static final Duration KEPT = Duration.ofMinutes(5);

  private final Map<Long, Kept> keys = new ConcurrentHashMap<>();
  private final TaskScheduler scheduler;
  private final Clock clock;

  /**
   * One keeping of a key: compared by identity, so the removal of an earlier keeping never takes a
   * later one, though the key and the instant be the same.
   */
  private static final class Kept {

    private final RSAPrivateKey key;
    private final Instant until;

    Kept(RSAPrivateKey key, Instant until) {
      this.key = key;
      this.until = until;
    }
  }

  public OpenedKeys(TaskScheduler scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * The opening's key while it is kept. One whose five minutes have passed is never handed out,
   * whether or not its removal has run yet.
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
   * Keeps the key, in place of any the opening held, and has the scheduler remove it exactly {@link
   * #KEPT} from now. Only once the read's {@code key_unwrapped} event has committed.
   */
  public void keep(long openingId, RSAPrivateKey key) {
    Kept kept = new Kept(key, clock.instant().plus(KEPT));
    // scheduled before it is kept: a scheduler that refuses leaves nothing kept without its end
    scheduler.schedule(() -> keys.remove(openingId, kept), kept.until);
    keys.put(openingId, kept);
  }

  /** The opening ended: its key goes now, its removal later finds nothing. */
  public void forget(long openingId) {
    keys.remove(openingId);
  }
}
