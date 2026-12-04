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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Audit lines for the tests, from the vectors both airlock runtimes share ({@code
 * conformance/cases/audit/sealing.json}): a case's line as a pod seals it, and the same line in
 * clear, which the ingest refuses; and a gateway's request line for a request of a test's own.
 */
public final class SealedLines {

  /** Whose wrap of the vectors' line key completes a line: the backend opens either runtime's. */
  private static final String RUNTIME = "java";

  /** Exact decimals, as every runner reads the cases. */
  public static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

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

  /** The case's line before sealing, as a pod that seals nothing writes it. */
  public static String clear(String caseId) {
    return JSON.writeValueAsString(caseOf(file(), caseId).path("line"));
  }

  private static JsonNode caseOf(JsonNode vectors, String id) {
    for (JsonNode c : vectors.path("cases")) {
      if (c.path("id").asString().equals(id)) return c;
    }
    throw new IllegalArgumentException("sealing.json has no case " + id);
  }

  /** Read once; never changed here, so it is never handed out but as a copy. */
  private static synchronized JsonNode file() {
    if (cached == null) {
      String cases = System.getProperty("aisolate.conformance.dir");
      if (cases == null) {
        throw new IllegalStateException("the build passes aisolate.conformance.dir");
      }
      cached = JSON.readTree(Path.of(cases, "audit", "sealing.json").toFile());
    }
    return cached;
  }
}
