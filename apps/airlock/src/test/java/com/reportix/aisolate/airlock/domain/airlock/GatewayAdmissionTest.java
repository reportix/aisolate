package com.reportix.aisolate.airlock.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeys;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSink;
import com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.JsonNode;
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
        gateway: {models: [qwen], onBehalfOf: [reporting]}
      """;

  private static final Jwt INTERN =
      jwt(
          Map.of(
              "sub", "u-7",
              "azp", "acme-chat",
              "email", "ivy@example.com",
              "realm_access", Map.of("roles", List.of("intern"))));

  private static final Jwt EMPLOYEE =
      jwt(
          Map.of(
              "sub", "u-3",
              "azp", "acme-chat",
              "email", "eric@example.com",
              "realm_access", Map.of("roles", List.of("employee"))));

  /** The reporting system's own token: no e-mail, and listed in onBehalfOf. */
  private static final Jwt REPORTING =
      jwt(Map.of("sub", "service-account-reporting", "azp", "reporting"));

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

    // Act
    Throwable thrown =
        catchThrowable(() -> admission.admit("hr-acme", "hr-assistant", "gateway", INTERN, null));

    // Assert: no line could be kept, so none is written and no key is worth asking
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenADevelopmentInstall_whenAPersonTheAirlockAdmitsAsks_thenAdmittedWithNoKeyAsked()
      throws Exception {
    // Arrange: an ingest and clear text, as the controller tells a development install's pods
    GatewayAdmission admission = admission(clearInstall());

    // Act
    GatewayAdmission.Admission admitted =
        admission.admit("hr-acme", "hr-assistant", "gateway", EMPLOYEE, null);

    // Assert: admitted, its lines to be written in clear, so no key for the person
    assertThat(admitted.person().subject()).isEqualTo("u-3");
    assertThat(admitted.callerKey()).isNull();
    assertThat(admission.personKey(admitted)).isNull();
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenADevelopmentInstall_whenAListedClientNamesAPerson_thenNoKeyForEitherOfThem()
      throws Exception {
    // Arrange
    GatewayAdmission admission = admission(clearInstall());

    // Act
    GatewayAdmission.Admission admitted =
        admission.admit(
            "hr-acme",
            "hr-assistant",
            "gateway",
            REPORTING,
            "f3a9c1d2-5b7e-4c1a-9d3f-2e8b6a4c0d17");

    // Assert: the person the client named, asserted by it, and no key asked for either
    assertThat(admitted.person().subject()).isEqualTo("f3a9c1d2-5b7e-4c1a-9d3f-2e8b6a4c0d17");
    assertThat(admitted.person().assertedBy()).isEqualTo("reporting");
    assertThat(admission.personKey(admitted)).isNull();
    assertThat(backend.keyRequests()).isEmpty();
  }

  @Test
  void givenADevelopmentInstall_whenAPersonTheAirlockRefusesAsks_thenTheRefusalLineInClear()
      throws Exception {
    // Arrange
    GatewayAdmission admission = admission(clearInstall());

    // Act
    Throwable thrown =
        catchThrowable(() -> admission.admit("hr-acme", "hr-assistant", "gateway", INTERN, null));

    // Assert: refused with its line, clear as every line of the install, and no key asked
    assertThat(thrown).isInstanceOf(GatewayRefusal.class);
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.events()).hasSize(1);
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("event").asString()).isEqualTo("refusal");
    assertThat(line.path("reason").asString()).isEqualTo("role");
    assertThat(line.path("text").asString()).isEqualTo("clear");
    assertThat(line.has("sealed")).isFalse();
  }

  @ParameterizedTest
  @EnumSource(AuditText.class)
  void givenAPodWithoutAnIngest_whenAPersonTheAirlockAdmitsAsks_then503AndNoLine(AuditText text) {
    // Arrange: a headless pod, whatever its text says: a gateway's lines go to the backend or
    // nowhere, so it answers nobody
    AuditLog headless =
        new AuditLog(
            JsonMapper.builder().build(),
            new SimpleMeterRegistry(),
            AuditSink.OFF,
            true,
            AuditKeys.OFF,
            true,
            text);
    GatewayAdmission admission = admission(headless);

    // Act
    Throwable thrown =
        catchThrowable(() -> admission.admit("hr-acme", "hr-assistant", "gateway", EMPLOYEE, null));

    // Assert
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  /** A development install's pod: an ingest with room, clear text, and no keys. */
  private AuditLog clearInstall() throws IOException {
    Files.createDirectories(dir.resolve("buffer"));
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    return new AuditLog(
        JsonMapper.builder().build(),
        meters,
        new AuditSink(
            URI.create("http://127.0.0.1:9/v1/audit/events"),
            token(),
            dir.resolve("buffer"),
            1024 * 1024,
            true,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            meters),
        true,
        AuditKeys.OFF,
        true,
        AuditText.CLEAR);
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
    return admission(auditLog);
  }

  private static GatewayAdmission admission(AuditLog auditLog) {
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
