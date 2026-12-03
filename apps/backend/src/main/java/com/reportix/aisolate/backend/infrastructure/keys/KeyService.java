package com.reportix.aisolate.backend.infrastructure.keys;

/**
 * Makes a person's keys and opens them again. A key is bound to its subject and its purpose: asked
 * for another of either, it does not open.
 *
 * <p>A subject no key can be bound to ({@link KeySubject#require}: blank, not well-formed Unicode,
 * holding U+0000 or longer than 1,024 bytes) is an {@link IllegalArgumentException}, whichever of
 * the three that take a subject is asked. A key service that cannot serve now answers {@link
 * KeyServiceUnavailableException}.
 */
public interface KeyService {

  /** What person_keys.provider records: "secret" or "aws-kms". */
  String provider();

  /**
   * Which master key a key made now is wrapped under: the reference such a key carries as its
   * {@code masterKeyRef}. A stored key that carries another was wrapped under a master key this
   * service does not hold, and is told so without being unwrapped.
   *
   * @throws KeyServiceUnavailableException when the service has no master key, as a creation does
   */
  String masterKeyRef();

  /** For a purpose whose kind is a key pair; any other is an {@link IllegalArgumentException}. */
  CreatedKey createKeyPair(String subject, KeyPurpose purpose);

  /** For a purpose whose kind is a data key; any other is an {@link IllegalArgumentException}. */
  CreatedKey createDataKey(String subject, KeyPurpose purpose);

  /**
   * The private key as PKCS#8 DER, or the data key's 32 bytes. The caller zeroes the array when
   * done.
   *
   * @throws KeyUnreadableException when this wrapped key does not open
   */
  byte[] unwrap(String subject, KeyPurpose purpose, byte[] wrappedKey, String masterKeyRef);
}
