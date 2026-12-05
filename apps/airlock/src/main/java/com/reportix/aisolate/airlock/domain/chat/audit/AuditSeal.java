package com.reportix.aisolate.airlock.domain.chat.audit;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.spec.MGF1ParameterSpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * What an audit line says of its text: sealed under the asker's key, or clear. The text is the
 * question, the answer, the grounding, the request a gateway received and each tool call's
 * arguments; every other field stays readable.
 *
 * <p>A sealed line has one random AES-256-GCM key, which seals each part under a nonce of its own
 * and is itself wrapped with the person's RSA key. A part's additional authenticated data names its
 * line and its place on it, so sealed text copied to another line, or to another part of its own,
 * does not open. Both runtimes must seal the same way: {@code conformance/cases/audit/sealing.json}
 * holds them to it.
 */
public final class AuditSeal {

  /** How the line key is wrapped, as the backend names it when it answers a person's key. */
  public static final String ALGORITHM = "RSA-OAEP-256";

  /** Begins every part's additional authenticated data. */
  private static final String SCHEME = "aisolate-audit-seal/v1";

  private static final int LINE_KEY_BYTES = 32;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;

  /** The parts that are fields of the line, in the order they are sealed and written. */
  private static final List<String> TEXT_FIELDS =
      List.of("question", "answer", "grounding", "request");

  /**
   * The readable fields every part's additional authenticated data names, in that order, which a
   * line must have as text: a missing one would be bound as the empty name.
   */
  private static final List<String> BOUND = List.of("space", "airlock", "version", "ts");

