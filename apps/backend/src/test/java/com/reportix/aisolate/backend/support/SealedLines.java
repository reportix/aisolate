package com.reportix.aisolate.backend.support;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Audit lines for the tests, from the vectors both airlock runtimes share ({@code
 * conformance/cases/audit/sealing.json}): a case's line as a pod seals it, and the same line in
 * clear, which a sealing install's ingest refuses and a development install's takes when it says
 * so; a gateway's request line for a request of a test's own; and an example line of the audit
 * cases sealed as a pod seals it.
 */
public final class SealedLines {

  /** Whose wrap of the vectors' line key completes a line: the backend opens either runtime's. */
  private static final String RUNTIME = "java";

  /** Exact decimals, as every runner reads the cases. */
  public static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  /** The nonces of a part sealed here, anew or again. */
  private static final SecureRandom RANDOM = new SecureRandom();

  /** The fields a pod seals, besides each call's arguments, in the order it seals them. */
  private static final List<String> TEXT_FIELDS =
      List.of("question", "answer", "grounding", "request");

  /** What a pod writes a part's plain text with: the airlock's own rule (AuditSeal). */
  private static final JsonMapper SORTED =
      JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

  /** The file as first read; null until then. */
  private static JsonNode cached;

  private SealedLines() {}

  /**
   * The whole file: keys, wraps and cases. A copy each time, so no test changes what another reads.
   */
  public static JsonNode vectors() {
    return file().deepCopy();
  }

  /** The ids of the vectors' cases, in the file's order. */
  public static List<String> cases() {
    List<String> ids = new ArrayList<>();
    for (JsonNode c : file().path("cases")) ids.add(c.path("id").asString());
    return ids;
  }

  /** The id of the key every case is sealed with. */
  public static String keyId() {
    return file().path("key").path("key_id").asString();
  }

  /** The case's sealed line as a pod sends it. */
  public static String sealed(String caseId) {
    return sealed(caseId, Map.of());
  }

  /**
   * The case's sealed line with these readable fields replaced: a test's own space, airlock,
   * version, user, time or trace id. Each part is bound to the values it was sealed under, so such
   * a line no longer opens, which the backend never tries.
   */
  public static String sealed(String caseId, Map<String, Object> readable) {
    JsonNode vectors = file();
    ObjectNode line = (ObjectNode) caseOf(vectors, caseId).path("expect").path("line").deepCopy();
    JsonNode seal = line.path("sealed");
    // The file leaves the wrap out, RSA-OAEP being randomised: here at its place on the wire
    ObjectNode whole = JSON.createObjectNode();
    whole.set("v", seal.path("v"));
    whole.set("key_id", seal.path("key_id"));
    whole.set("wrapped_key", vectors.path("wrapped_keys").path(RUNTIME));
    whole.set("parts", seal.path("parts"));
    line.set("sealed", whole);
    readable.forEach((field, value) -> {
      if (!line.has(field) || field.equals("sealed")) {
        throw new IllegalArgumentException("no readable field of the line: " + field);
      }
      // set keeps the field where the wire has it
      line.set(field, value == null ? JSON.nullNode() : JSON.valueToTree(value));
    });
    return JSON.writeValueAsString(line);
  }

