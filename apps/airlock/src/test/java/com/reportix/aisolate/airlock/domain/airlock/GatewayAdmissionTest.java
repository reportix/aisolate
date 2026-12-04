package com.reportix.aisolate.airlock.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeys;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSink;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.Documents;
import com.reportix.aisolate.config.AuditText;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a gateway's admission decides before any person or client is judged; the rest, through the
 * endpoint, is GatewayAdmissionIntegrationTest's.
 */
class GatewayAdmissionTest {

  /** A gateway of hr-assistant, which admits employee and, through its space, ceo. */
  private static final String GATEWAY =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: hr-assistant-gateway}
      spec:
        airlock: hr-assistant
        version: gateway
        gateway: {models: [qwen]}
      """;

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @TempDir Path dir;

  private final AuditBackendStub backend = AuditBackendStub.start();

  @AfterEach
  void stopTheBackend() {
    backend.close();
  }

  @Test
  void givenAFullBuffer_whenAPersonTheAirlockRefusesAsks_then503BeforeAnyKeyAndNoLine()
      throws Exception {
    // Arrange: failing closed, one line fills the buffer and nothing drains it; an intern, whom
    // the airlock would refuse with a line
    AuditSink full = sink();
    full.offer("{}");
    GatewayAdmission admission = admission(full);
    Jwt intern =
        jwt(
            Map.of(
                "sub", "u-7",
                "azp", "acme-chat",
                "email", "ivy@example.com",
                "realm_access", Map.of("roles", List.of("intern"))));

    // Act
    Throwable thrown =
        catchThrowable(() -> admission.admit("hr-acme", "hr-assistant", "gateway", intern, null));

    // Assert: no line could be kept, so none is written and no key is worth asking
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  private GatewayAdmission admission(AuditSink sink) throws IOException {
    AuditLog auditLog =
        new AuditLog(
            JsonMapper.builder().build(),
            new SimpleMeterRegistry(),
            sink,
            true,
            new AuditKeys(backend.keysUrl(), token(), InstantSource.system()),
            true,
            AuditText.SEALED);
    return new GatewayAdmission(
        new DocumentsAirlockCatalog(Documents.parseWith(GATEWAY), null, null),
        new IdentityProperties("https://aisolate.example", Principal.DEFAULT_ROLES_CLAIM, null),
        auditLog,
        new ExchangeTracing(ObservationRegistry.NOOP));
  }

  /** A bound of one byte, and an ingest nobody listens on. */
  private AuditSink sink() throws IOException {
    Files.createDirectories(dir.resolve("buffer"));
    return new AuditSink(
        URI.create("http://127.0.0.1:9/v1/audit/events"),
        token(),
        dir.resolve("buffer"),
        1,
        true,
        Duration.ofSeconds(1),
        Duration.ofSeconds(1),
        new SimpleMeterRegistry());
  }

  private Path token() throws IOException {
    return Files.writeString(dir.resolve("token"), "the-ingest-token\n");
  }

  private static Jwt jwt(Map<String, Object> claims) {
    return Jwt.withTokenValue("t").header("alg", "none").claims(c -> c.putAll(claims)).build();
  }
}