  /**
   * Both digests named: the transformation's name alone leaves MGF1 on SHA-1, and a line key
   * wrapped that way opens neither in the Python airlock nor under a key a KMS holds.
   */
  private static final OAEPParameterSpec OAEP_SHA_256 =
      new OAEPParameterSpec(
          "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);

  /**
   * A part's plain text: the line writer's own JSON with the keys sorted at every depth. Never
   * configured further, so never different.
   */
  private static final JsonMapper CANONICAL =
      JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

  /** Standard, with padding. */
  private static final Base64.Encoder BASE64 = Base64.getEncoder();

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private AuditSeal() {}

  /**
   * The line with {@code "text":"clear"} after {@code conversation} (on a line without one, after
   * {@code borrower}, else after {@code client}), nothing else changed.
   *
   * @throws IllegalStateException a line without {@code client}, or one that already has {@code
   *     text}; its message names the field
   */
  public static ObjectNode clear(ObjectNode line) {
    String followed = textFollows(line);
    ObjectNode clear = NODES.objectNode();
    for (Map.Entry<String, JsonNode> field : line.properties()) {
      clear.set(field.getKey(), field.getValue());
      if (field.getKey().equals(followed)) clear.put("text", "clear");
    }
    return clear;
  }

  /**
   * The sealed line: {@code "text":"sealed"} where {@link #clear} puts its text, no {@code
   * question}, {@code answer}, {@code grounding} or {@code request}, no {@code args} in a tool
   * entry, and {@code sealed} last, so the readable fields stay together at the front. {@code
   * sealed.parts} holds a part for each of the four the line has (null is not having it) and {@code
   * tools}, one entry per tool call, null where the call recorded no arguments: empty on a line
   * without {@code tools}.
   *
   * @param line the line as AuditLog builds it, the grounding stripped, without {@code text}; it is
   *     left as it is
   * @param random answers that many fresh random bytes; it is asked for the line key (32) first,
   *     then for one nonce (12) per part the line has, in the order question, answer, grounding,
   *     request, tools[0].args, tools[1].args, …
   * @throws IllegalStateException before any randomness is asked, a key whose id, size or exponent
   *     {@link SealingKey} would refuse now, a line {@link #clear} would refuse, one whose space,
   *     airlock, version or ts is missing or no text (the additional authenticated data would bind
   *     an empty name); then randomness of another size than asked, or the cipher refusing to seal;
   *     its message names what, never a value, a key or a byte
   */
  public static ObjectNode seal(ObjectNode line, SealingKey key, IntFunction<byte[]> random) {
    // What the key answers now, whichever provider of the JVM wraps with it; the cipher reads the
    // key again later, so a key object whose answers change in between is not caught here
    SealingKey.requireUsable(key.keyId(), key.publicKey(), IllegalStateException::new);
    textFollows(line);
    BOUND.forEach(field -> requireName(line, field));
    try {
      byte[] lineKeyBytes = fresh(random, LINE_KEY_BYTES, "the line key");
      SecretKey lineKey = new SecretKeySpec(lineKeyBytes, "AES");
      // What every part of this line is bound to; each adds its own name
      String aadOfLine =
          String.join(
              "|",
              SCHEME,
              asWritten(line, "space"),
              asWritten(line, "airlock"),
              asWritten(line, "version"),
              asWritten(line, "ts"),
              asWritten(line, "trace_id"),
              key.keyId());

      ObjectNode parts = NODES.objectNode();
      for (String field : TEXT_FIELDS) {
        JsonNode value = line.path(field);
        if (present(value)) parts.set(field, part(value, lineKey, random, aadOfLine + "|" + field));
      }
      ArrayNode toolParts = parts.putArray("tools");
      int call = 0;
      for (JsonNode tool : line.path("tools")) {
        JsonNode args = tool.path("args");
        String aad = aadOfLine + "|tools[" + call++ + "].args";
        if (present(args)) toolParts.add(part(args, lineKey, random, aad));
        else toolParts.addNull();
      }

      ObjectNode sealed = NODES.objectNode();
      sealed.put("v", 1);
      sealed.put("key_id", key.keyId());
      sealed.put("wrapped_key", BASE64.encodeToString(wrapped(lineKeyBytes, key)));
      sealed.set("parts", parts);
      return readable(line).set("sealed", sealed);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("the audit line could not be sealed", e);
    }
  }

  /**
   * The stdout copy of a sealed line: the line with each part's {@code n} and {@code c} replaced by
   * {@code {"sha256": "<hex>"}}, the SHA-256 of the part's {@code c} as the line holds it (the
   * bytes of its base64 text), as 64 lower-case hex digits; a {@code null} in {@code parts.tools}
   * stays null. It ties a SIEM's entry to the stored line and, unlike a hash of the plain text,
   * confirms no guess of what was said. Every other field, {@code wrapped_key} included, is copied
   * as it is.
   *
   * @param sealedLine as {@link #seal} wrote it; left as it is
   * @throws IllegalStateException a line without {@code sealed.parts}, or a part without its {@code
   *     c} as text; the message names which, never a value
   */
  public static ObjectNode digested(ObjectNode sealedLine) {
    JsonNode parts = sealedLine.path("sealed").path("parts");
    if (!parts.isObject()) throw new IllegalStateException("the line is not sealed");
    ObjectNode digests = NODES.objectNode();
    for (Map.Entry<String, JsonNode> part : parts.properties()) {
      if (part.getValue().isArray()) {
        ArrayNode calls = digests.putArray(part.getKey());
        for (JsonNode call : part.getValue()) {
          if (call.isNull()) calls.addNull();
          else calls.add(digest(call));
        }
      } else {
        digests.set(part.getKey(), digest(part.getValue()));
      }
    }
    ObjectNode copy = sealedLine.deepCopy();
    // Replaced in place, so parts stays where seal put it
    ((ObjectNode) copy.get("sealed")).set("parts", digests);
    return copy;
  }

  private static ObjectNode digest(JsonNode part) {
    JsonNode ciphertext = part.path("c");
    if (!ciphertext.isString()) throw new IllegalStateException("a part has no c");
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256")
              .digest(ciphertext.asString().getBytes(StandardCharsets.UTF_8));
      return NODES.objectNode().put("sha256", HexFormat.of().formatHex(hash));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is missing from the JVM", e);
    }
  }