  /**
   * The gateway-request case's line, its readable fields replaced, for a request of a test's own:
   * the request's canonical text sealed as a pod seals it, under the vectors' line key, a nonce of
   * its own and the additional authenticated data of the line it is on (conformance/README.md).
   *
   * @param request the request's canonical text: compact, its keys sorted at every depth
   */
  public static String sealedRequest(String request, Map<String, Object> readable) {
    ObjectNode line = (ObjectNode) JSON.readTree(sealed("gateway-request", readable));
    String aad =
        String.join(
            "|",
            "aisolate-audit-seal/v1",
            line.path("space").asString(),
            line.path("airlock").asString(),
            line.path("version").asString(),
            line.path("ts").asString(),
            line.path("trace_id").asString(""),
            line.path("sealed").path("key_id").asString(),
            "request");
    byte[] nonce = new byte[12];
    new SecureRandom().nextBytes(nonce);
    try {
      Cipher gcm = Cipher.getInstance("AES/GCM/NoPadding");
      gcm.init(
          Cipher.ENCRYPT_MODE,
          new SecretKeySpec(Base64.getDecoder().decode(file().path("line_key").asString()), "AES"),
          new GCMParameterSpec(128, nonce));
      gcm.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
      byte[] sealed = gcm.doFinal(request.getBytes(StandardCharsets.UTF_8));
      ((ObjectNode) line.path("sealed").path("parts"))
          .putObject("request")
          .put("n", Base64.getEncoder().encodeToString(nonce))
          .put("c", Base64.getEncoder().encodeToString(sealed));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
    return JSON.writeValueAsString(line);
  }

  /**
   * The case's sealed line with these readable fields replaced, and each part sealed again for them
   * under the vectors' line key, with a nonce of its own: a line of a test's own space, airlock,
   * version, time or trace id that still opens with the vectors' key, which one of {@link
   * #sealed(String, Map)} does not.
   */
  public static String resealed(String caseId, Map<String, Object> readable) {
    JsonNode before = JSON.readTree(sealed(caseId));
    ObjectNode after = (ObjectNode) JSON.readTree(sealed(caseId, readable));
    SecretKeySpec lineKey =
        new SecretKeySpec(Base64.getDecoder().decode(file().path("line_key").asString()), "AES");
    ObjectNode parts = (ObjectNode) after.path("sealed").path("parts");
    for (String name : TEXT_FIELDS) {
      if (parts.get(name) instanceof ObjectNode part) {
        parts.set(name, reseal(part, lineKey, aad(before, name), aad(after, name)));
      }
    }
    ArrayNode tools = (ArrayNode) parts.path("tools");
    for (int call = 0; call < tools.size(); call++) {
      // a call that recorded no arguments has no part
      if (tools.get(call) instanceof ObjectNode part) {
        String name = "tools[" + call + "].args";
        tools.set(call, reseal(part, lineKey, aad(before, name), aad(after, name)));
      }
    }
    return JSON.writeValueAsString(after);
  }

  /** What the part {@code name} of the line is bound to, as the backend's opener reads it. */
  private static String aad(JsonNode line, String name) {
    JsonNode traceId = line.path("trace_id");
    return String.join(
        "|",
        "aisolate-audit-seal/v1",
        line.path("space").asString(),
        line.path("airlock").asString(),
        line.path("version").asString(),
        line.path("ts").asString(),
        traceId.isString() ? traceId.asString() : "",
        line.path("sealed").path("key_id").asString(),
        name);
  }

  /** The part opened as it was bound, and sealed again as it is now. */
  private static ObjectNode reseal(JsonNode part, SecretKeySpec lineKey, String was, String now) {
    try {
      Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
      aes.init(
          Cipher.DECRYPT_MODE, lineKey, gcm(Base64.getDecoder().decode(part.path("n").asString())));
      aes.updateAAD(was.getBytes(StandardCharsets.UTF_8));
      byte[] plain = aes.doFinal(Base64.getDecoder().decode(part.path("c").asString()));
      return part(plain, lineKey, now);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("a part of the vectors does not open with their line key", e);
    }
  }

  /**
   * The line of {@code conformance/cases/audit/<file>}, one line in clear as a pod writes it, with
   * these readable fields replaced and its text sealed as a pod seals it (conformance/README.md):
   * under the vectors' line key and the Java airlock's wrap of it, each part under a nonce of its
   * own and the additional authenticated data of the line it is on; {@code "text": "sealed"} where
   * the line says clear, no question, answer, grounding or request, no call's arguments, and {@code
   * sealed} last. For an example the vectors hold no case of, a lent call's refusal among them.
   */
  public static String sealedExample(String file, Map<String, Object> readable) {
    ObjectNode written = (ObjectNode) JSON.readTree(audit(file).toFile());
    if (!written.path("text").asString("").equals("clear")) {
      throw new IllegalArgumentException("not a line in clear: " + file);
    }
    readable.forEach((field, value) -> {
      if (!written.has(field) || field.equals("text") || TEXT_FIELDS.contains(field)) {
        throw new IllegalArgumentException("no readable field of the line: " + field);
      }
      written.set(field, value == null ? JSON.nullNode() : JSON.valueToTree(value));
    });
    ObjectNode line = JSON.createObjectNode();
    for (Map.Entry<String, JsonNode> field : written.properties()) {
      String name = field.getKey();
      if (TEXT_FIELDS.contains(name)) continue;
      if (name.equals("text")) {
        line.put("text", "sealed");
      } else if (name.equals("tools")) {
        ArrayNode calls = line.putArray("tools");
        for (JsonNode call : field.getValue()) {
          ObjectNode readableCall = (ObjectNode) call.deepCopy();
          readableCall.remove("args");
          calls.add(readableCall);
        }
      } else {
        line.set(name, field.getValue());
      }
    }
    ObjectNode seal = line.putObject("sealed");
    seal.put("v", 1);
    seal.put("key_id", keyId());
    seal.set("wrapped_key", file().path("wrapped_keys").path(RUNTIME));
    // Filled once the line names its key, which each part's additional authenticated data binds
    ObjectNode parts = seal.putObject("parts");
    SecretKeySpec lineKey =
        new SecretKeySpec(Base64.getDecoder().decode(file().path("line_key").asString()), "AES");
    try {
      for (String name : TEXT_FIELDS) {
        // a null field has no part, as a pod seals none for it
        if (written.hasNonNull(name)) {
          parts.set(name, part(canonical(written.get(name)), lineKey, aad(line, name)));
        }
      }
      ArrayNode tools = parts.putArray("tools");
      int call = 0;
      for (JsonNode tool : written.path("tools")) {
        String name = "tools[" + call++ + "].args";
        if (tool.hasNonNull("args")) {
          tools.add(part(canonical(tool.get("args")), lineKey, aad(line, name)));
        } else {
          tools.addNull();
        }
      }
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
    return JSON.writeValueAsString(line);
  }

  /** The plain text sealed as a part, under the line key and a nonce of its own. */
  private static ObjectNode part(byte[] plain, SecretKeySpec lineKey, String aad)
      throws GeneralSecurityException {
    byte[] nonce = new byte[12];
    RANDOM.nextBytes(nonce);
    Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
    aes.init(Cipher.ENCRYPT_MODE, lineKey, gcm(nonce));
    aes.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
    ObjectNode sealed = JSON.createObjectNode();
    sealed.put("n", Base64.getEncoder().encodeToString(nonce));
    sealed.put("c", Base64.getEncoder().encodeToString(aes.doFinal(plain)));
    return sealed;
  }

  /** A part's plain text as a pod writes it: its JSON with the keys sorted at every depth. */
  private static byte[] canonical(JsonNode value) {
    return SORTED
        .writeValueAsString(SORTED.treeToValue(value, Object.class))
        .getBytes(StandardCharsets.UTF_8);
  }

  private static GCMParameterSpec gcm(byte[] nonce) {
    return new GCMParameterSpec(128, nonce);
  }

  /**
   * The line of {@code conformance/cases/audit/<file>} as written there, in clear: what {@link
   * #sealedExample} seals, and what an opening of it gives back.
   */
  public static String example(String file) {
    return JSON.writeValueAsString(JSON.readTree(audit(file).toFile()));
  }

  /** The case's line before sealing, as a pod that seals nothing writes it. */
  public static String clear(String caseId) {
    return JSON.writeValueAsString(caseOf(file(), caseId).path("line"));
  }

  /**
   * The case's line as a pod of a development install writes it: its text in clear, {@code "text":
   * "clear"} in its place after the conversation, else after the borrower (a lent call's line),
   * else after the client (a door's or a gateway's line, which have neither), and these fields
   * replaced, its question or its request among them.
   */
  public static String clearMarked(String caseId, Map<String, Object> fields) {
    JsonNode written = caseOf(file(), caseId).path("line");
    String followed =
        written.has("conversation")
            ? "conversation"
            : written.has("borrower") ? "borrower" : "client";
    ObjectNode line = JSON.createObjectNode();
    written
        .properties()
        .forEach(field -> {
          line.set(field.getKey(), field.getValue().deepCopy());
          if (field.getKey().equals(followed)) line.put("text", "clear");
        });
    fields.forEach((field, value) -> {
      if (!line.has(field)) {
        throw new IllegalArgumentException("no field of the line: " + field);
      }
      line.set(field, value == null ? JSON.nullNode() : JSON.valueToTree(value));
    });
    return JSON.writeValueAsString(line);
  }

  private static JsonNode caseOf(JsonNode vectors, String id) {
    for (JsonNode c : vectors.path("cases")) {
      if (c.path("id").asString().equals(id)) return c;
    }
    throw new IllegalArgumentException("sealing.json has no case " + id);
  }

  /** Read once; never changed here, so it is never handed out but as a copy. */
  private static synchronized JsonNode file() {
    if (cached == null) cached = JSON.readTree(audit("sealing.json").toFile());
    return cached;
  }

  /** A file of the audit cases. */
  private static Path audit(String file) {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return Path.of(cases, "audit", file);
  }
}
