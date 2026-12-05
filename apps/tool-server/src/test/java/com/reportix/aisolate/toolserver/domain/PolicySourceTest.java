package com.reportix.aisolate.toolserver.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.Metadata;
import com.reportix.aisolate.identity.Principal;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class PolicySourceTest {

  private static final Path FIXTURES = Path.of("src/test/resources/documents");
  private static final Configuration CONFIGURATION = ConfigurationLoader.load(FIXTURES);

  private final PolicySource source = new PolicySource(CONFIGURATION);

  @Test
  void givenLoadedRevision_whenFound_thenSpaceAndAirlockUsersAndItsTools() {
    // Arrange: the space lists ceo, hr-assistant employee
    String loadedRevision = CONFIGURATION.revision();

    // Act
    Policy policy = source.findPolicy("hr-assistant", "v1", loadedRevision).orElseThrow();

    // Assert
    assertThat(policy.id()).isEqualTo("hr-assistant");
    assertThat(policy.version()).isEqualTo("v1");
    assertThat(policy.revision()).isEqualTo(CONFIGURATION.revision());
    assertThat(policy.ruleVersion()).isEqualTo(CONFIGURATION.revision());
    assertThat(policy.access().roles()).containsExactly("ceo", "employee");
    assertThat(policy.access().callers()).containsExactly("*");
    assertThat(policy.tools()).containsExactly("read_records", "aggregate_records");
    assertThat(policy.testers()).isNull();
  }

  @Test
  void givenAVersionThatBorrows_whenItsPolicyIsRead_thenABorrowedNameIsNoToolOfIt()
      throws IOException {
    // Arrange: hr-assistant's v1 lists a tool of its own code and one hr-contracts lends it
    Configuration borrowing =
        ConfigurationLoader.parse(
            edited(
                "tools: [read_records, aggregate_records]",
                "tools: [read_records, hr-contracts/read_headcount]"));

    // Act
    Policy policy =
        new PolicySource(borrowing)
            .findPolicy("hr-assistant", "v1", borrowing.revision())
            .orElseThrow();

    // Assert: gate 3 at the data boundary reads these alone, so a call naming the borrowed tool is
    // turned away as any tool the version does not list
    assertThat(policy.tools()).containsExactly("read_records");
  }

  static Stream<List<String>> testerLists() {
    // The second is a draft nobody can ask: still a draft, so an empty list, never null
    return Stream.of(List.of("eric@example.com", "nora@example.com"), List.of());
  }

  @ParameterizedTest
  @MethodSource("testerLists")
  void givenDraft_whenFound_thenItsPolicyCarriesItsTesters(List<String> testers)
      throws IOException {
    // Arrange: hr-assistant's v1 is the draft; founders-finance's v1 is none
    Configuration withDraft =
        ConfigurationLoader.parse(
            edited("version: v1", "version: v1\n  draft: {testers: " + testers + "}"));
    PolicySource drafts = new PolicySource(withDraft);

    // Act
    Policy draft = drafts.findPolicy("hr-assistant", "v1", withDraft.revision()).orElseThrow();

    // Assert
    assertThat(draft.testers()).isNotNull().isEqualTo(testers);
    assertThat(
            drafts
                .findPolicy("founders-finance", "v1", withDraft.revision())
                .orElseThrow()
                .testers())
        .isNull();
  }

  @Test
  void givenDraftWithoutItsListPastTheLoader_whenPoliciesAreBuilt_thenRefusedNotServedAsNoDraft() {
    // Arrange: the loader refuses such a document; one built past it must not serve as an open
    // version
    Map<String, AirlockVersionDocument> versions =
        new LinkedHashMap<>(CONFIGURATION.airlockVersions());
    versions.put(
        "hr-assistant-v1",
        new AirlockVersionDocument(
            new Metadata("hr-assistant-v1"),
            new AirlockVersionDocument.Spec(
                "hr-assistant",
                "v1",
                null,
                null,
                "qwen",
                "You answer.",
                null,
                null,
                null,
                null,
                new AirlockVersionDocument.Draft(null),
                null)));
    Configuration broken =
        new Configuration(
            CONFIGURATION.revision(),
            CONFIGURATION.global(),
            CONFIGURATION.spaces(),
            CONFIGURATION.airlocks(),
            versions);

    // Act
    Throwable thrown = catchThrowable(() -> new PolicySource(broken));

    // Assert
    assertThat(thrown)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("hr-assistant/v1: spec.draft.testers is required");
  }

  @ParameterizedTest
  @CsvSource({"acme-chat, true", "partner-app, false"})
  void givenAirlockListingOneClient_whenAskedThroughAClient_thenAdmittedThroughThatOneAlone(
      String azp, boolean expected) {
    // Arrange: founders-finance admits the space's ceo, asking through the Acme chat only
    Policy policy =
        source.findPolicy("founders-finance", "v1", CONFIGURATION.revision()).orElseThrow();

    // Act
    boolean admitted = admitted(policy, azp, "ceo");

    // Assert: refused, the gate returns zero rows whatever the rules would give
    assertThat(policy.access().callers()).containsExactly("acme-chat");
    assertThat(admitted).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({
    "ceo, founders-finance, true",
    "employee, hr-assistant, true",
    "employee, founders-finance, false",
    "founder, hr-assistant, false",
    "CEO, hr-assistant, false"
  })
  void givenRoleOfTheSpaceOrOfOneAirlock_whenPolicyChecked_thenAdmittedWhereTheUnionLists(
      String role, String airlock, boolean expected) {
    // Arrange: ceo is the space's role, employee hr-assistant's own, founder nobody's, roles match
    // exactly
    Policy policy = source.findPolicy(airlock, "v1", CONFIGURATION.revision()).orElseThrow();

    // Act
    boolean admitted = admitted(policy, "acme-chat", role);

    // Assert
    assertThat(admitted).isEqualTo(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"ceo", "employee", "founder"})
  void givenNoRoleOnTheSpaceNorTheAirlock_whenPolicyChecked_thenRefused(String role)
      throws IOException {
    // Arrange: the space drops ceo; founders-finance lists no role of its own
    Configuration closed = ConfigurationLoader.parse(edited("roles: [ceo]", "roles: []"));
    Policy policy =
        new PolicySource(closed)
            .findPolicy("founders-finance", "v1", closed.revision())
            .orElseThrow();

    // Act
    boolean admitted = admitted(policy, "acme-chat", role);

    // Assert: an empty union admits no one, not anyone
    assertThat(policy.access().roles()).isEmpty();
    assertThat(admitted).isFalse();
  }

  @Test
  void givenConfiguration_whenListPolicies_thenEveryServedVersionOnce() {
    // Arrange: the fixtures hold three airlocks, one version each

    // Act
    var listed = source.listPolicies();

    // Assert
    assertThat(listed)
        .extracting(Policy::id)
        .containsExactlyInAnyOrder("hr-assistant", "founders-finance", "hr-archive");
  }

  @ParameterizedTest
  @CsvSource({
    "hr-assistant, v1, other-revision",
    "nowhere, v1, REVISION",
    "hr-assistant, v9, REVISION"
  })
  void givenOtherRevisionOrUnknownAirlockOrVersion_whenFound_thenEmpty(
      String airlock, String version, String revision) {
    // Arrange: a stale pod or a stranger names what this release does not hold
    String asked = revision.equals("REVISION") ? CONFIGURATION.revision() : revision;

    // Act
    var found = source.findPolicy(airlock, version, asked);

    // Assert: silent deny, exactly like a version AIsolate never served
    assertThat(found).isEmpty();
  }

  /** The fixtures with the first {@code from} of each file replaced by {@code to}. */
  private static Map<String, String> edited(String from, String to) throws IOException {
    Map<String, String> files = new LinkedHashMap<>();
    try (Stream<Path> paths = Files.list(FIXTURES)) {
      for (Path file : paths.sorted().toList()) {
        files.put(
            file.getFileName().toString(),
            Files.readString(file).replaceFirst(Pattern.quote(from), Matcher.quoteReplacement(to)));
      }
    }
    return files;
  }

  /** Gate 2 as the service runs it: the token's roles, through its client, against the policy. */
  private static boolean admitted(Policy policy, String azp, String role) {
    return Principal.of(
            Map.of("sub", "u-1", "azp", azp, "realm_access", Map.of("roles", List.of(role))),
            Principal.DEFAULT_ROLES_CLAIM)
        .admissionFailure(
            policy.access().roles(),
            policy.access().callers(),
            policy.access().clients(),
            policy.testers())
        .isEmpty();
  }
}
