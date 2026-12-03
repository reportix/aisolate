package com.reportix.aisolate.airlock.domain.chat.audit;

import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * A person's audit key as the backend answered it: the public half alone, which seals a line's text
 * and cannot open it.
 */
public record SealingKey(String keyId, RSAPublicKey publicKey) {

  /** The backend makes no smaller key, so a smaller one is not the backend's. */
  private static final int MIN_BITS = 3072;

  /**
   * 65537, the exponent of every key the backend's key service makes, so another is not the
   * backend's. Checked here rather than left to the cipher: a security provider registered in the
   * JVM may take a key the JDK's own provider refuses and wrap under 1, which encrypts nothing, and
   * a pod must not depend on which providers it has.
   */
  private static final BigInteger EXPONENT = RSAKeyGenParameterSpec.F4;

  /**
   * As the backend's key directory makes them. The id is written into every part's additional
   * authenticated data between {@code |}: one of another shape could pass for other fields.
   */
  private static final Pattern KEY_ID = Pattern.compile("pk_[0-9a-f]{16}");

  public SealingKey {
    requireUsable(keyId, publicKey, IllegalArgumentException::new);
  }

  /**
   * @param subjectPublicKeyInfo the key's DER, which the backend's answer carries as base64
   * @throws IllegalArgumentException a key id that is not {@code pk_} and 16 hex digits, bytes that
   *     are no RSA key, fewer than 3,072 bits, an exponent other than 65537; null for either, as an
   *     answer without it gives
   */
  public static SealingKey of(String keyId, byte[] subjectPublicKeyInfo) {
    if (subjectPublicKeyInfo == null) {
      throw new IllegalArgumentException("public key: none");
    }
    try {
      return new SealingKey(
          keyId,
          (RSAPublicKey)
              KeyFactory.getInstance("RSA")
                  .generatePublic(new X509EncodedKeySpec(subjectPublicKeyInfo)));
    } catch (InvalidKeySpecException notRsa) {
      throw new IllegalArgumentException("public key: not an RSA key", notRsa);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * What the record checks whenever one is made, refused with {@code refusal}'s type. {@link
   * AuditSeal#seal} checks again with what the key answers then: an RSAPublicKey is an interface,
   * whose answers were checked once, when the record was made. The message names what, never a
   * value of the key.
   */
  static void requireUsable(
      String keyId, RSAPublicKey publicKey, Function<String, RuntimeException> refusal) {
    if (keyId == null || !KEY_ID.matcher(keyId).matches()) {
      throw refusal.apply("key id: pk_ and 16 hex digits");
    }
    if (publicKey == null || publicKey.getModulus().bitLength() < MIN_BITS) {
      throw refusal.apply("public key: RSA of at least 3,072 bits");
    }
    if (!EXPONENT.equals(publicKey.getPublicExponent())) {
      throw refusal.apply("public key: an RSA key with the exponent 65537");
    }
  }
}
