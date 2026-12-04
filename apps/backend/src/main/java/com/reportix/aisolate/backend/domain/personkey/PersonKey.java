package com.reportix.aisolate.backend.domain.personkey;

import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import java.time.Instant;
import java.util.regex.Pattern;

/**
 * One row of {@code person_keys}: a person's key for one purpose. It holds no plain key: {@code
 * wrappedKey} is the private key or the data key as the key service wrapped it, and only the key
 * service opens it.
 *
 * @param subject the token's {@code sub}
 * @param publicKey DER SubjectPublicKeyInfo for a key pair, empty for a data key
 * @param provider the key service that wrapped the key
 * @param masterKeyRef which of that provider's master keys wrapped it
 */
public record PersonKey(
    String keyId,
    String subject,
    KeyPurpose purpose,
    byte[] publicKey,
    byte[] wrappedKey,
    String provider,
    String masterKeyRef,
    Instant createdAt) {

  /** A key's id, as the directory makes it and a sealed line names it: pk_ and 16 hex digits. */
  public static final Pattern KEY_ID = Pattern.compile("pk_[0-9a-f]{16}");
}
