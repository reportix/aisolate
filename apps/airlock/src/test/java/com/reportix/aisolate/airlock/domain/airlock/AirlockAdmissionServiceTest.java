package com.reportix.aisolate.airlock.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSink;
import com.reportix.aisolate.airlock.support.AuditCapture;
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
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Discovery: each token sees the airlocks that admit one of its roles (a role of their space or one
 * of their own) and its client, each with its versions, none before its first deploy; a draft is
 * among them for its testers alone. In the fixtures the space lists ceo; hr-assistant lists
 * employee as its own role; founders-finance lists no role of its own.
 */
class AirlockAdmissionServiceTest {

  @RegisterExtension final AuditCapture audit = new AuditCapture();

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

  /**
   * A draft of hr-assistant, beside its v1, that eric tests. The airlock admits nora too, by the
   * space's ceo, and she is no tester.
   */
  private static final String HR_ASSISTANT_DRAFT =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: hr-assistant-trial}
      spec:
        airlock: hr-assistant
        version: trial
        llm: qwen
        prompt: You answer the testers.
        draft: {testers: [eric@example.com]}
      """;

  /**
   * An airlock of hr-acme people and a workflow tool both ask, with a published version and a draft
   * that eric tests.
   */
  private static final String PAY_DESK =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: pay-desk}
      spec:
        space: hr-acme
        displayName: Pay desk
        access: {roles: [employee], callers: ["*"], clients: [workflow-tool]}
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: pay-desk-v1}
      spec:
        airlock: pay-desk
        version: v1
        llm: qwen
        prompt: You answer pay questions.
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: pay-desk-trial}
      spec:
        airlock: pay-desk
        version: trial
        llm: qwen
        prompt: You answer the testers.
        draft: {testers: [eric@example.com]}
      """;

  /** The only version of travel-desk: a draft that eric tests. */
  private static final String TRAVEL_DESK_DRAFT =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: travel-desk-trial}
      spec:
        airlock: travel-desk
        version: trial
        llm: qwen
        prompt: You answer the testers.
        draft: {testers: [eric@example.com]}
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
      assertThatThrownBy(() -> service.admit("hr-acme", "hr-assistant", "v1", nora, "q"))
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
    AirlockDefinition airlock = admission.admit("hr-acme", "machine", "v1", machine("knime"), "q");

    // Assert
    assertThat(airlock.access().clients()).containsExactly("knime");
  }

  @Test
  void givenUnlistedMachineClient_whenAdmitting_thenRefusedNamingNoRolesAndTheClient() {
    // Arrange
    AirlockAdmissionService admission = service(MACHINE);

    // Act
    Throwable thrown =
        catchThrowable(() -> admission.admit("hr-acme", "machine", "v1", machine("n8n"), "q"));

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
        catchThrowable(() -> admission.admit("hr-acme", "chat-only", "v1", viaPartner, "q"));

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
    catchThrowable(() -> admission.admit("hr-acme", "machine", "v1", machine("n8n"), "q"));

    // Assert
    assertThat(recorded).extracting(AuditEvent::user).containsExactly("sa-1");
  }

  @Test
  void givenDraft_whenAnAdmittedNonTesterAsks_then403AndOneRefusalLineWithReasonTester() {
    // Arrange: the airlock admits nora, by the space's ceo; the draft's testers do not list her
    AirlockAdmissionService admission = service(HR_ASSISTANT_DRAFT);
    Jwt nora = jwt(token("nora@example.com", "ceo"));

    // Act
    Throwable thrown =
        catchThrowable(() ->
            admission.admit("hr-acme", "hr-assistant", "trial", nora, "What does Eric earn?"));

    // Assert: the exception the pod answers 403 with, and the one line that says why
    assertThat(thrown)
        .isInstanceOf(ForbiddenException.class)
        .hasMessage(
            "hr-acme/hr-assistant does not admit client acme-chat: not a tester of draft trial");
    assertThat(audit.lines()).hasSize(1);
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("event").asString()).isEqualTo("refusal");
    assertThat(line.path("outcome").asString()).isEqualTo("refused");
    assertThat(line.path("reason").asString()).isEqualTo("tester");
    assertThat(line.path("user").asString()).isEqualTo("nora@example.com");
    assertThat(line.path("airlock").asString()).isEqualTo("hr-assistant");
    assertThat(line.path("version").asString()).isEqualTo("trial");
    assertThat(line.path("question").asString()).isEqualTo("What does Eric earn?");
  }

  @Test
  void givenDraft_whenATokenWithAnEmptyEmailAsks_thenTheRefusalLineNamesTheEmailAsSent() {
    // Arrange: the token has an e-mail claim, the empty string. The schema's user is the claim as
    // sent and the sub only of a token without one; the Python airlock writes the same.
    AirlockAdmissionService admission = service(HR_ASSISTANT_DRAFT);
    Jwt emptyEmail = jwt(token("", "employee"));

    // Act
    Throwable thrown =
        catchThrowable(() -> admission.admit("hr-acme", "hr-assistant", "trial", emptyEmail, "q"));

    // Assert
    assertThat(thrown).isInstanceOf(ForbiddenException.class);
    assertThat(audit.lines()).hasSize(1);
    assertThat(audit.events().getFirst().path("reason").asString()).isEqualTo("tester");
    assertThat(audit.lines().getFirst()).contains("\"user\":\"\",");
  }

  @Test
  void givenDraft_whenItsTesterAsks_thenAdmitted() {
    // Arrange: eric holds the airlock's own role and is the draft's tester
    AirlockAdmissionService admission = service(HR_ASSISTANT_DRAFT);
    Jwt eric = jwt(token("eric@example.com", "employee"));

    // Act
    AirlockDefinition airlock = admission.admit("hr-acme", "hr-assistant", "trial", eric, "q");

    // Assert
    assertThat(airlock.version()).isEqualTo("trial");
    assertThat(airlock.testers()).containsExactly("eric@example.com");
    assertThat(audit.lines()).isEmpty();
  }

  static Stream<Arguments> askersOfPayDesk() {
    return Stream.of(
        arguments(
            named("its tester", token("eric@example.com", "employee")), List.of("trial", "v1")),
        arguments(named("an admitted non-tester", token("nora@example.com", "ceo")), List.of("v1")),
        arguments(
            named("a machine client", Map.of("sub", "sa-1", "azp", "workflow-tool")),
            List.of("v1")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("askersOfPayDesk")
  void givenAirlockWithADraftAndAPublishedVersion_whenListed_thenTheDraftOnlyToItsTesters(
      Map<String, Object> claims, List<String> expected) {
    // Arrange: pay-desk admits all three; only eric is a tester of its draft
    AirlockAdmissionService admission = service(PAY_DESK);

    // Act
    List<AirlockSummaryDTO> airlocks = admission.listAdmittedAirlocks(claims);

    // Assert: the published version to everyone the airlock admits, the draft to its tester
    assertThat(airlocks)
        .filteredOn(airlock -> airlock.id().equals("pay-desk"))
        .singleElement()
        .extracting(airlock -> airlock.versions().stream().map(v -> v.version()).toList())
        .isEqualTo(expected);
  }

  @Test
  void givenAirlockWhoseOnlyVersionIsADraft_whenANonTesterLists_thenTheAirlockIsNotListed() {
    // Arrange: travel-desk admits nora, by the space's ceo, and has nothing she may ask
    AirlockAdmissionService admission = service(TRAVEL_DESK, TRAVEL_DESK_DRAFT);

    // Act
    List<AirlockSummaryDTO> airlocks =
        admission.listAdmittedAirlocks(token("nora@example.com", "ceo"));

    // Assert: hidden from her like an airlock that refuses her, and listed to its tester
    assertThat(airlocks)
        .extracting(AirlockSummaryDTO::id)
        .containsExactly("hr-assistant", "founders-finance");
    assertThat(admission.listAdmittedAirlocks(token("eric@example.com", "employee")))
        .extracting(
            AirlockSummaryDTO::id, a -> a.versions().stream().map(v -> v.version()).toList())
        .containsExactly(
            tuple("hr-assistant", List.of("v1")), tuple("travel-desk", List.of("trial")));
  }

  private static Jwt machine(String azp) {
    return jwt(Map.of("sub", "sa-1", "azp", azp));
  }
}