  /** The line without its text, saying so where {@link #clear} would. */
  private static ObjectNode readable(ObjectNode line) {
    String followed = textFollows(line);
    ObjectNode readable = NODES.objectNode();
    for (Map.Entry<String, JsonNode> field : line.properties()) {
      String name = field.getKey();
      if (TEXT_FIELDS.contains(name)) continue;
      readable.set(name, name.equals("tools") ? withoutArgs(field.getValue()) : field.getValue());
      if (name.equals(followed)) readable.put("text", "sealed");
    }
    return readable;
  }

  private static ArrayNode withoutArgs(JsonNode tools) {
    ArrayNode readable = NODES.arrayNode();
    for (JsonNode tool : tools) {
      ObjectNode entry = readable.addObject();
      for (Map.Entry<String, JsonNode> field : tool.properties()) {
        if (!field.getKey().equals("args")) entry.set(field.getKey(), field.getValue());
      }
    }
    return readable;
  }

  private static ObjectNode part(
      JsonNode value, SecretKey lineKey, IntFunction<byte[]> random, String aad)
      throws GeneralSecurityException {
    byte[] nonce = fresh(random, NONCE_BYTES, "a nonce");
    Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
    aes.init(Cipher.ENCRYPT_MODE, lineKey, new GCMParameterSpec(TAG_BITS, nonce));
    aes.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
    ObjectNode part = NODES.objectNode();
    part.put("n", BASE64.encodeToString(nonce));
    // The JDK answers the ciphertext followed by the tag, which is what c holds
    part.put("c", BASE64.encodeToString(aes.doFinal(canonical(value))));
    return part;
  }

  /**
   * A part's plain text, which is sealed: the UTF-8 of {@code value}'s JSON with the keys sorted at
   * every depth. A gateway's answer line measures its {@code answer} part by it.
   *
   * <p>Written as text and then encoded, by the generator AuditLog writes the line with: Jackson's
   * generator to bytes has a setting of its own for a character outside the basic plane.
   */
  public static byte[] canonical(JsonNode value) {
    return CANONICAL
        .writeValueAsString(CANONICAL.treeToValue(value, Object.class))
        .getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] wrapped(byte[] lineKey, SealingKey key) throws GeneralSecurityException {
    Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
    rsa.init(Cipher.ENCRYPT_MODE, key.publicKey(), OAEP_SHA_256);
    return rsa.doFinal(lineKey);
  }

  private static boolean present(JsonNode value) {
    return !value.isMissingNode() && !value.isNull();
  }

  /**
   * The field {@code text} goes after: {@code conversation}, which follows {@code client}, so the
   * readable names of who asked stay together; on a line without one, {@code borrower}, which
   * follows {@code client} too on a call the lending entry relayed; else {@code client}: a line
   * written before the field, a door's call, or a gateway's, whose lines have no {@code
   * conversation}. Without {@code client} there is no place for it, and a line that already has one
   * was marked before.
   */
  private static String textFollows(ObjectNode line) {
    if (!line.has("client")) {
      throw new IllegalStateException("the line has no client, which text follows");
    }
    if (line.has("text")) {
      throw new IllegalStateException("the line already has a text");
    }
    if (line.has("conversation")) return "conversation";
    return line.has("borrower") ? "borrower" : "client";
  }

  private static void requireName(ObjectNode line, String field) {
    JsonNode value = line.path(field);
    if (!value.isString() || value.asString().isEmpty()) {
      throw new IllegalStateException("the line's " + field + " is no text to bind");
    }
  }

  /** Exactly {@code size} bytes: AES would take 16 or 24 as a weaker key. */
  private static byte[] fresh(IntFunction<byte[]> random, int size, String what) {
    byte[] bytes = random.apply(size);
    if (bytes == null || bytes.length != size) {
      throw new IllegalStateException(what + " needs " + size + " random bytes");
    }
    return bytes;
  }

  /**
   * A readable field as the additional authenticated data names it: the line's own text of it, and
   * the empty string for a missing trace id.
   */
  private static String asWritten(ObjectNode line, String field) {
    JsonNode value = line.path(field);
    return present(value) ? value.asString() : "";
  }
}
