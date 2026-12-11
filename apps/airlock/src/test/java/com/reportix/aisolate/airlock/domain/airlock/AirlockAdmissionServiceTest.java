package com.reportix.aisolate.airlock.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeys;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSink;
import com.reportix.aisolate.airlock.domain.chat.audit.RequestFormat;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.Documents;
import com.reportix.aisolate.airlock.support.Observations;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.config.AuditText;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Discovery: each token sees the airlocks that admit one of its roles (a role of their space or one
 * of their own) and its client, each with its versions, none before its first deploy; a draft is
 * among them for its testers alone. An airlock whose door admits the token is listed too, each
 * version with the door's endpoint beside its chat's. In the fixtures the space lists ceo;
 * hr-assistant lists employee as its own role; founders-finance lists no role of its own.
 *
 * <p>Admission: on a pod with an ingest it takes the asker's audit key, from a stub of the
 * backend's key endpoint, after the buffer and the airlock are checked and before the roles are.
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

  /**
   * A gateway of hr-assistant, beside its v1: callers send it their own messages for the models it
   * names, a global one after the space's.
   */
  private static final String HR_ASSISTANT_GATEWAY =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: hr-assistant-gateway}
      spec:
        airlock: hr-assistant
        version: gateway
        description: The models, for the HR team's own tools.
        gateway: {models: [qwen, nomic]}
      """;

  @TempDir Path dir;

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final AuditBackendStub backend = AuditBackendStub.start();

  @AfterEach
  void stopTheBackend() {
    backend.close();
  }

  @Test
  void givenAFullBuffer_whenAsked_thenUnavailableBeforeAnyKeyIsAsked() throws Exception {
    // Arrange: failing closed, and one line fills the buffer
    AuditSink full = sink(1, true);
    full.offer("{}");
    AirlockAdmissionService service = service(sealing(full, true));
    Jwt nora = jwt(token("nora@example.com", "ceo"));

    // Act
    Throwable thrown =
        catchThrowable(() -> service.admit("hr-acme", "hr-assistant", "v1", nora, "q", null));

    // Assert: an admitted question's line could not be kept, so its key is not worth asking
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(backend.keyRequests()).isEmpty();
  }

  @Test
  void givenAnUnknownAirlock_whenAsked_thenNotFoundBeforeAnyKeyIsAsked() throws Exception {
    // Arrange: a 404 writes no line, so it needs no key
    AirlockAdmissionService service = service(sealing(sink(1024, true), true));
    Jwt nora = jwt(token("nora@example.com", "ceo"));

    // Act
    Throwable thrown =
        catchThrowable(() -> service.admit("hr-acme", "no-such", "v1", nora, "q", null));

    // Assert
    assertThat(thrown).isInstanceOf(AirlockNotFoundException.class);
    assertThat(backend.keyRequests()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"ceo", "intern"})
  void givenAGateway_whenItsChatPathIsAsked_thenNotFoundAsAnUnknownVersionAndNoKeyOrLine(
      String role) throws Exception {
    // Arrange: ceo is admitted by hr-assistant, intern refused; neither gets past the version
    AirlockAdmissionService service =
        service(sealing(sink(1024, true), true), HR_ASSISTANT_GATEWAY);
    Jwt asker = jwt(token("u@example.com", role));

    // Act
    Throwable thrown =
        catchThrowable(() ->
            service.admit(
                "hr-acme", "hr-assistant", "gateway", asker, "What does Eric earn?", null));

    // Assert: a gateway answers on its OpenAI paths alone; its chat path is no version, so
    // nothing is admitted, refused or written
    assertThat(thrown)
        .isInstanceOf(AirlockNotFoundException.class)
        .hasMessage("no airlock hr-acme/hr-assistant/gateway");
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
  }

  static Stream<Arguments> persons() {
    return Stream.of(
        arguments(
            named("a person with an e-mail", token("nora@example.com", "ceo")),
            "hr-assistant",
            "u-1"),
        arguments(
            named("a machine client", Map.<String, Object>of("sub", "sa-1", "azp", "knime")),
            "machine",
            "sa-1"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("persons")
  void givenAPerson_whenAdmitted_thenTheKeyOfTheirSubIsAsked(
      Map<String, Object> claims, String airlock, String sub) throws Exception {
    // Arrange
    AirlockAdmissionService service = service(sealing(sink(1024, true), true), MACHINE);

    // Act
    Admitted admitted = service.admit("hr-acme", airlock, "v1", jwt(claims), "q", null);

    // Assert: the person is the token's sub, never the e-mail, which can change hands
    assertThat(backend.keyRequests()).hasSize(1);
    JsonNode asked = backend.keyRequests().getFirst().body();
    assertThat(asked.path("subject").asString()).isEqualTo(sub);
    assertThat(asked.path("space").asString()).isEqualTo("hr-acme");
    assertThat(asked.path("airlock").asString()).isEqualTo(airlock);
    assertThat(asked.path("version").asString()).isEqualTo("v1");
    assertThat(admitted.airlock().id()).isEqualTo(airlock);
    assertThat(admitted.sealingKey().keyId()).isEqualTo(AuditBackendStub.KEY_ID);
  }

  @ParameterizedTest
  @ValueSource(strings = {"ceo", "intern"})
  void givenNoKeyAndFailClosed_whenAsked_thenAuditUnavailableAndNoLine(String role)
      throws Exception {
    // Arrange: ceo would be admitted, intern refused; the backend makes no key now
    backend.answerKeys(503, "");
    AirlockAdmissionService service = service(sealing(sink(1024, true), true));
    Jwt asker = jwt(token("u@example.com", role));

    // Act
    Throwable thrown =
        catchThrowable(() -> service.admit("hr-acme", "hr-assistant", "v1", asker, "q", null));

    // Assert: refused before the role is looked at, and no line, sealed or clear
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
  }

  @Test
  void givenARefusedRole_whenAsked_thenItsRefusalIsSealed() throws Exception {
    // Arrange: a valid token, so the person is known and the refusal sealed for them
    AirlockAdmissionService service = service(sealing(sink(1024, true), true));
    Jwt intern = jwt(token("u@example.com", "intern"));

    // Act
    Throwable thrown =
        catchThrowable(() ->
            service.admit("hr-acme", "hr-assistant", "v1", intern, "What does Eric earn?", null));

    // Assert
    assertThat(thrown).isInstanceOf(ForbiddenException.class);
    assertThat(audit.lines())
        .hasSize(1)
        .allSatisfy(line -> assertThat(line).doesNotContain("What does Eric earn?"));
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(line.path("outcome").asString()).isEqualTo("refused");
    assertThat(SealOpener.open(line, AuditBackendStub.privateKey()))
        .containsEntry("question", "\"What does Eric earn?\"");
  }

  @Test
  void givenDraft_whenAnAdmittedNonTesterAsks_thenItsRefusalIsSealed() throws Exception {
    // Arrange: the airlock admits nora, by the space's ceo; the draft's testers do not list her
    AirlockAdmissionService service = service(sealing(sink(1024, true), true), HR_ASSISTANT_DRAFT);
    Jwt nora = jwt(token("nora@example.com", "ceo"));

    // Act
    Throwable thrown =
        catchThrowable(() ->
            service.admit("hr-acme", "hr-assistant", "trial", nora, "What does Eric earn?", null));

    // Assert: sealed for her as a refused role's line is, its reason readable beside it
    assertThat(thrown).isInstanceOf(ForbiddenException.class);
    assertThat(audit.lines())
        .hasSize(1)
        .allSatisfy(line -> assertThat(line).doesNotContain("What does Eric earn?"));
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(line.path("reason").asString()).isEqualTo("tester");
    assertThat(SealOpener.open(line, AuditBackendStub.privateKey()))
        .containsEntry("question", "\"What does Eric earn?\"");
  }

  @Test
  void givenNoKeyAndNotFailingClosed_whenARoleIsRefused_thenForbiddenAndTheLineIsDropped()
      throws Exception {
    // Arrange
    backend.answerKeys(503, "");
    AirlockAdmissionService service = service(sealing(sink(1024, false), false));
    Jwt intern = jwt(token("u@example.com", "intern"));

    // Act
    Throwable thrown =
        catchThrowable(() -> service.admit("hr-acme", "hr-assistant", "v1", intern, "q", null));

    // Assert: the refusal stands; its line is dropped and counted, never written in clear
    assertThat(thrown).isInstanceOf(ForbiddenException.class);
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
    assertThat(meters.counter("aisolate.audit.dropped").count()).isEqualTo(1);
  }

  static Stream<Arguments> refusedHistoryRequests() {
    return Stream.of(
        arguments(
            named("no role of the airlock's", token("u@example.com", "intern")),
            "v1",
            "hr-acme/hr-assistant does not admit roles [intern] from client acme-chat"),
        arguments(
            named("an admitted person who is no tester", token("nora@example.com", "ceo")),
            "trial",
            "hr-acme/hr-assistant does not admit client acme-chat: not a tester of draft trial"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusedHistoryRequests")
  void givenAHistoryRequestRefused_whenAdmitted_thenNoLineAndNoKey(
      Map<String, Object> claims, String version, String refusal) throws Exception {
    // Arrange: a pod that seals, so a question's refusal would ask for a key and write a line
    AirlockAdmissionService service = service(sealing(sink(1024, true), true), HR_ASSISTANT_DRAFT);

    // Act
    Throwable thrown =
        catchThrowable(
            () -> service.admitToHistory("hr-acme", "hr-assistant", version, jwt(claims)));

    // Assert: refused as a question is; the audit trail records exchanges, and reading one's
    // history is none
    assertThat(thrown).isInstanceOf(ForbiddenException.class).hasMessage(refusal);
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
  }

  @Test
  void givenAFullBuffer_whenAHistoryRequestIsAdmitted_thenTheVersionWithoutAKey() throws Exception {
    // Arrange: failing closed, and the buffer full, which refuses every question
    AuditSink full = sink(1, true);
    full.offer("{}");
    AirlockAdmissionService service = service(sealing(full, true));
    Jwt nora = jwt(token("nora@example.com", "ceo"));

    // Act
    AirlockDefinition admitted = service.admitToHistory("hr-acme", "hr-assistant", "v1", nora);

    // Assert: a history request writes no line, so it does not wait on the trail
    assertThat(admitted.id()).isEqualTo("hr-assistant");
    assertThat(admitted.version()).isEqualTo("v1");
    assertThat(backend.keyRequests()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"ceo", "intern"})
  void givenAGateway_whenAHistoryRequestIsAdmitted_thenNotFoundAsAnUnknownVersion(String role)
      throws Exception {
    // Arrange: ceo is admitted by hr-assistant, intern refused; neither gets past the version
    AirlockAdmissionService service =
        service(sealing(sink(1024, true), true), HR_ASSISTANT_GATEWAY);
    Jwt asker = jwt(token("u@example.com", role));

    // Act
    Throwable thrown =
        catchThrowable(() -> service.admitToHistory("hr-acme", "hr-assistant", "gateway", asker));

    // Assert: a gateway keeps no conversations; its history path is no version, like its chat
    // path, so nothing is admitted or refused, and no key asked
    assertThat(thrown)
        .isInstanceOf(AirlockNotFoundException.class)
        .hasMessage("no airlock hr-acme/hr-assistant/gateway");
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({"hr-acme, no-such, v1", "hr-acme, hr-assistant, v9", "other-space, hr-assistant, v1"})
  void givenAnUnknownVersion_whenAHistoryRequestIsAdmitted_thenNotFound(
      String space, String airlock, String version) {
    // Arrange
    AirlockAdmissionService service = service();
    Jwt nora = jwt(token("nora@example.com", "ceo"));

    // Act
    Throwable thrown = catchThrowable(() -> service.admitToHistory(space, airlock, version, nora));

    // Assert: the version is looked up before the token, as for a question
    assertThat(thrown).isInstanceOf(AirlockNotFoundException.class);
  }

  /** A pod with an ingest, its keys asked of the stub. Nothing sends, so the buffer keeps lines. */
  private AuditLog sealing(AuditSink sink, boolean failClosed) throws IOException {
    return new AuditLog(
        JsonMapper.builder().build(),
        meters,
        sink,
        true,
        new AuditKeys(backend.keysUrl(), token(), InstantSource.system()),
        failClosed,
        AuditText.SEALED);
  }

  private AuditSink sink(long maxBytes, boolean failClosed) throws IOException {
    Files.createDirectories(dir.resolve("buffer"));
    return new AuditSink(
        URI.create("http://127.0.0.1:9/v1/audit/events"),
        token(),
        dir.resolve("buffer"),
        maxBytes,
        failClosed,
        Duration.ofSeconds(1),
        Duration.ofSeconds(1),
        meters);
  }

  private Path token() throws IOException {
    return Files.writeString(dir.resolve("token"), "the-ingest-token\n");
  }

  private List<String> buffered() throws IOException {
    try (Stream<Path> files = Files.list(dir.resolve("buffer"))) {
      return files.map(Path::toString).toList();
    }
  }

  private static AirlockAdmissionService service(String... moreDocuments) {
    return service(
        new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()), moreDocuments);
  }

  private static AirlockAdmissionService service(AuditLog auditLog, String... moreDocuments) {
    return service(
        auditLog, new DocumentsAirlockCatalog(Documents.parseWith(moreDocuments), null, null));
  }

  private static AirlockAdmissionService service(AirlockCatalog catalog) {
    return service(new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()), catalog);
  }

  private static AirlockAdmissionService service(AuditLog auditLog, AirlockCatalog catalog) {
    return service(auditLog, catalog, ObservationRegistry.NOOP);
  }

  private static AirlockAdmissionService service(
      AuditLog auditLog, AirlockCatalog catalog, ObservationRegistry observations) {
    IdentityProperties properties =
        new IdentityProperties("https://aisolate.example", Principal.DEFAULT_ROLES_CLAIM, null);
    return new AirlockAdmissionService(
        catalog, properties, auditLog, new ExchangeTracing(observations));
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
                false,
                List.of(
                    new AirlockSummaryDTO.Version(
                        "v1",
                        "First version of the HR assistant.",
                        "chat",
                        "https://aisolate.example/v1/spaces/hr-acme/airlocks/hr-assistant/versions/v1/chat",
                        List.of("read_records", "aggregate_records"),
                        null,
                        null))));
  }

  @Test
  void givenAChatVersionAndAGateway_whenListed_thenEachWithItsKindEndpointAndWhatItServes() {
    // Arrange: eric holds hr-assistant's own role, which admits him to both of its versions
    AirlockAdmissionService admission = service(HR_ASSISTANT_GATEWAY);

    // Act
    List<AirlockSummaryDTO> airlocks =
        admission.listAdmittedAirlocks(token("eric@example.com", "employee"));

    // Assert: the chat version's chat path and tools; the gateway's OpenAI base URL, which a
    // caller's client appends its paths to, and its models in their order, no tools
    assertThat(airlocks)
        .singleElement()
        .extracting(AirlockSummaryDTO::versions)
        .isEqualTo(
            List.of(
                new AirlockSummaryDTO.Version(
                    "gateway",
                    "The models, for the HR team's own tools.",
                    "gateway",
                    "https://aisolate.example/v1/spaces/hr-acme/airlocks/hr-assistant/versions/gateway/openai/v1",
                    null,
                    null,
                    List.of("qwen", "nomic")),
                new AirlockSummaryDTO.Version(
                    "v1",
                    "First version of the HR assistant.",
                    "chat",
                    "https://aisolate.example/v1/spaces/hr-acme/airlocks/hr-assistant/versions/v1/chat",
                    List.of("read_records", "aggregate_records"),
                    null,
                    null)));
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
    Admitted admitted = admission.admit("hr-acme", "machine", "v1", machine("knime"), "q", null);

    // Assert
    assertThat(admitted.airlock().access().clients()).containsExactly("knime");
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
          public void record(AuditEvent event, SealingKey key) {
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
          public void record(AuditEvent event, SealingKey key) {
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

  @Test
  void givenAnOpenAiRequestTheAirlockRefuses_whenAdmitted_thenItsRefusalLineNamesTheFormat() {
    // Arrange: hr-assistant admits employee and the space's ceo, not an intern; the request came
    // in OpenAI's format without system text
    AirlockAdmissionService admission = service();
    Jwt intern = jwt(token("u@example.com", "intern"));

    // Act
    Throwable thrown =
        catchThrowable(() ->
            admission.admit(
                "hr-acme", "hr-assistant", "v1", intern, "q", null, RequestFormat.openAi(false)));

    // Assert: 403, and its one line names the format after client and no system text at all
    assertThat(thrown).isInstanceOf(ForbiddenException.class);
    assertThat(audit.lines()).hasSize(1);
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("event").asString()).isEqualTo("refusal");
    assertThat(line.path("reason").asString()).isEqualTo("role");
    assertThat(line.path("format").asString()).isEqualTo("openai");
    assertThat(line.has("caller_system_text")).isFalse();
    assertThat(line.propertyNames())
        .containsSubsequence("client", "format", "conversation", "text");
  }

  @Test
  void givenDraft_whenAnAdmittedNonTesterAsks_then403AndOneRefusalLineWithReasonTester() {
    // Arrange: the airlock admits nora, by the space's ceo; the draft's testers do not list her
    AirlockAdmissionService admission = service(HR_ASSISTANT_DRAFT);
    Jwt nora = jwt(token("nora@example.com", "ceo"));

    // Act
    Throwable thrown =
        catchThrowable(() ->
            admission.admit(
                "hr-acme", "hr-assistant", "trial", nora, "What does Eric earn?", null));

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

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10")
  void givenDraft_whenAnAdmittedNonTesterAsksInAConversation_thenTheTesterRefusalNamesIt(
      String conversation) {
    // Arrange: the airlock admits nora, by the space's ceo; the draft's testers do not list her
    AirlockAdmissionService admission = service(HR_ASSISTANT_DRAFT);
    Jwt nora = jwt(token("nora@example.com", "ceo"));

    // Act
    catchThrowable(() ->
        admission.admit(
            "hr-acme", "hr-assistant", "trial", nora, "What does Eric earn?", conversation));

    // Assert: the id the request named, null when none, right after client as on every line
    assertThat(audit.lines()).hasSize(1);
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("reason").asString()).isEqualTo("tester");
    assertThat(line.has("conversation")).isTrue();
    assertThat(line.path("conversation").isNull() ? null : line.path("conversation").asString())
        .isEqualTo(conversation);
    assertThat(line.propertyNames()).containsSubsequence("client", "conversation", "text");
  }

  @Test
  void givenDraft_whenATokenWithAnEmptyEmailAsks_thenTheRefusalLineNamesTheEmailAsSent() {
    // Arrange: the token has an e-mail claim, the empty string. The schema's user is the claim as
    // sent and the sub only of a token without one; the Python airlock writes the same.
    AirlockAdmissionService admission = service(HR_ASSISTANT_DRAFT);
    Jwt emptyEmail = jwt(token("", "employee"));

    // Act
    Throwable thrown =
        catchThrowable(
            () -> admission.admit("hr-acme", "hr-assistant", "trial", emptyEmail, "q", null));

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
    Admitted admitted = admission.admit("hr-acme", "hr-assistant", "trial", eric, "q", null);

    // Assert
    assertThat(admitted.airlock().version()).isEqualTo("trial");
    assertThat(admitted.airlock().testers()).containsExactly("eric@example.com");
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

  /**
   * An airlock of hr-acme listing employee, whose tools agents reaches through the door; its chat
   * is asked through the Acme chat, and studio is a client of both. Of its machine clients,
   * reporting may call its tools too, workflow-tool asks its chat alone. A published version and a
   * draft that eric tests.
   */
  private static final String TOOLS_DESK =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: tools-desk}
      spec:
        space: hr-acme
        displayName: Tools desk
        access:
          roles: [employee]
          callers: [acme-chat, studio]
          clients: [workflow-tool, reporting]
          toolCallers: [agents, studio, reporting]
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: tools-desk-v1}
      spec:
        airlock: tools-desk
        version: v1
        llm: qwen
        prompt: You answer through the door.
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: tools-desk-trial}
      spec:
        airlock: tools-desk
        version: trial
        llm: qwen
        prompt: You answer the testers.
        draft: {testers: [eric@example.com]}
      """;

  /** A gateway of tools desk, an airlock that names tool callers. */
  private static final String TOOLS_DESK_GATEWAY =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: tools-desk-models}
      spec:
        airlock: tools-desk
        version: models
        gateway: {models: [qwen]}
      """;

  @Test
  void givenAGatewayOfAnAirlockWithToolCallers_whenAToolCallerKnocks_thenNotFoundAndNoKeyNorLine()
      throws Exception {
    // Arrange: eric holds tools desk's role and comes through agents, one of its tool callers; the
    // version he names is a gateway, which runs no tool and no MCP server
    AirlockAdmissionService service =
        service(sealing(sink(1024, true), true), TOOLS_DESK, TOOLS_DESK_GATEWAY);
    Jwt eric = through("agents", "eric@example.com", "employee");

    // Act
    Throwable thrown =
        catchThrowable(
            () -> service.admitToTools("hr-acme", "tools-desk", "models", eric, TOOLS_LIST));

    // Assert: unknown here, as a version without a door is: no key asked, no line
    assertThat(thrown)
        .isInstanceOf(AirlockNotFoundException.class)
        .hasMessage("no airlock hr-acme/tools-desk/models");
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenAGatewayOfAnAirlockWithToolCallers_whenATokenTheDoorAloneAdmitsLists_thenNotListed() {
    // Arrange: agents is a tool caller of tools desk and none of its callers, so its door admits
    // eric through agents and its chat does not; a gateway has no door
    AirlockAdmissionService admission = service(TOOLS_DESK, TOOLS_DESK_GATEWAY);

    // Act
    List<AirlockSummaryDTO> airlocks =
        admission.listAdmittedAirlocks(person("agents", "eric@example.com", "employee"));

    // Assert: tools desk's chat versions with their door, and no gateway
    assertThat(airlocks)
        .filteredOn(airlock -> airlock.id().equals("tools-desk"))
        .singleElement()
        .extracting(AirlockSummaryDTO::versions)
        .asInstanceOf(InstanceOfAssertFactories.list(AirlockSummaryDTO.Version.class))
        .extracting(AirlockSummaryDTO.Version::version)
        .doesNotContain("models")
        .contains("v1");
  }

  @Test
  void givenAGatewayOfAnAirlockWithToolCallers_whenATokenItsChatAdmitsLists_thenListedWithNoDoor() {
    // Arrange: studio is both a caller and a tool caller of tools desk
    AirlockAdmissionService admission = service(TOOLS_DESK, TOOLS_DESK_GATEWAY);

    // Act
    List<AirlockSummaryDTO> airlocks =
        admission.listAdmittedAirlocks(person("studio", "eric@example.com", "employee"));

    // Assert: the gateway with its OpenAI base URL and no door's endpoint; the chat version's door
    // named beside it
    List<AirlockSummaryDTO.Version> versions =
        airlocks.stream()
            .filter(airlock -> airlock.id().equals("tools-desk"))
            .findFirst()
            .orElseThrow()
            .versions();
    AirlockSummaryDTO.Version gateway =
        versions.stream().filter(v -> v.version().equals("models")).findFirst().orElseThrow();
    assertThat(gateway.kind()).isEqualTo(AirlockSummaryDTO.Version.GATEWAY);
    assertThat(gateway.toolsEndpoint()).isNull();
    assertThat(versions.stream().filter(v -> v.version().equals("v1")).findFirst().orElseThrow())
        .extracting(AirlockSummaryDTO.Version::toolsEndpoint)
        .isNotNull();
  }

  private static final DoorRequest TOOLS_LIST =
      new DoorRequest(1, "tools/list", null, null, false, null);

  private static final DoorRequest TOOLS_CALL =
      new DoorRequest(
          2, "tools/call", "read_records", Map.of("entity", "hr.compensation"), false, null);

  /** A person's token through {@code azp}, holding {@code roles}. */
  private static Jwt through(String azp, String email, String... roles) {
    return jwt(person(azp, email, roles));
  }

  /** The claims of a person's token through {@code azp}, holding {@code roles}. */
  private static Map<String, Object> person(String azp, String email, String... roles) {
    return Map.of(
        "sub", "u-1", "azp", azp, "email", email, "realm_access", Map.of("roles", List.of(roles)));
  }

  @Test
  void givenAToolCaller_whenAdmittedToTools_thenAdmittedWithoutALine() {
    // Arrange: eric holds tools-desk's own role and comes through agents, its one tool caller
    AirlockAdmissionService admission = service(TOOLS_DESK);
    Jwt eric = through("agents", "eric@example.com", "employee");

    // Act
    Admitted admitted = admission.admitToTools("hr-acme", "tools-desk", "v1", eric, TOOLS_LIST);

    // Assert
    assertThat(admitted.airlock().id()).isEqualTo("tools-desk");
    assertThat(admitted.airlock().version()).isEqualTo("v1");
    assertThat(audit.lines()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "hr-acme, hr-assistant, v1",
    "hr-acme, tools-desk, v2",
    "other-space, tools-desk, v1"
  })
  void givenAVersionWithoutADoorOrUnknown_whenAdmittedToTools_thenNotFoundAndNoKeyNorLine(
      String space, String airlock, String version) throws Exception {
    // Arrange: hr-assistant lists no tool caller, so its versions have no door at all
    AirlockAdmissionService service = service(sealing(sink(1024, true), true), TOOLS_DESK);
    Jwt eric = through("agents", "eric@example.com", "employee");

    // Act
    Throwable thrown =
        catchThrowable(() -> service.admitToTools(space, airlock, version, eric, TOOLS_LIST));

    // Assert: a door that does not exist answers as an unknown version does, and writes nothing
    assertThat(thrown).isInstanceOf(AirlockNotFoundException.class);
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenAFullBuffer_whenAdmittedToTools_thenUnavailableBeforeAnyKeyIsAsked() throws Exception {
    // Arrange: failing closed, and one line fills the buffer
    AuditSink full = sink(1, true);
    full.offer("{}");
    AirlockAdmissionService service = service(sealing(full, true), TOOLS_DESK);
    Jwt eric = through("agents", "eric@example.com", "employee");

    // Act
    Throwable thrown =
        catchThrowable(() -> service.admitToTools("hr-acme", "tools-desk", "v1", eric, TOOLS_LIST));

    // Assert
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(backend.keyRequests()).isEmpty();
  }

  static Stream<Arguments> doorRequests() {
    return Stream.of(
        arguments(named("tools/list", TOOLS_LIST), "[]"),
        arguments(
            named("tools/call", TOOLS_CALL),
            "[{\"name\":\"read_records\",\"args\":{\"entity\":\"hr.compensation\"},"
                + "\"data_source\":null,\"rows\":null,\"rule_version\":null,\"rules\":null,"
                + "\"obligations_hash\":null,\"sql_hash\":null,\"rows_hash\":null,\"error\":null}]"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("doorRequests")
  void givenAPersonThroughACallerOfTheChatOnly_whenAdmittedToTools_thenForbiddenAndOneDoorRefusal(
      DoorRequest request, String tools) {
    // Arrange: acme-chat may ask tools-desk's chat, and is no tool caller
    AirlockAdmissionService admission = service(TOOLS_DESK);
    Jwt eric = through("acme-chat", "eric@example.com", "employee");

    // Act
    Throwable thrown =
        catchThrowable(() -> admission.admitToTools("hr-acme", "tools-desk", "v1", eric, request));

    // Assert: the chat's refusal, with no question, and the call it refused when it was one
    assertThat(thrown)
        .isInstanceOf(ForbiddenException.class)
        .hasMessage("hr-acme/tools-desk does not admit client acme-chat");
    assertThat(audit.lines()).hasSize(1);
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("event").asString()).isEqualTo("refusal");
    assertThat(line.path("outcome").asString()).isEqualTo("refused");
    assertThat(line.path("reason").asString()).isEqualTo("client");
    assertThat(line.path("user").asString()).isEqualTo("eric@example.com");
    assertThat(line.path("client").asString()).isEqualTo("acme-chat");
    assertThat(line.path("conversation").isNull()).isTrue();
    assertThat(line.path("question").isNull()).isTrue();
    assertThat(line.path("answer").isNull()).isTrue();
    assertThat(line.path("tools")).isEqualTo(JsonMapper.builder().build().readTree(tools));
  }

  @Test
  void givenAToolCallerWithoutAListedRole_whenAdmittedToTools_thenForbiddenForTheRole() {
    // Arrange: ivy is an intern, a role neither tools-desk nor its space lists
    AirlockAdmissionService admission = service(TOOLS_DESK);
    Jwt ivy = through("agents", "ivy@example.com", "intern");

    // Act
    Throwable thrown =
        catchThrowable(
            () -> admission.admitToTools("hr-acme", "tools-desk", "v1", ivy, TOOLS_LIST));

    // Assert: the door asks for a role as the chat does
    assertThat(thrown)
        .isInstanceOf(ForbiddenException.class)
        .hasMessage("hr-acme/tools-desk does not admit roles [intern] from client agents");
    assertThat(audit.events())
        .extracting(line -> line.path("reason").asString())
        .containsExactly("role");
  }

  @Test
  void givenADraft_whenItsTesterAndANonTesterComeThroughTheDoor_thenItsTesterAlone() {
    // Arrange: both hold a listed role and come through agents; eric alone tests the draft
    AirlockAdmissionService admission = service(TOOLS_DESK);
    Jwt eric = through("agents", "eric@example.com", "employee");
    Jwt nora = through("agents", "nora@example.com", "ceo");

    // Act
    Admitted tester = admission.admitToTools("hr-acme", "tools-desk", "trial", eric, TOOLS_CALL);
    Throwable refused =
        catchThrowable(
            () -> admission.admitToTools("hr-acme", "tools-desk", "trial", nora, TOOLS_CALL));

    // Assert
    assertThat(tester.airlock().version()).isEqualTo("trial");
    assertThat(refused).isInstanceOf(ForbiddenException.class);
    assertThat(audit.events())
        .extracting(line -> line.path("reason").asString(), line -> line.path("user").asString())
        .containsExactly(tuple("tester", "nora@example.com"));
  }

  @Test
  void givenARefusedCall_whenAdmittedToTools_thenItsArgumentsAreSealed() throws Exception {
    // Arrange: a sealing pod; acme-chat is no tool caller
    AirlockAdmissionService service = service(sealing(sink(1024, true), true), TOOLS_DESK);
    Jwt eric = through("acme-chat", "eric@example.com", "employee");

    // Act
    catchThrowable(() -> service.admitToTools("hr-acme", "tools-desk", "v1", eric, TOOLS_CALL));

    // Assert: sealed for the person as a chat refusal's question is, the tool's name in clear
    assertThat(audit.lines())
        .hasSize(1)
        .allSatisfy(line -> assertThat(line).doesNotContain("hr.compensation"));
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(line.path("tools").get(0).path("name").asString()).isEqualTo("read_records");
    assertThat(SealOpener.open(line, AuditBackendStub.privateKey()))
        .containsEntry("tools[0].args", "{\"entity\":\"hr.compensation\"}");
  }

  @Test
  void givenAToolCallerOnly_whenItAsksTheChat_thenTheChatRefusesIt() {
    // Arrange: agents is the door's, not a caller of tools-desk's chat
    AirlockAdmissionService admission = service(TOOLS_DESK);
    Jwt eric = through("agents", "eric@example.com", "employee");

    // Act
    Throwable thrown =
        catchThrowable(() -> admission.admit("hr-acme", "tools-desk", "v1", eric, "q", null));

    // Assert: the chat's admission is the chat's, whatever the door admits
    assertThat(thrown)
        .isInstanceOf(ForbiddenException.class)
        .hasMessage("hr-acme/tools-desk does not admit client agents");
  }

  static Stream<Arguments> podsThatLendFromNoVersion() {
    return Stream.of(
        // An airlock before its first deploy
        arguments(
            named(
                "none",
                new DocumentsAirlockCatalog(
                    Documents.parseWith(TRAVEL_DESK), "travel-desk", null))),
        arguments(named("several", new DocumentsAirlockCatalog(Documents.parseWith(), null, null))),
        arguments(
            named(
                "two versions of one airlock",
                new DocumentsAirlockCatalog(Documents.parseWith(TOOLS_DESK), "tools-desk", null))),
        arguments(
            named(
                "a gateway",
                new DocumentsAirlockCatalog(
                    Documents.parseWith(HR_ASSISTANT_GATEWAY), "hr-assistant", "gateway"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("podsThatLendFromNoVersion")
  void givenAPodThatServesNoneSeveralOrAGateway_whenTheLenderIsAsked_thenNone(
      AirlockCatalog catalog) {
    // Arrange: a lending is one chat version's, and a gateway runs no tool
    AirlockAdmissionService admission = service(catalog);

    // Act
    Optional<AirlockDefinition> lender = admission.lender();

    // Assert
    assertThat(lender).isEmpty();
  }

  @Test
  void givenAPodThatServesOneChatVersion_whenTheLenderIsAsked_thenThatVersion() {
    // Arrange: the pod a cluster runs, pinned to one version
    AirlockAdmissionService admission =
        service(new DocumentsAirlockCatalog(Documents.parseWith(), "hr-assistant", "v1"));

    // Act
    Optional<AirlockDefinition> lender = admission.lender();

    // Assert
    assertThat(lender)
        .get()
        .extracting(AirlockDefinition::id, AirlockDefinition::version)
        .containsExactly("hr-assistant", "v1");
  }

  /**
   * An airlock of hr-acme listing employee, asked through the Acme chat, whose tools agents reaches
   * through the door and which a workflow tool asks as itself, lending v1 to workforce-cost: its v1
   * a connector of its tool server, its chat a chat version beside it.
   */
  private static final String ARCHIVE =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: archive}
      spec:
        space: hr-acme
        displayName: Archive
        access: {roles: [employee], callers: [acme-chat], toolCallers: [agents], clients: [workflow-tool]}
        toolServers:
          - {id: archive, url: "https://archive.internal.example/mcp", audience: archive-api, secretRef: hr-acme-archive-ts-archive-k3x9pa}
        lending:
          version: v1
          to:
            - {space: planning, airlock: workforce-cost, tools: [search_minutes]}
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: archive-v1}
      spec:
        airlock: archive
        version: v1
        connector: {toolServer: archive}
        tools: [search_minutes]
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: archive-chat}
      spec:
        airlock: archive
        version: chat
        llm: qwen
        prompt: You answer from the archive.
      """;

  /** One request at one entrance of archive's {@code version}, as eric makes it. */
  @FunctionalInterface
  interface Entering {
    Object enter(AirlockAdmissionService service, String version);
  }

  static Stream<Arguments> entrancesOfAConnector() {
    Entering chat =
        (service, version) ->
            service.admit(
                "hr-acme",
                "archive",
                version,
                through("acme-chat", "eric@example.com", "employee"),
                "What do the minutes say?",
                null);
    Entering history =
        (service, version) ->
            service.admitToHistory(
                "hr-acme",
                "archive",
                version,
                through("acme-chat", "eric@example.com", "employee"));
    Entering door =
        (service, version) ->
            service.admitToTools(
                "hr-acme",
                "archive",
                version,
                through("agents", "eric@example.com", "employee"),
                TOOLS_LIST);
    return Stream.of(
        arguments(named("its chat", chat)),
        arguments(named("its history", history)),
        arguments(named("its door", door)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("entrancesOfAConnector")
  void givenAConnector_whenItsChatItsHistoryOrItsDoorIsAsked_then404(Entering entering)
      throws Exception {
    // Arrange: eric holds archive's role through the client each entrance lists, so its chat
    // version admits him there
    AirlockAdmissionService service = service(sealing(sink(1024, true), true), ARCHIVE);
    AirlockAdmissionService plain = service(ARCHIVE);

    // Act
    Throwable thrown = catchThrowable(() -> entering.enter(service, "v1"));
    Throwable beside = catchThrowable(() -> entering.enter(plain, "chat"));

    // Assert: a connector is asked by none of them, whatever its airlock names: unknown here, as
    // a version without the entrance is, so no key is asked, nothing refused and nothing written
    assertThat(thrown)
        .isInstanceOf(AirlockNotFoundException.class)
        .hasMessage("no airlock hr-acme/archive/v1");
    assertThat(backend.keyRequests()).isEmpty();
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
    assertThat(beside).isNull();
  }

  @Test
  void givenAPodServingAConnector_whenItsLenderIsAsked_thenTheConnector() {
    // Arrange: the connector's pod, pinned to it, its airlock lending it to workforce-cost
    AirlockAdmissionService admission =
        service(new DocumentsAirlockCatalog(Documents.parseWith(ARCHIVE), "archive", "v1"));

    // Act
    Optional<AirlockDefinition> lender = admission.lender();

    // Assert: a connector lends through an entry of its own, its tool server's tools
    assertThat(lender)
        .get()
        .satisfies(connector -> {
          assertThat(connector.id()).isEqualTo("archive");
          assertThat(connector.version()).isEqualTo("v1");
          assertThat(connector.connector().toolServer()).isEqualTo("archive");
        });
  }

  /** The connector's pod: archive's v1 alone, its admission spans recorded in {@code spans}. */
  private static AirlockAdmissionService connectorPod(
      AuditLog auditLog, List<Observation.Context> spans) {
    return service(
        auditLog,
        new DocumentsAirlockCatalog(Documents.parseWith(ARCHIVE), "archive", "v1"),
        Observations.recording(spans));
  }

  /** archive's v1, the connector its pod serves. */
  private static AirlockDefinition archiveConnector() {
    return new DocumentsAirlockCatalog(Documents.parseWith(ARCHIVE), "archive", "v1")
        .served()
        .getFirst();
  }

  /** workflow-tool's own token: no e-mail, and archive's role. */
  private static Jwt workflowTool() {
    return jwt(
        Map.of(
            "sub",
            "sa-1",
            "azp",
            "workflow-tool",
            "realm_access",
            Map.of("roles", List.of("employee"))));
  }

  /** The tags of the one span recorded: admission's, since no exchange is open around it here. */
  private static Map<String, String> admissionSpan(List<Observation.Context> spans) {
    assertThat(spans)
        .extracting(Observation.Context::getContextualName)
        .containsExactly("admission");
    Map<String, String> tags = new HashMap<>();
    spans
        .getFirst()
        .getHighCardinalityKeyValues()
        .forEach(tag -> tags.put(tag.getKey(), tag.getValue()));
    return tags;
  }

  @Test
  void givenAFullBuffer_whenAConnectorCallIsAdmitted_thenAuditUnavailableAndNoKeyAsked()
      throws Exception {
    // Arrange: failing closed, and one line fills the buffer; eric holds archive's role
    AuditSink full = sink(1, true);
    full.offer("{}");
    AirlockAdmissionService service = connectorPod(sealing(full, true), new ArrayList<>());
    Jwt eric = through("planning-chat", "eric@example.com", "employee");

    // Act
    Throwable thrown = catchThrowable(() -> service.admitConnectorCall(archiveConnector(), eric));

    // Assert: the call's line could not be kept, so nothing is sent and its key is not worth asking
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(backend.keyRequests()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"employee", "intern"})
  void givenAKeyThatCannotBeHadFailingClosed_whenAConnectorCallIsAdmitted_thenAuditUnavailable(
      String role) throws Exception {
    // Arrange: archive admits employee and refuses intern; the backend makes no key now
    backend.answerKeys(503, "");
    AirlockAdmissionService service =
        connectorPod(sealing(sink(1024, true), true), new ArrayList<>());
    Jwt asker = through("planning-chat", "u@example.com", role);

    // Act
    Throwable thrown = catchThrowable(() -> service.admitConnectorCall(archiveConnector(), asker));

    // Assert: before the person is judged, whom a refusal's line would have been sealed for
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
  }

  @Test
  void givenAPersonWithoutARole_whenAConnectorCallIsAdmitted_thenRefusedRoleWithTheKey()
      throws Exception {
    // Arrange: an intern, whose role neither archive's space nor archive lists
    List<Observation.Context> spans = new ArrayList<>();
    AirlockAdmissionService service = connectorPod(sealing(sink(1024, true), true), spans);
    Jwt intern = through("planning-chat", "u@example.com", "intern");

    // Act
    AirlockAdmissionService.LentAdmission admission =
        service.admitConnectorCall(archiveConnector(), intern);

    // Assert: refused, with the key of the token's sub that the entry seals the refusal's line
    // with; the entry writes that line, naming the tool, so nothing is written here
    assertThat(admission.refused()).isEqualTo("role");
    assertThat(admission.admitted().sealingKey().keyId()).isEqualTo(AuditBackendStub.KEY_ID);
    assertThat(backend.keyRequests()).hasSize(1);
    JsonNode asked = backend.keyRequests().getFirst().body();
    assertThat(asked.path("subject").asString()).isEqualTo("u-1");
    assertThat(asked.path("airlock").asString()).isEqualTo("archive");
    assertThat(asked.path("version").asString()).isEqualTo("v1");
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
    assertThat(admissionSpan(spans))
        .containsEntry("aisolate.admitted", "false")
        .containsEntry("aisolate.reason", "role");
  }

  @Test
  void givenAMachineClient_whenAConnectorCallIsAdmitted_thenRefusedClient() throws Exception {
    // Arrange: workflow-tool, one of archive's machine clients, holds archive's role too: archive's
    // chat would admit it
    List<Observation.Context> spans = new ArrayList<>();
    AirlockAdmissionService service = connectorPod(sealing(sink(1024, true), true), spans);

    // Act
    AirlockAdmissionService.LentAdmission admission =
        service.admitConnectorCall(archiveConnector(), workflowTool());

    // Assert: a connector asks for a token as the person, and a machine client's names none,
    // whatever its roles; refused with its key, as a person is, and nothing written here
    assertThat(admission.refused()).isEqualTo("client");
    assertThat(admission.admitted().sealingKey().keyId()).isEqualTo(AuditBackendStub.KEY_ID);
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
    assertThat(admissionSpan(spans))
        .containsEntry("aisolate.admitted", "false")
        .containsEntry("aisolate.reason", "client");
  }

  @Test
  void givenAPersonWithARole_whenAConnectorCallIsAdmitted_thenAdmitted() throws Exception {
    // Arrange: eric holds archive's role and comes through planning's chat, which archive does not
    // list among its callers: the lending stands where they would
    List<Observation.Context> spans = new ArrayList<>();
    AirlockAdmissionService service = connectorPod(sealing(sink(1024, true), true), spans);
    Jwt eric = through("planning-chat", "eric@example.com", "employee");

    // Act
    AirlockAdmissionService.LentAdmission admission =
        service.admitConnectorCall(archiveConnector(), eric);

    // Assert
    assertThat(admission.refused()).isNull();
    assertThat(admission.admitted().airlock())
        .extracting(AirlockDefinition::id, AirlockDefinition::version)
        .containsExactly("archive", "v1");
    assertThat(admission.admitted().sealingKey().keyId()).isEqualTo(AuditBackendStub.KEY_ID);
    assertThat(audit.lines()).isEmpty();
    assertThat(admissionSpan(spans))
        .containsEntry("aisolate.admitted", "true")
        .doesNotContainKey("aisolate.reason");
  }

  static Stream<Arguments> tokensAtArchivesList() {
    return Stream.of(
        arguments(
            named(
                "a person with its role", through("planning-chat", "eric@example.com", "employee")),
            true),
        arguments(
            named("a person without one", through("planning-chat", "u@example.com", "intern")),
            false),
        arguments(named("its machine client", workflowTool()), false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tokensAtArchivesList")
  void givenAList_whenAdmitted_thenNoBufferAndNoKeyAsked(Jwt token, boolean admitted)
      throws Exception {
    // Arrange: failing closed, with a full buffer and no key to be had, so a call would be
    // refused 503; a list leaves no line, so neither is looked at
    backend.answerKeys(503, "");
    AuditSink full = sink(1, true);
    full.offer("{}");
    AirlockAdmissionService service = connectorPod(sealing(full, true), new ArrayList<>());

    // Act
    boolean admits = service.admitsConnector(archiveConnector(), token);

    // Assert
    assertThat(admits).isEqualTo(admitted);
    assertThat(backend.keyRequests()).isEmpty();
  }

  /** Where a chat client posts to tools-desk's {@code version}. */
  private static String chatOfToolsDesk(String version) {
    return "https://aisolate.example/v1/spaces/hr-acme/airlocks/tools-desk/versions/"
        + version
        + "/chat";
  }

  /** The door to tools-desk's {@code version}'s tools. */
  private static String doorOfToolsDesk(String version) {
    return "https://aisolate.example/v1/spaces/hr-acme/airlocks/tools-desk/versions/"
        + version
        + "/mcp";
  }

  /** tools-desk's versions as discovery lists them, with the door's endpoint or without. */
  private static List<AirlockSummaryDTO.Version> toolsDeskVersions(
      List<String> versions, boolean door) {
    return versions.stream()
        .map(version ->
            new AirlockSummaryDTO.Version(
                version,
                "",
                AirlockSummaryDTO.Version.CHAT,
                chatOfToolsDesk(version),
                List.of(),
                door ? doorOfToolsDesk(version) : null,
                null))
        .toList();
  }

  static Stream<Arguments> clientsOfToolsDesk() {
    Map<String, Object> workflowTool = Map.of("sub", "sa-1", "azp", "workflow-tool");
    Map<String, Object> reporting = Map.of("sub", "sa-1", "azp", "reporting");
    return Stream.of(
        arguments(
            named(
                "a person through a caller of its chat alone",
                person("acme-chat", "eric@example.com", "employee")),
            List.of("trial", "v1"),
            false),
        arguments(
            named(
                "a person through a tool caller alone",
                person("agents", "eric@example.com", "employee")),
            List.of("trial", "v1"),
            true),
        arguments(
            named(
                "a person through a client in both",
                person("studio", "eric@example.com", "employee")),
            List.of("trial", "v1"),
            true),
        arguments(named("a machine client of its chat alone", workflowTool), List.of("v1"), false),
        arguments(
            named("a machine client among its clients and tool callers", reporting),
            List.of("v1"),
            true));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("clientsOfToolsDesk")
  void givenATokenOfItsChatOrItsDoor_whenListed_thenEachVersionKeepsItsEndpointAndHasTheDoorsIfOpen(
      Map<String, Object> claims, List<String> versions, boolean door) {
    // Arrange: a machine client is no tester, so tools-desk's draft is listed to eric alone
    AirlockAdmissionService admission = service(TOOLS_DESK);

    // Act
    List<AirlockSummaryDTO> airlocks = admission.listAdmittedAirlocks(claims);

    // Assert: listed when either entrance admits the token, the chat's endpoint kept on every
    // version and the door's beside it only when the door admits; an airlock without tool callers
    // names no door to anyone
    assertThat(airlocks)
        .filteredOn(airlock -> airlock.id().equals("tools-desk"))
        .singleElement()
        .extracting(AirlockSummaryDTO::versions)
        .isEqualTo(toolsDeskVersions(versions, door));
    assertThat(airlocks)
        .filteredOn(airlock -> !airlock.id().equals("tools-desk"))
        .flatExtracting(AirlockSummaryDTO::versions)
        .extracting(AirlockSummaryDTO.Version::toolsEndpoint)
        // allSatisfy, not containsOnlyNulls: a machine client sees tools-desk alone
        .allSatisfy(toolsEndpoint -> assertThat(toolsEndpoint).isNull());
  }

  @Test
  void givenADraftThroughAToolCaller_whenListed_thenItAndItsDoorToItsTestersAlone() {
    // Arrange: both hold a listed role and come through agents; eric alone tests the draft
    AirlockAdmissionService admission = service(TOOLS_DESK);

    // Act
    List<AirlockSummaryDTO> forEric =
        admission.listAdmittedAirlocks(person("agents", "eric@example.com", "employee"));
    List<AirlockSummaryDTO> forNora =
        admission.listAdmittedAirlocks(person("agents", "nora@example.com", "ceo"));

    // Assert: the door answers a draft's testers alone, so discovery names it to them alone
    assertThat(forEric)
        .filteredOn(airlock -> airlock.id().equals("tools-desk"))
        .singleElement()
        .extracting(AirlockSummaryDTO::versions)
        .isEqualTo(toolsDeskVersions(List.of("trial", "v1"), true));
    assertThat(forNora)
        .filteredOn(airlock -> airlock.id().equals("tools-desk"))
        .singleElement()
        .extracting(AirlockSummaryDTO::versions)
        .isEqualTo(toolsDeskVersions(List.of("v1"), true));
  }

  static Stream<Arguments> tokensNoEntranceAdmits() {
    return Stream.of(
        arguments(
            named(
                "a tool caller holding no listed role",
                person("agents", "ivy@example.com", "intern"))),
        arguments(
            named(
                "a tool caller without an e-mail that is no machine client",
                Map.of("sub", "sa-1", "azp", "agents"))),
        arguments(named("a machine client no list names", Map.of("sub", "sa-1", "azp", "n8n"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tokensNoEntranceAdmits")
  void givenATokenNeitherTheChatNorTheDoorAdmits_whenListed_thenNothing(
      Map<String, Object> claims) {
    // Arrange: no airlock lists ivy's role; agents is a tool caller of tools-desk, none of its
    // machine clients, so its token needs a role as a person's does
    AirlockAdmissionService admission = service(TOOLS_DESK);

    // Act
    List<AirlockSummaryDTO> airlocks = admission.listAdmittedAirlocks(claims);

    // Assert: hidden, as an unknown airlock is, its door included
    assertThat(airlocks).isEmpty();
  }
}
