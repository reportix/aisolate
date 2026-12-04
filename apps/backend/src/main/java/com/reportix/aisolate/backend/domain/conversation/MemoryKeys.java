package com.reportix.aisolate.backend.domain.conversation;

import com.reportix.aisolate.backend.domain.personkey.PersonKey;
import com.reportix.aisolate.backend.domain.personkey.PersonKeyDirectory;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Each person's memory key, unwrapped, to seal and open their conversations with. An unwrapped key
 * stays in memory for {@link #KEPT} after it was unwrapped, whether or not it was used meanwhile,
 * for at most {@link #MAX_PEOPLE} people, the one unwrapped longest ago leaving first. It is
 * written nowhere. With a key service outside the backend that is one unwrap a person per five
 * minutes of activity.
 *
 * <p>A memory key the key service says does not open is replaced when its person asks a question
 * ({@link #of}): they start afresh, and what was sealed under it ages out. Nothing else replaces
 * one: reading a person's history ({@link #existing}) never makes nor replaces a key, so that a
 * backend started on a wrong master key costs no one their conversations for merely reading them.
 */
@Component
@Slf4j
public class MemoryKeys {

  static final Duration KEPT = Duration.ofMinutes(5);
  static final int MAX_PEOPLE = 10_000;

  /** A person's memory key, and the id of the row it came from, which a conversation records. */
  public record InUse(String keyId, SecretKey key) {

    /** The key's id alone: a record would print the key's hash code, which its bytes make. */
    @Override
    public String toString() {
      return "InUse[keyId=" + keyId + "]";
    }
  }

  /** A key in memory, and when it was unwrapped. */
  private record Held(InUse inUse, Instant unwrappedAt) {}

  private final PersonKeyDirectory directory;
  private final Counter replaced;
  private final Clock clock;
  private final Duration kept;

  /**
   * By subject, in the order the keys were unwrapped: a person's key is put only after their
   * earlier one was removed, so the eldest is the key unwrapped longest ago and every key past its
   * time is at the head. Guarded by itself.
   */
  private final LinkedHashMap<String, Held> inMemory;

  @Autowired
  public MemoryKeys(PersonKeyDirectory directory, MeterRegistry meters) {
    this(directory, meters, Clock.systemUTC(), KEPT, MAX_PEOPLE);
  }

  MemoryKeys(
      PersonKeyDirectory directory,
      MeterRegistry meters,
      Clock clock,
      Duration kept,
      int maxPeople) {
    this.directory = directory;
    this.replaced =
        Counter.builder("aisolate.conversations.keys.replaced")
            .description("memory keys replaced because they did not open")
            .register(meters);
    this.clock = clock;
    this.kept = kept;
    this.inMemory =
        new LinkedHashMap<>() {
          @Override
          protected boolean removeEldestEntry(Map.Entry<String, Held> eldest) {
            return size() > maxPeople;
          }
        };
  }

  /**
   * The person's memory key, made on their first conversation; from memory when it was unwrapped in
   * the last five minutes. Never inside a transaction.
   *
   * <p>A key the key service says does not open is replaced, once, and the new key answered.
   *
   * @throws KeyServiceUnavailableException the key service cannot serve now; nothing was replaced
   * @throws KeyUnreadableException the key did not open, was replaced, and the key just made does
   *     not open either: the key service's fault, not the person's, and no second replacement would
   *     mend it
   * @throws IllegalStateException inside a transaction, whether or not the key is in memory
   */
  public InUse of(String subject) {
    requireNoTransaction();
    InUse remembered = remembered(subject);
    if (remembered != null) {
      return remembered;
    }
    // outside the lock: making a key takes about a second, and with a key service outside the
    // backend unwrapping one is a network call, which every other person would wait for
    InUse inUse = unwrapOrReplace(directory.getOrCreate(subject, KeyPurpose.MEMORY));
    remember(subject, inUse);
    return inUse;
  }

  /**
   * The person's memory key when they have one that opens, for reading what was sealed under it:
   * from memory when it was unwrapped in the last five minutes, by {@link #of} or here, and kept
   * there as {@link #of} keeps it. Never made, never replaced: a key that does not open is left for
   * the person's next question to replace. Never inside a transaction.
   *
   * @return empty when the person has no memory key, or the key service says theirs does not open
   * @throws KeyServiceUnavailableException the key service cannot serve now
   * @throws IllegalStateException inside a transaction, whether or not the key is in memory
   */
  public Optional<InUse> existing(String subject) {
    requireNoTransaction();
    InUse remembered = remembered(subject);
    if (remembered != null) {
      return Optional.of(remembered);
    }
    Optional<PersonKey> stored = directory.find(subject, KeyPurpose.MEMORY);
    if (stored.isEmpty()) {
      return Optional.empty();
    }
    InUse inUse;
    try {
      // outside the lock, as in of
      inUse = unwrapped(stored.get());
    } catch (KeyUnreadableException unreadable) {
      // the key's id and the reason, never the subject
      log.warn(
          "memory key {} did not open ({}): left for its person's next question",
          stored.get().keyId(),
          unreadable.reason());
      return Optional.empty();
    }
    remember(subject, inUse);
    return Optional.of(inUse);
  }

  /**
   * Every second, so that a key leaves on time also when no one asks for a key. At a fixed rate:
   * with virtual threads, Spring Boot's scheduler runs each fixed-rate run on a thread of its own,
   * and a fixed-delay task on its one thread, behind the retention jobs and the cluster's resync.
   */
  @Scheduled(fixedRate = 1, timeUnit = TimeUnit.SECONDS)
  void forgetExpired() {
    synchronized (inMemory) {
      forgetExpired(clock.instant());
    }
  }

  /** How many people's keys are in memory. */
  int held() {
    synchronized (inMemory) {
      return inMemory.size();
    }
  }

  /**
   * Refused in memory as well, so that a caller meets the refusal at its first call and not the
   * first time a key has left memory.
   */
  private static void requireNoTransaction() {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException(
          "a memory key is not asked for inside a transaction: the transaction would hold its"
              + " connection while the key is unwrapped, or made");
    }
  }

  /** The person's key when it is in memory and still fresh, else null. */
  private InUse remembered(String subject) {
    synchronized (inMemory) {
      Instant now = clock.instant();
      forgetExpired(now);
      Held held = inMemory.get(subject);
      return held != null && fresh(held, now) ? held.inUse() : null;
    }
  }

  private void remember(String subject, InUse inUse) {
    synchronized (inMemory) {
      // removed first, so that the key goes to the end, the order the keys were unwrapped in
      inMemory.remove(subject);
      inMemory.put(subject, new Held(inUse, clock.instant()));
    }
  }

  private InUse unwrapOrReplace(PersonKey key) {
    try {
      return unwrapped(key);
    } catch (KeyUnreadableException unreadable) {
      // The key service answered, and said this key will not open. A key service that cannot
      // serve, or any other failure, says nothing of the key, which may open once it passes:
      // replaced then, the person would lose every conversation to a passing fault.
      PersonKey made = directory.replace(key);
      replaced.increment();
      // the key's id and the reason, never the subject
      log.warn("memory key {} did not open ({}): replaced", key.keyId(), unreadable.reason());
      // once: a key just made that does not open either is no fault of the key, and another
      // replacement would not mend it
      return unwrapped(made);
    }
  }

  private InUse unwrapped(PersonKey key) {
    byte[] bytes = directory.unwrap(key);
    try {
      return new InUse(key.keyId(), new SecretKeySpec(bytes, "AES"));
    } finally {
      // the key spec holds a copy of its own
      Arrays.fill(bytes, (byte) 0);
    }
  }

  /** Under the lock. The first key that is still fresh ends the sweep: the rest are younger. */
  private void forgetExpired(Instant now) {
    Iterator<Held> eldestFirst = inMemory.values().iterator();
    while (eldestFirst.hasNext() && !fresh(eldestFirst.next(), now)) {
      eldestFirst.remove();
    }
  }

  private boolean fresh(Held held, Instant now) {
    return now.isBefore(held.unwrappedAt().plus(kept));
  }
}
