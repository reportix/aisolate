package com.reportix.aisolate.backend.infrastructure.keys;

import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException.Reason;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The {@code secret} provider: the backend wraps each key itself, with AES-256-GCM under the
 * install's master key. The purpose and the subject are the additional authenticated data, so a
 * wrapped key copied onto another person's row, or onto another purpose's, does not open.
 */
public final class SecretKeyService implements KeyService {

  /** This provider's name, as the settings choose it and as {@link #provider()} answers it. */
  public static final String PROVIDER = "secret";

  private static final String VARIABLE = "AISOLATE_AUDIT_KEY";
  private static final String FORM =
      VARIABLE + " must be 32 random bytes, base64-encoded (openssl rand -base64 32)";
  private static final int MASTER_KEY_BYTES = 32;
  private static final int DATA_KEY_BYTES = 32;
  private static final int RSA_BITS = 3072;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final SecretKeySpec masterKey;
  private final String masterKeyRef;

  /**
   * @param masterKey the value of AISOLATE_AUDIT_KEY, blank for none
   * @param required the install runs in a cluster, where it does not start without the key
   */
  public SecretKeyService(String masterKey, boolean required) {
    if (masterKey == null || masterKey.isBlank()) {
      if (required) {
        throw new IllegalStateException(
            VARIABLE
                + " is required when aisolate.cluster.namespace is set:"
                + " every person's keys are wrapped under it");
      }
      this.masterKey = null;
      this.masterKeyRef = null;
      return;
    }
    // a key read from a file ends with a newline
    byte[] bytes = decode(masterKey.strip());
    try {
      this.masterKey = new SecretKeySpec(bytes, "AES");
      this.masterKeyRef = HexFormat.of().formatHex(sha256(bytes), 0, 4);
    } finally {
      // the key spec holds a copy of its own
      Arrays.fill(bytes, (byte) 0);
    }
  }

  @Override
  public String provider() {
    return PROVIDER;
  }

  @Override
  public CreatedKey createKeyPair(String subject, KeyPurpose purpose) {
    requireSubject(subject);
    byte[] aad = aad(subject, purpose);
    requireKind(purpose, KeyPurpose.Kind.KEY_PAIR);
    requireMasterKey();
    KeyPair pair = rsaPair();
    // the JDK's RSA private key cannot be destroyed: its encoding is the copy that can be zeroed
    byte[] privateKey = pair.getPrivate().getEncoded();
    try {
      return new CreatedKey(pair.getPublic().getEncoded(), wrap(aad, privateKey), masterKeyRef);
    } finally {
      Arrays.fill(privateKey, (byte) 0);
    }
  }

  @Override
  public CreatedKey createDataKey(String subject, KeyPurpose purpose) {
    requireSubject(subject);
    byte[] aad = aad(subject, purpose);
    requireKind(purpose, KeyPurpose.Kind.DATA_KEY);
    requireMasterKey();
    byte[] key = new byte[DATA_KEY_BYTES];
    RANDOM.nextBytes(key);
    try {
      return new CreatedKey(new byte[0], wrap(aad, key), masterKeyRef);
    } finally {
      Arrays.fill(key, (byte) 0);
    }
  }

  @Override
  public byte[] unwrap(String subject, KeyPurpose purpose, byte[] wrappedKey, String masterKeyRef) {
    requireSubject(subject);
    byte[] aad = aad(subject, purpose);
    requireMasterKey();
    // before any decryption: under another master key the tag fails too, and would read as damage
    if (!this.masterKeyRef.equals(masterKeyRef)) {
      throw new KeyUnreadableException(Reason.KEY_CHANGED, null);
    }
    if (wrappedKey == null || wrappedKey.length < NONCE_BYTES + TAG_BITS / Byte.SIZE) {
      throw new KeyUnreadableException(Reason.DAMAGED, null);
    }
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.DECRYPT_MODE,
          masterKey,
          new GCMParameterSpec(TAG_BITS, wrappedKey, 0, NONCE_BYTES));
      cipher.updateAAD(aad);
      return cipher.doFinal(wrappedKey, NONCE_BYTES, wrappedKey.length - NONCE_BYTES);
    } catch (AEADBadTagException e) {
      throw new KeyUnreadableException(Reason.DAMAGED, e);
    } catch (GeneralSecurityException e) {
      // anything else is the JDK's fault or its provider's, not this wrapped key's
      throw new IllegalStateException("the key cannot be unwrapped", e);
    }
  }

  /** The nonce, then the ciphertext with its tag: the table has one column for a wrapped key. */
  private byte[] wrap(byte[] aad, byte[] key) {
    byte[] nonce = new byte[NONCE_BYTES];
    RANDOM.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, masterKey, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(aad);
      byte[] sealed = cipher.doFinal(key);
      return ByteBuffer.allocate(nonce.length + sealed.length).put(nonce).put(sealed).array();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("the key cannot be wrapped", e);
    }
  }

  /**
   * What binds a wrapped key to its purpose and its subject. Encoded strictly: {@code getBytes}
   * writes a lone surrogate as {@code ?}, so two subjects would share these bytes and the wrapped
   * key of one would open for the other.
   */
  private static byte[] aad(String subject, KeyPurpose purpose) {
    // the subject last: it may hold a | of its own, which no purpose's wire name does
    // (KeyPurposeTest holds that)
    String text = "aisolate-person-key/v1|" + purpose.wire() + "|" + subject;
    try {
      ByteBuffer encoded =
          StandardCharsets.UTF_8
              .newEncoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .encode(CharBuffer.wrap(text));
      byte[] bytes = new byte[encoded.remaining()];
      encoded.get(bytes);
      return bytes;
    } catch (CharacterCodingException e) {
      throw new IllegalArgumentException(
          "the subject is not well-formed Unicode: no key can be bound to it", e);
    }
  }

  private static KeyPair rsaPair() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(RSA_BITS, RANDOM);
      return generator.generateKeyPair();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void requireSubject(String subject) {
    if (subject == null || subject.isBlank()) {
      throw new IllegalArgumentException("a key belongs to a subject: none was given");
    }
  }

  private static void requireKind(KeyPurpose purpose, KeyPurpose.Kind kind) {
    if (purpose.kind() != kind) {
      throw new IllegalArgumentException(
          "the purpose " + purpose.wire() + " takes a " + purpose.kind() + ", not a " + kind);
    }
  }

  private void requireMasterKey() {
    if (masterKey == null) {
      throw new KeyServiceUnavailableException(
          VARIABLE + " is not set: no person's key can be made or opened", null);
    }
  }

  private static byte[] decode(String masterKey) {
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(masterKey);
    } catch (IllegalArgumentException e) {
      // without its cause: the decoder's message names a character of the value
      throw new IllegalStateException(FORM + ": it is not base64");
    }
    if (bytes.length != MASTER_KEY_BYTES) {
      int length = bytes.length;
      // whatever it is, it was given as a key
      Arrays.fill(bytes, (byte) 0);
      throw new IllegalStateException(FORM + ": it decodes to " + length + " bytes");
    }
    return bytes;
  }

  private static byte[] sha256(byte[] in) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(in);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
