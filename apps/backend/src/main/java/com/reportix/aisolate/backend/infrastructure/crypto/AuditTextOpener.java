package com.reportix.aisolate.backend.infrastructure.crypto;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Opens the text of an audit line a pod sealed with the asker's public key, given that person's
 * private key, which no pod holds. The scheme is plan B's ({@code conformance/README.md},
 * audit/sealing.json): the line key wrapped with RSA-OAEP, each part sealed under it with AES-GCM,
 * bound to its line and its place on it. The vectors both airlock runtimes seal to hold this class
 * to it. No message here carries a key or any text.
 */
public final class AuditTextOpener {

  /** Begins every part's additional authenticated data. */
  private static final String SCHEME = "aisolate-audit-seal/v1";

  /**
   * The parts that are fields of the line, in the order a pod seals them; each tool call's
   * arguments are the others.
   */
  private static final List<String> TEXT_FIELDS =
      List.of("question", "answer", "grounding", "request");

  /** The text fields of an airlock's line, which it writes even when null. */
  private static final List<String> AIRLOCK_FIELDS = List.of("question", "answer", "grounding");

  /** The event of a call at the door, whose line has no field of TEXT_FIELDS at all. */
  private static final String TOOL_CALL = "tool_call";

  // both digests named: the transformation's name alone leaves MGF1 on SHA-1
  private static final OAEPParameterSpec OAEP_SHA_256 =
      new OAEPParameterSpec(
          "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);

  /** A line key is AES-256's: one of 16 or 24 bytes would open as a weaker key. */
  private static final int LINE_KEY_BYTES = 32;

  private static final int TAG_BITS = 128;

  /** The backend makes no smaller key, so a smaller one is not a person's audit key. */
  private static final int MIN_BITS = 3072;

  /** 65537, the exponent of every key the backend's key service makes. */
  private static final BigInteger EXPONENT = RSAKeyGenParameterSpec.F4;

  // exact decimals, as the line was written; a part's text is canonical, so a repeated key is no
  // part a pod sealed
  private static final JsonMapper PLAIN =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .build();

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private AuditTextOpener() {}

  /**
   * Each part's plain value by its name: {@code question}, {@code answer}, {@code grounding},
   * {@code request}, {@code tools[0].args}, {@code tools[1].args}, …; a part the line does not have
   * is absent, a call without arguments has no entry. The line is read as given, the pod's bytes or
   * the table's canonical body: only the values bound into the seal matter, not the order of the
   * keys.
   *
   * @throws GeneralSecurityException when the wrapped key or any part does not open, or the line is
   *     not shaped as a sealed line is: no part is answered then
   */
  public static Map<String, JsonNode> open(JsonNode sealedLine, RSAPrivateKey key)
      throws GeneralSecurityException {
    JsonNode seal = sealedLine.path("sealed");
    JsonNode parts = seal.path("parts");
    if (!parts.isObject() || !parts.path("tools").isArray()) {
      throw new GeneralSecurityException("sealed: no parts");
    }
    // What every part of this line is bound to; each adds its own name
    String aadOfLine =
        String.join(
            "|",
            SCHEME,
            bound(sealedLine, "space"),
            bound(sealedLine, "airlock"),
            bound(sealedLine, "version"),
            bound(sealedLine, "ts"),
            traceId(sealedLine),
            bound(seal, "key_id"));
    byte[] lineKeyBytes = unwrap(seal, key);
    try {
      // the key spec keeps a copy of its own, which the JDK gives no way to zero
      SecretKeySpec lineKey = new SecretKeySpec(lineKeyBytes, "AES");
      Map<String, JsonNode> opened = new LinkedHashMap<>();
      for (String name : TEXT_FIELDS) {
        JsonNode part = parts.get(name);
        if (part != null) opened.put(name, openPart(part, lineKey, aadOfLine, name));
      }
      int call = 0;
      for (JsonNode part : parts.get("tools")) {
        String name = "tools[" + call++ + "].args";
        // a call that recorded no arguments has no part, and still takes its place in the count
        if (!part.isNull()) opened.put(name, openPart(part, lineKey, aadOfLine, name));
      }
      return opened;
    } finally {
      Arrays.fill(lineKeyBytes, (byte) 0);
    }
  }

  /**
   * The line before sealing: the readable fields as stored, {@code "text": "clear"} where {@code
   * text} was, followed by the text fields of its kind, each a call's {@code args} after its {@code
   * name}, and no {@code sealed}. An airlock's exchange or refusal line has {@code question},
   * {@code answer} and {@code grounding}, and a part {@code parts} lacks is there as null, as a pod
   * writes a field it has no value for; a {@code tool_call} line has none of the three, as a pod
   * writes it with none; a gateway's request line has {@code request} and its answer line {@code
   * answer}, the one field each writes. The key order is otherwise the given line's, so a stored
   * line's stays sorted but for the parts.
   *
   * @throws IllegalArgumentException a line whose {@code text} is not {@code sealed} or that has no
   *     {@code sealed} object: its text is in the line, and the parts would write null over it
   */
  public static ObjectNode clear(JsonNode sealedLine, Map<String, JsonNode> parts) {
    JsonNode text = sealedLine.path("text");
    boolean sealed = text.isString() && text.asString().equals("sealed");
    if (!sealed || !sealedLine.path("sealed").isObject()) {
      throw new IllegalArgumentException("clear: not a sealed line");
    }
    ObjectNode clear = NODES.objectNode();
    for (Map.Entry<String, JsonNode> field : sealedLine.properties()) {
      switch (field.getKey()) {
        case "sealed", "question", "answer", "grounding", "request" -> {}
        case "text" -> putText(clear, textFieldsOf(sealedLine), parts);
        case "tools" -> clear.set("tools", clearCalls(field.getValue(), parts));
        default -> clear.set(field.getKey(), field.getValue().deepCopy());
      }
    }
    return clear;
  }

  /**
   * @throws IllegalArgumentException for bytes that are no PKCS#8 RSA private key of at least 3,072
   *     bits with the public exponent 65537; the message names what, never a byte
   */
  public static RSAPrivateKey privateKey(byte[] pkcs8) {
    PrivateKey key;
    try {
      key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
    } catch (InvalidKeySpecException notRsa) {
      // without its cause: a parser's message may quote the bytes it could not read
      throw new IllegalArgumentException("private key: not a PKCS#8 RSA key");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    if (!(key instanceof RSAPrivateKey rsa) || rsa.getModulus().bitLength() < MIN_BITS) {
      throw new IllegalArgumentException("private key: RSA of at least 3,072 bits");
    }
    // A key without its CRT parts does not say its public exponent, so it cannot show it is one
    // the key service made
    if (!(rsa instanceof RSAPrivateCrtKey crt) || !EXPONENT.equals(crt.getPublicExponent())) {
      throw new IllegalArgumentException("private key: an RSA key with the exponent 65537");
    }
    return crt;
  }

  private static byte[] unwrap(JsonNode seal, RSAPrivateKey key) throws GeneralSecurityException {
    Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
    rsa.init(Cipher.DECRYPT_MODE, key, OAEP_SHA_256);
    byte[] lineKey = rsa.doFinal(base64(seal, "wrapped_key"));
    if (lineKey.length != LINE_KEY_BYTES) {
      Arrays.fill(lineKey, (byte) 0);
      throw new GeneralSecurityException("sealed: the wrapped key is no line key");
    }
    return lineKey;
  }

  /** A part's plain value; {@code c} is the ciphertext followed by its tag. */
  private static JsonNode openPart(
      JsonNode part, SecretKeySpec lineKey, String aadOfLine, String name)
      throws GeneralSecurityException {
    if (!part.isObject()) throw new GeneralSecurityException("sealed: " + name + " is no part");
    Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
    aes.init(Cipher.DECRYPT_MODE, lineKey, new GCMParameterSpec(TAG_BITS, base64(part, "n")));
    aes.updateAAD((aadOfLine + "|" + name).getBytes(StandardCharsets.UTF_8));
    byte[] plain = aes.doFinal(base64(part, "c"));
    try {
      JsonNode value = PLAIN.readTree(plain);
      // no text at all reads as a missing node, which is no value a pod seals
      if (!value.isMissingNode()) return value;
    } catch (JacksonException e) {
      // refused below without its cause: the parser's message quotes the text
    }
    throw new GeneralSecurityException("sealed: " + name + " opens to no JSON");
  }

  /** The field as the line writes it: the additional authenticated data binds its text. */
  private static String bound(JsonNode node, String field) throws GeneralSecurityException {
    JsonNode value = node.path(field);
    if (!value.isString()) throw new GeneralSecurityException(field + ": no text to bind");
    return value.asString();
  }

  /** A line without a trace id binds the empty string. */
  private static String traceId(JsonNode line) throws GeneralSecurityException {
    JsonNode value = line.path("trace_id");
    return value.isNull() || value.isMissingNode() ? "" : bound(line, "trace_id");
  }

  private static byte[] base64(JsonNode node, String field) throws GeneralSecurityException {
    JsonNode value = node.path(field);
    if (value.isString()) {
      try {
        return Base64.getDecoder().decode(value.asString());
      } catch (IllegalArgumentException e) {
        // refused below without its cause: the decoder's message names a character of the value
      }
    }
    throw new GeneralSecurityException("sealed: " + field + " is no base64");
  }

  private static void putText(ObjectNode clear, List<String> fields, Map<String, JsonNode> parts) {
    clear.put("text", "clear");
    fields.forEach(name -> clear.set(name, valueOf(parts, name)));
  }

  /**
   * The text fields a line of its event writes: a gateway's request line its request, its answer
   * line its answer, a call at the door none (its one text is the call's arguments); any other line
   * an airlock's three.
   */
  private static List<String> textFieldsOf(JsonNode line) {
    return switch (line.path("event").asString("")) {
      case "gateway_request" -> List.of("request");
      case "gateway_answer" -> List.of("answer");
      case TOOL_CALL -> List.of();
      default -> AIRLOCK_FIELDS;
    };
  }

  /** Each call with its arguments after its name; a tools that is no array is kept as it is. */
  private static JsonNode clearCalls(JsonNode calls, Map<String, JsonNode> parts) {
    if (!calls.isArray()) return calls.deepCopy();
    ArrayNode clear = NODES.arrayNode();
    int call = 0;
    for (JsonNode entry : calls) {
      String name = "tools[" + call++ + "].args";
      if (!entry.isObject()) {
        clear.add(entry.deepCopy());
        continue;
      }
      ObjectNode clearCall = NODES.objectNode();
      for (Map.Entry<String, JsonNode> field : entry.properties()) {
        if (field.getKey().equals("args")) continue;
        clearCall.set(field.getKey(), field.getValue().deepCopy());
        if (field.getKey().equals("name")) clearCall.set("args", valueOf(parts, name));
      }
      if (!clearCall.has("args")) clearCall.set("args", valueOf(parts, name));
      clear.add(clearCall);
    }
    return clear;
  }

  private static JsonNode valueOf(Map<String, JsonNode> parts, String name) {
    JsonNode value = parts.get(name);
    return value == null ? NODES.nullNode() : value.deepCopy();
  }
}
