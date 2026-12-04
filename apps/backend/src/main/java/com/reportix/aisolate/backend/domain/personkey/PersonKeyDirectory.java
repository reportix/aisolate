package com.reportix.aisolate.backend.domain.personkey;

import com.reportix.aisolate.backend.infrastructure.keys.CreatedKey;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeyService;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException.Reason;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The key directory: each person's keys, one per purpose, made the first time one is asked for. The
 * table holds wrapped keys only; the key service makes them and opens them.
 */
@Service
public class PersonKeyDirectory {

  private static final int KEY_ID_BYTES = 8;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final PersonKeyRepository rows;
  private final KeyService keys;

  public PersonKeyDirectory(PersonKeyRepository rows, KeyService keys) {
    this.rows = rows;
    this.keys = keys;
  }

  /** Never creates: for a caller that must decide first, a rate limit for example. */
  public Optional<PersonKey> find(String subject, KeyPurpose purpose) {
    // the directory's own refusal, whatever table and key service stand behind it: a lone
    // surrogate written as ? would be answered the row of another person, which opens under its
    // own subject
    KeySubject.require(subject);
    return rows.find(subject, purpose);
  }

  /** The key a sealed line names by its id, whoever it is of; never creates. */
  public Optional<PersonKey> findByKeyId(String keyId) {
    return rows.findByKeyId(keyId);
  }

  /**
   * The person's key, created if needed; every caller gets the same row.
   *
   * <p>In no transaction, its own or the caller's. Making a key pair takes about a second, and with
   * a key service outside the backend it is a network call: the caller's transaction would hold its
   * database connection through either. And a rollback would remove a key that was already handed
   * out to that caller; to no other, since a row that is not committed is shown to no other
   * connection. Asked inside a transaction this is therefore an {@link IllegalStateException},
   * whether or not the person has a key: a caller meets the refusal at its first call, not at its
   * first new person. A listener that runs after its transaction's commit is refused as well: the
   * transaction still holds its connection then.
   */
  public PersonKey getOrCreate(String subject, KeyPurpose purpose) {
    // judged before anything else, as in find: a subject no key is for is the caller's fault
    // whatever else is wrong
    KeySubject.require(subject);
    requireNoTransaction();
    // a person who has a key is served without the key service, also while it is down
    Optional<PersonKey> stored = rows.find(subject, purpose);
    if (stored.isPresent()) {
      return stored.get();
    }
    CreatedKey created =
        switch (purpose.kind()) {
          case KEY_PAIR -> keys.createKeyPair(subject, purpose);
          case DATA_KEY -> keys.createDataKey(subject, purpose);
        };
    rows.insertIfAbsent(newKeyId(), subject, purpose, created, keys.provider());
    // the row of whoever stored first, which may not be this caller: the key just made is then
    // dropped, and nothing was sealed under it
    return rows.find(subject, purpose)
        .orElseThrow(() ->
            new IllegalStateException(
                "the "
                    + purpose.wire()
                    + " key was deleted from person_keys between its insert and its read:"
                    + " none is answered"));
  }

  /**
   * A memory key that no longer opens gives way to a new one; any other purpose is an
   * IllegalArgumentException.
   *
   * <p>For a key the key service said does not open ({@link KeyUnreadableException}), never for one
   * it could not serve, which may open later. What was sealed under the stale key stays, and opens
   * no more. The row goes by its key id: a caller that met the stale key after another caller
   * replaced it deletes nothing and is answered that caller's key, under which conversations may
   * already be sealed. In no transaction, as {@link #getOrCreate}, and refused there before the
   * delete. When the new key cannot be made the stale one is gone all the same, and the next {@link
   * #getOrCreate} makes it.
   */
  public PersonKey replace(PersonKey stale) {
    if (stale.purpose() != KeyPurpose.MEMORY) {
      // an audit key's private key alone opens its person's audit texts, and a key made in its
      // place would open none of them
      throw new IllegalArgumentException(
          "the "
              + stale.purpose().wire()
              + " key is never replaced: only a memory key gives way to a new one");
    }
    // everything getOrCreate refuses is refused before the delete, which nothing would follow
    KeySubject.require(stale.subject());
    requireNoTransaction();
    rows.deleteMemoryKey(stale.keyId());
    return getOrCreate(stale.subject(), KeyPurpose.MEMORY);
  }

  /** As KeyService.unwrap; PROVIDER_CHANGED when the row is another provider's. */
  public byte[] unwrap(PersonKey key) {
    // another provider's wrapped key is not this one's to judge: it would call it damaged
    if (!keys.provider().equals(key.provider())) {
      throw new KeyUnreadableException(Reason.PROVIDER_CHANGED, null);
    }
    return keys.unwrap(key.subject(), key.purpose(), key.wrappedKey(), key.masterKeyRef());
  }

  /**
   * Whether the key was wrapped as the present key service wraps: its row names that service's
   * provider and the master key it wraps under now. For telling, without unwrapping, a key the
   * present key service can open from one wrapped under another master key or by another provider,
   * which it does not open. A current key whose bytes are damaged does not open either: only {@link
   * #unwrap} tells that.
   *
   * @throws KeyServiceUnavailableException when the row is this provider's and the key service
   *     cannot name its master key
   */
  public boolean isCurrent(PersonKey key) {
    // the provider first, as in unwrap: another provider's row is judged without the key service
    return keys.provider().equals(key.provider()) && keys.masterKeyRef().equals(key.masterKeyRef());
  }

  /**
   * How many keys of the purpose are not {@link #isCurrent current}, counted without unwrapping
   * any: those the present key service does not open.
   *
   * @throws KeyServiceUnavailableException when the key service cannot name its master key
   */
  public long countNotCurrent(KeyPurpose purpose) {
    return rows.countNotWrappedBy(purpose, keys.provider(), keys.masterKeyRef());
  }

  private static void requireNoTransaction() {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException(
          "a person's key is not asked for inside a transaction: the transaction would hold its"
              + " connection while the key is made, and a rollback would remove a key that was"
              + " already handed out to its caller");
    }
  }

  private static String newKeyId() {
    byte[] random = new byte[KEY_ID_BYTES];
    RANDOM.nextBytes(random);
    return "pk_" + HexFormat.of().formatHex(random);
  }
}
