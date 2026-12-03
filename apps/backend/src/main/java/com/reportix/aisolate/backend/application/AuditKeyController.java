package com.reportix.aisolate.backend.application;

import com.reportix.aisolate.backend.domain.audit.AuditKeyService;
import com.reportix.aisolate.backend.infrastructure.audit.AuditIngestPort;
import java.util.Base64;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Where an airlock pod gets the public key it seals a person's audit lines with. No user calls it,
 * so it has no AIsolate UI role: the pod asks with its ingest token, which {@link
 * AuditKeyService#keyFor} checks against the version the request names. Served on the ingest port
 * alone ({@link AuditIngestPort}). In no transaction: a person's first key is made outside one.
 */
@RestController
@RequiredArgsConstructor
public class AuditKeyController {

  private static final String BEARER = "Bearer ";

  /**
   * How a pod wraps a line's key under the public key: RSA-OAEP with SHA-256. The airlock compares
   * with the same text, written again here because the backend does not depend on the airlock.
   */
  static final String ALGORITHM = "RSA-OAEP-256";

  private final AuditKeyService keys;

  /**
   * @param publicKey the key's DER SubjectPublicKeyInfo, in standard base64 with padding
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Key(String keyId, String publicKey, String algorithm) {}

  // The body is not required here: without one the answer is still the 401 or the 400 of the
  // service, in its order.
  @PostMapping(path = AuditIngestPort.KEYS_PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
  public Key keyFor(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestBody(required = false) String request) {
    String token =
        authorization != null && authorization.startsWith(BEARER)
            ? authorization.substring(BEARER.length()).strip()
            : null;
    AuditKeyService.Issued issued = keys.keyFor(token, request);
    return new Key(
        issued.keyId(), Base64.getEncoder().encodeToString(issued.publicKey()), ALGORITHM);
  }
}
