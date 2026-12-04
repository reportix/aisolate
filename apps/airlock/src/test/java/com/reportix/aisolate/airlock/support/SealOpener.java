package com.reportix.aisolate.airlock.support;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;

/**
 * Opens a sealed audit line with the person's private key, which no pod ever holds: for tests
 * alone. It is written from the scheme and shares nothing with the code that seals, so a line it
 * opens was sealed as the scheme says.
 */
public final class SealOpener {

  // both digests named: the transformation's name alone leaves MGF1 on SHA-1
  private static final OAEPParameterSpec OAEP_SHA_256 =
      new OAEPParameterSpec(
          "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);

  private SealOpener() {}

  /**
   * Each part's plain JSON text by its name: {@code question}, {@code answer}, {@code grounding},
   * {@code request}, {@code tools[0].args}, … A part the line does not have has no entry.
   *
   * @throws GeneralSecurityException when the wrapped key or any part does not open
   */
  public static Map<String, String> open(JsonNode sealedLine, byte[] privateKeyPkcs8)
      throws GeneralSecurityException {
    SecretKey lineKey = new SecretKeySpec(lineKey(sealedLine, privateKeyPkcs8), "AES");
    JsonNode sealed = sealedLine.path("sealed");
    String aadOfLine =
        String.join(
            "|",
            "aisolate-audit-seal/v1",
            text(sealedLine.path("space")),
            text(sealedLine.path("airlock")),
            text(sealedLine.path("version")),
            text(sealedLine.path("ts")),
            text(sealedLine.path("trace_id")),
            text(sealed.path("key_id")));
    JsonNode parts = sealed.path("parts");
    Map<String, String> opened = new LinkedHashMap<>();
    for (String name : List.of("question", "answer", "grounding", "request")) {
      if (parts.has(name)) opened.put(name, open(parts.get(name), lineKey, aadOfLine + "|" + name));
    }
    int call = 0;
    for (JsonNode tool : parts.path("tools")) {
      String name = "tools[" + call++ + "].args";
      if (!tool.isNull()) opened.put(name, open(tool, lineKey, aadOfLine + "|" + name));
    }
    return opened;
  }

  /**
   * The line's key, unwrapped.
   *
   * @throws GeneralSecurityException when the private key is not the one the line key was wrapped
   *     for, or the wrapped key was changed
   */
  public static byte[] lineKey(JsonNode sealedLine, byte[] privateKeyPkcs8)
      throws GeneralSecurityException {
    PrivateKey privateKey =
        KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(privateKeyPkcs8));
    Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
    rsa.init(Cipher.DECRYPT_MODE, privateKey, OAEP_SHA_256);
    return rsa.doFinal(base64(sealedLine.path("sealed").path("wrapped_key")));
  }

  private static String open(JsonNode part, SecretKey lineKey, String aad)
      throws GeneralSecurityException {
    Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
    aes.init(Cipher.DECRYPT_MODE, lineKey, new GCMParameterSpec(128, base64(part.path("n"))));
    aes.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
    return new String(aes.doFinal(base64(part.path("c"))), StandardCharsets.UTF_8);
  }

  private static byte[] base64(JsonNode text) {
    return Base64.getDecoder().decode(text.asString());
  }

  /** A missing trace id is the empty string. */
  private static String text(JsonNode field) {
    return field.isNull() || field.isMissingNode() ? "" : field.asString();
  }
}
