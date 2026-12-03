package com.reportix.aisolate.backend.infrastructure.crypto;

import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Seals one text of a conversation, a question or an answer, with AES-256-GCM under its person's
 * memory key. Where the text stands and whose it is are the additional authenticated data, so a
 * sealed text copied to another conversation, another position, another part or another person does
 * not open. It logs nothing, and what it throws carries neither a text nor a key.
 */
public final class ConversationSeal {

  private static final int KEY_BYTES = 32;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final SecureRandom RANDOM = new SecureRandom();

  /** Which text of an exchange. */
  public enum Part {
    QUESTION("question"),
    ANSWER("answer");

    private final String wire;

    Part(String wire) {
      this.wire = wire;
    }

    /** The name in a sealed text's additional authenticated data. */
    public String wire() {
      return wire;
    }
  }

  /**
   * Where a sealed text stands and whose it is.
   *
   * @param conversationId the id its person's client named, {@code default} when it named none
   * @param position the exchange's position in its conversation
   * @param subject the token's {@code sub}
   */
  public record Address(
      String space, String airlock, String conversationId, long position, String subject) {}

  private ConversationSeal() {}

  /** 12 random bytes of nonce, then the ciphertext with its 128-bit tag. */
  public static byte[] seal(SecretKey key, Address address, Part part, byte[] plain) {
    byte[] aad = aad(address, part);
    require256Bits(key);
    byte[] nonce = new byte[NONCE_BYTES];
    RANDOM.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(aad);
      byte[] sealed = cipher.doFinal(plain);
      return ByteBuffer.allocate(nonce.length + sealed.length).put(nonce).put(sealed).array();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("the text cannot be sealed", e);
    }
  }

  /**
   * @throws ConversationUnreadableException when it does not open; it carries neither text nor key
   */
  public static byte[] open(SecretKey key, Address address, Part part, byte[] sealed) {
    byte[] aad = aad(address, part);
    // before the text is judged: a key that is the wrong one for every text is not a text that
    // does not open
    require256Bits(key);
    if (sealed == null || sealed.length < NONCE_BYTES + TAG_BITS / Byte.SIZE) {
      throw new ConversationUnreadableException(null);
    }
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES));
      cipher.updateAAD(aad);
      return cipher.doFinal(sealed, NONCE_BYTES, sealed.length - NONCE_BYTES);
    } catch (AEADBadTagException e) {
      throw new ConversationUnreadableException(e);
    } catch (GeneralSecurityException e) {
      // anything else is the JDK's fault or the key's, not this stored text's
      throw new IllegalStateException("the text cannot be opened", e);
    }
  }

  /**
   * AES-256 alone. The JDK takes a key of 16 or 24 bytes as well and would seal under AES-128 or
   * AES-192, so the key's length is held here and not left to the cipher.
   *
   * @throws IllegalStateException as for a key no AES takes: the key's fault, not a text's
   */
  private static void require256Bits(SecretKey key) {
    byte[] encoded = key.getEncoded();
    int length = encoded == null ? 0 : encoded.length;
    if (encoded != null) {
      // a copy of the key's bytes, which nothing else here needs
      Arrays.fill(encoded, (byte) 0);
    }
    if (length != KEY_BYTES) {
      throw new IllegalStateException(
          "the key is not 256 bits: a conversation is sealed with AES-256 alone");
    }
  }

  /**
   * What binds a sealed text to its place and its person. It must read one way only: where two
   * addresses share these bytes, the text of one opens at the other.
   *
   * @throws IllegalArgumentException for an address no text can be bound to: the caller's fault,
   *     before any cryptography, and not a text that does not open
   */
  private static byte[] aad(Address address, Part part) {
    // judged as the key service judges it for the key: getBytes writes a lone surrogate as ?, and
    // two subjects would share these bytes
    KeySubject.require(address.subject());
    // the subject last: it alone may hold a | of its own, which no part's wire name does
    String text =
        "aisolate-conversation/v1|"
            + place("space", address.space())
            + "|"
            + place("airlock", address.airlock())
            + "|"
            + place("conversation id", address.conversationId())
            + "|"
            + address.position()
            + "|"
            + part.wire()
            + "|"
            + address.subject();
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /**
   * A field written before the subject. A space's and an airlock's id are slugs and a conversation
   * id has its pattern, so none holds a {@code |}; held here, where it counts, whatever the caller
   * checked: a {@code |} would move the line between two fields, a missing one is written as {@code
   * null} and a lone surrogate as {@code ?}, each the bytes of another place.
   */
  private static String place(String field, String value) {
    // an encoder of its own for each call: one is not safe to share between threads
    if (value == null
        || value.indexOf('|') >= 0
        || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
      // without the value: a conversation id is not for a log line
      throw new IllegalArgumentException(
          "no text can be bound to this "
              + field
              + ": it is missing, holds a | or is not well-formed Unicode");
    }
    return value;
  }
}
