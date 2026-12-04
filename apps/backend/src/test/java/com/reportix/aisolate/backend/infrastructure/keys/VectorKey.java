package com.reportix.aisolate.backend.infrastructure.keys;

import com.reportix.aisolate.backend.support.SealedLines;
import java.util.Arrays;
import java.util.Base64;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * The shared vectors' key pair ({@code conformance/cases/audit/sealing.json}, its {@code key}) in
 * the key directory, wrapped under the tests' master key as the backend wraps a key it makes: the
 * vectors' lines are then a person's whose key the backend opens, as an install's are.
 */
public final class VectorKey {

  private VectorKey() {}

  /**
   * The vectors' key as the audit key of {@code subject}, under its key id {@code
   * pk_00000000000000a1}. A row already there is written again whole, so a test that changed it
   * leaves the next one the row as stored here.
   */
  public static void store(JdbcClient db, SecretKeyService keys, String subject) {
    JsonNode key = SealedLines.vectors().path("key");
    byte[] privateKey = Base64.getDecoder().decode(key.path("private_key").asString());
    byte[] wrapped;
    try {
      wrapped = keys.wrap(SecretKeyService.aad(subject, KeyPurpose.AUDIT_TEXT), privateKey);
    } finally {
      Arrays.fill(privateKey, (byte) 0);
    }
    db.sql(
            "INSERT INTO person_keys (key_id, subject, purpose, public_key, wrapped_key, provider,"
                + " master_key_ref) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (key_id) DO UPDATE SET"
                + " subject = EXCLUDED.subject, purpose = EXCLUDED.purpose, public_key ="
                + " EXCLUDED.public_key, wrapped_key = EXCLUDED.wrapped_key, provider ="
                + " EXCLUDED.provider, master_key_ref = EXCLUDED.master_key_ref")
        .params(
            key.path("key_id").asString(),
            subject,
            KeyPurpose.AUDIT_TEXT.wire(),
            Base64.getDecoder().decode(key.path("public_key").asString()),
            wrapped,
            SecretKeyService.PROVIDER,
            keys.masterKeyRef())
        .update();
  }
}
