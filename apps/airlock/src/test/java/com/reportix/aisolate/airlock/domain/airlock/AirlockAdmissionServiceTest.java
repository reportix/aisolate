package com.reportix.aisolate.airlock.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSink;
import com.reportix.aisolate.airlock.support.Documents;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.json.JsonMapper;

/**
 * Discovery: each token sees the airlocks that admit one of its roles (a role of their space or one
 * of their own) and its client, each with its versions, none before its first deploy. In the
 * fixtures the space lists ceo; hr-assistant lists employee as its own role; founders-finance lists
 * no role of its own.
 */
class AirlockAdmissionServiceTest {

  /** An airlock of hr-acme created before its first deploy, listing employee as its own role. */
  private static final String TRAVEL_DESK =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: travel-desk}
      spec:
        space: hr-acme
        displayName: Travel desk
        access: {roles: [employee], callers: ["*"]}
      """;

  /** An airlock of hr-acme listing employee, asked through the Acme chat alone. */
  private static final String CHAT_ONLY =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: chat-only}
      spec:
        space: hr-acme
        displayName: Chat only
        access: {roles: [employee], callers: [acme-chat]}
      """;

  /** An airlock of hr-acme a workflow tool asks as itself, with no user behind its token. */
  private static final String MACHINE =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: machine}
      spec:
        space: hr-acme
        displayName: Machine
        access: {roles: [], callers: [acme-chat], clients: [knime]}
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: machine-v1}
      spec:
        airlock: machine
        version: v1
        llm: qwen
        prompt: You answer the workflow tool.
      """;

  /** The one version of chat-only, once deployed. */
  private static final String CHAT_ONLY_V1 =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: chat-only-v1}
      spec:
        airlock: chat-only
        version: v1
        llm: qwen
        prompt: You answer the chat.
      """;

  @Test
  void givenTheAuditBufferFullAndFailingClosed_whenAdmitting_thenAuditUnavailableBeforeAnyCheck(
      @TempDir Path buffer) throws Exception {
    // Arrange: the backend never answers, and one line fills the buffer
    AuditSink full =
        new AuditSink(
            URI.create("http://127.0.0.1:9/v1/audit/events"),
            buffer.resolve("token"),
            buffer,
            1,
            true,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1));
    full.start();
    full.offer("{}");
    AirlockAdmissionService service =
        service(new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry(), full, true));
    Jwt nora = jwt(token("nora@example.com", "ceo"));

    try {
      // Act / Assert: an admitted question's line could not be kept
      assertThatThrownBy(() -> service.admit("hr-acme", "hr-assistant", "v1", nora, "q", null))
          .isInstanceOf(AuditUnavailableException.class);
    } finally {
      full.close();
    }
  }

  private static AirlockAdmissionService service(String... moreDocuments) {
    return service(
        new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()), moreDocuments);
  }

  private static AirlockAdmissionService service(AuditLog auditLog, String... moreDocuments) {
    AirlockCatalog catalog =
        new DocumentsAirlockCatalog(Documents.parseWith(moreDocuments), null, null);
    IdentityProperties properties =
        new IdentityProperties("https://aisolate.example", Principal.DEFAULT_ROLES_CLAIM, null);
    return new AirlockAdmissionService(
        catalog, properties, auditLog, new ExchangeTracing(ObservationRegistry.NOOP));
  }

  private static Map<String, Object> token(String email, String... roles) {
    return Map.of(
        "sub",
        "u-1",
        "azp",
        "acme-chat",
        "email",
        email,
        "realm_access",
        Map.of("roles", List.of(roles)));
  }

  private static Jwt jwt(Map<String, Object> claims) {
    return Jwt.withTokenValue("t").header("alg", "none").claims(c -> c.putAll(claims)).build();
  }

  @Test
  void givenEmployeeOnOneAirlock_whenListed_thenThatAirlockAlone() {
    // Arrange: eric holds hr-assistant's own role, not the space's
    AirlockAdmissionService admission = service();
    Map<String, Object> eric = token("eric@example.com", "employee");

    // Act
    List<AirlockSummaryDTO> airlocks = admission.listAdmittedAirlocks(eric);

    // Assert: the airlock admits him, so its versions' endpoints and tools are his to see
    assertThat(airlocks)
        .containsExactly(
            new AirlockSummaryDTO(
                "hr-assistant",
                "hr-acme",
                "Acme HR assistant",
                "Answers people, pay and HR document questions.",
                List.of(
                    new AirlockSummaryDTO.Version(
                        "v1",
                        "First version of the HR assistant.",
                        "https://aisolate.example/v1/spaces/hr-acme/airlocks/hr-assistant/versions/v1/chat",
                        List.of("read_records", "aggregate_records")))));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "employee|hr-assistant,travel-desk",
        "ceo|hr-assistant,founders-finance,travel-desk",
        "CEO|''",
        "intern|''"
      })
  void givenRolesOfTheSpaceAndOfOneAirlock_whenListed_thenExactlyTheAirlocksTheUnionAdmits(
      String role, String expected) {
    // Arrange: ceo inherits every airlock from the space, employee is listed on two of them; roles
    // match exactly
    AirlockAdmissionService admission = service(TRAVEL_DESK);

    // Act
    List<AirlockSummaryDTO> airlocks = admission.listAdmittedAirlocks(token("u@example.com", role));

    // Assert
    assertThat(airlocks)
        .extracting(AirlockSummaryDTO::id)
        .containsExactlyElementsOf(expected.isEmpty() ? List.of() : List.of(expected.split(",")));
  }

  @Test
  void givenClientTheAirlockDoesNotList_whenListed_thenHidden() {
    // Arrange: eric asks through partner-app; chat-only lists him but not that client
    AirlockAdmissionService admission = service(CHAT_ONLY);
    Map<String, Object> viaPartner =
        Map.of(
            "sub",
            "u-1",
            "azp",
            "partner-app",
            "email",
            "eric@example.com",
            "realm_access",
            Map.of("roles", List.of("employee")));

    // Act
    List<AirlockSummaryDTO> airlocks = admission.listAdmittedAirlocks(viaPartner);

    // Assert: hidden from that client, listed through the chat, without versions before its deploy
    assertThat(airlocks).extracting(AirlockSummaryDTO::id).containsExactly("hr-assistant");
    assertThat(admission.listAdmittedAirlocks(token("eric@example.com", "employee")))
        .extracting(
            AirlockSummaryDTO::id, a -> a.versions().stream().map(v -> v.version()).toList())
        .containsExactly(tuple("hr-assistant", List.of("v1")), tuple("chat-only", List.of()));
  }

  @ParameterizedTest
  @CsvSource({"knime,machine", "n8n,''"})
  void givenTokenWithoutEmail_whenListed_thenOnlyTheAirlockListingItsClient(
      String azp, String expected) {
    // Arrange: no user behind the token, only its client
    AirlockAdmissionService admission = service(MACHINE);

    // Act
    List<AirlockSummaryDTO> airlocks =
        admission.listAdmittedAirlocks(Map.of("sub", "sa-1", "azp", azp));

    // Assert
    assertThat(airlocks)
        .extracting(AirlockSummaryDTO::id)
        .containsExactlyElementsOf(expected.isEmpty() ? List.of() : List.of(expected));
  }

  @Test
  void givenListedMachineClient_whenAdmitting_thenAdmitted() {
    // Arrange
    AirlockAdmissionService admission = service(MACHINE);

    // Act
    AirlockDefinition airlock =
        admission.admit("hr-acme", "machine", "v1", machine("knime"), "q", null);

    // Assert
    assertThat(airlock.access().clients()).containsExactly("knime");
  }

  @Test
  void givenUnlistedMachineClient_whenAdmitting_thenRefusedNamingNoRolesAndTheClient() {
    // Arrange
    AirlockAdmissionService admission = service(MACHINE);

    // Act
    Throwable thrown =
        catchThrowable(
            () -> admission.admit("hr-acme", "machine", "v1", machine("n8n"), "q", null));

    // Assert: no roles, so ROLE comes first
    assertThat(thrown)
        .isInstanceOf(ForbiddenException.class)
        .hasMessage("hr-acme/machine does not admit roles [] from client n8n");
  }

  @Test
  void givenRoleOfTheSpaceFromUnlistedCaller_whenAdmitting_thenRefusedNamingTheClient() {
    // Arrange: nora holds ceo, but this deployed airlock lists acme-chat alone
    AirlockAdmissionService admission = service(CHAT_ONLY + CHAT_ONLY_V1);
    Jwt viaPartner =
        jwt(
            Map.of(
                "sub",
                "u-1",
                "azp",
                "partner-app",
                "email",
                "nora@example.com",
                "realm_access",
                Map.of("roles", List.of("ceo"))));

    // Act
    Throwable thrown =
        catchThrowable(() -> admission.admit("hr-acme", "chat-only", "v1", viaPartner, "q", null));

    // Assert
    assertThat(thrown)
        .isInstanceOf(ForbiddenException.class)
        .hasMessage("hr-acme/chat-only does not admit client partner-app");
  }

  @Test
  void givenTokenWithoutEmail_whenRefused_thenAuditUserIsSub() {
    // Arrange
    List<AuditEvent> recorded = new ArrayList<>();
    AuditLog capturing =
        new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()) {
          @Override
          public void record(AuditEvent event) {
            recorded.add(event);
          }
        };
    AirlockAdmissionService admission = service(capturing, MACHINE);

    // Act
    catchThrowable(() -> admission.admit("hr-acme", "machine", "v1", machine("n8n"), "q", null));

    // Assert
    assertThat(recorded).extracting(AuditEvent::user).containsExactly("sa-1");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10")
  void givenARefusedRequestThatNamedAConversation_whenRefused_thenTheLineNamesIt(
      String conversation) {
    // Arrange: n8n is not among the clients machine lists
    List<AuditEvent> recorded = new ArrayList<>();
    AuditLog capturing =
        new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()) {
          @Override
          public void record(AuditEvent event) {
            recorded.add(event);
          }
        };
    AirlockAdmissionService admission = service(capturing, MACHINE);

    // Act
    catchThrowable(
        () -> admission.admit("hr-acme", "machine", "v1", machine("n8n"), "q", conversation));

    // Assert: the id the request named, whatever the airlock keeps; none named is null
    assertThat(recorded).extracting(AuditEvent::conversation).containsExactly(conversation);
  }

  private static Jwt machine(String azp) {
    return jwt(Map.of("sub", "sa-1", "azp", azp));
  }
}
