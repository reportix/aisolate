package com.reportix.aisolate.backend.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.builder.BuildSpaceDTO;
import com.reportix.aisolate.backend.domain.space.NotBuilderException;
import com.reportix.aisolate.backend.domain.space.NotDeveloperException;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class AccessTest {

  private static final String DEVELOPER = "dora@example.com";
  private static final String BUILDER = "guest@example.com";
  private static final String LEGAL_DEVELOPER = "someone@example.com";

  private static final String ADMIN_AUTHORITY = "ROLE_AISOLATE_ADMIN";
  private static final String AUDITOR_AUTHORITY = "ROLE_AISOLATE_AUDITOR";
  private static final String APPROVER_AUTHORITY = "ROLE_AISOLATE_AUDIT_APPROVER";

  // By code point, not as characters: an editor that normalises the file would write the Kelvin
  // sign as the K it must not be taken for.
  private static final String KELVIN_SIGN = Character.toString(0x212A);
  private static final String DOTLESS_I = Character.toString(0x0131);

  private final SpaceRepository spaces = mock(SpaceRepository.class);
  private final Access access = new Access(spaces);

  /** dora develops it; guest and erik build in it. */
  private final Space hr = space("hr-acme", DEVELOPER, BUILDER, "erik@example.com");

  /** Its developer is on its builders' list too, and hr-acme's developer builds in it. */
  private final Space legal = space("legal-acme", LEGAL_DEVELOPER, LEGAL_DEVELOPER, DEVELOPER);

  @AfterEach
  void clearHolders() {
    SecurityContextHolder.clearContext();
    RequestContextHolder.resetRequestAttributes();
  }

  private static Space space(String id, String developer, String... builders) {
    return new Space(
        id,
        id,
        "",
        List.of(developer),
        List.of(builders),
        List.of(),
        List.of(),
        List.of(),
        "jasmine",
        null,
        null,
        null,
        null);
  }

  private static void signIn(String email, String... authorities) {
    signIn(Map.of("email", email), authorities);
  }

  /** A token with these claims and a subject, which every token has. */
  private static void signIn(Map<String, Object> claims, String... authorities) {
    Jwt.Builder jwt = Jwt.withTokenValue("token").header("alg", "none").claim("sub", "4f1c-sub");
    claims.forEach(jwt::claim);
    SecurityContextHolder.getContext()
        .setAuthentication(
            new JwtAuthenticationToken(
                jwt.build(), Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
  }

  /** Who calls, for a table of callers: the token's claims and what the realm grants it. */
  private record Caller(Map<String, Object> claims, String... authorities) {
    static Caller of(String email, String... authorities) {
      return new Caller(email == null ? Map.of() : Map.of("email", email), authorities);
    }

    void signIn() {
      AccessTest.signIn(claims, authorities);
    }
  }

  private static void startRequest() {
    RequestContextHolder.setRequestAttributes(
        new ServletRequestAttributes(new MockHttpServletRequest()));
  }

  @Test
  void givenARequest_whenTheAuditChecksRunInARow_thenTheSpacesAreListedOnce() {
    signIn(DEVELOPER);
    startRequest();
    when(spaces.list()).thenReturn(List.of(hr, legal));
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    // Act: what GET /v1/audit/events costs a developer: the @PreAuthorize, requireAudited, the
    // handler's own read; developer(...) is the space check of a space-scoped endpoint.
    boolean reader = access.auditReader();
    List<String> audited = access.auditedSpaces();
    boolean developer = access.developer("hr-acme");
    List<String> developed = access.developedSpaces();

    assertThat(reader).isTrue();
    assertThat(audited).containsExactly("hr-acme");
    assertThat(developer).isTrue();
    assertThat(developed).containsExactly("hr-acme");
    verify(spaces, times(1)).list();
    verify(spaces, never()).find(anyString());
  }

  @Test
  void givenARequest_whenDeveloperRunsFirst_thenItReadsOneSpaceAndNoList() {
    signIn(DEVELOPER);
    startRequest();
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    boolean developer = access.developer("hr-acme");

    assertThat(developer).isTrue();
    verify(spaces, times(1)).find("hr-acme");
    verify(spaces, never()).list();
  }

  @Test
  void givenNoRequest_whenDeveloperRuns_thenItReadsOneSpaceAndNoList() {
    signIn(DEVELOPER);
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    boolean developer = access.developer("hr-acme");

    assertThat(developer).isTrue();
    verify(spaces, times(1)).find("hr-acme");
    verify(spaces, never()).list();
  }

  @Test
  void givenNoRequest_whenTheListChecksRun_thenEachListsAgain() {
    signIn(DEVELOPER);
    when(spaces.list()).thenReturn(List.of(hr, legal));

    access.auditReader();
    access.developedSpaces();

    verify(spaces, times(2)).list();
  }

  @Test
  void givenTheSpacesAreListed_whenDeveloperRuns_thenItAnswersFromTheListWithoutAFind() {
    signIn(DEVELOPER);
    startRequest();
    when(spaces.list()).thenReturn(List.of(hr, legal));
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));
    when(spaces.find("legal-acme")).thenReturn(Optional.of(legal));

    boolean listed = access.developerAnywhere();
    boolean developer = access.developer("hr-acme");

    assertThat(listed).isTrue();
    assertThat(developer).isTrue();
    assertThatThrownBy(() -> access.developer("legal-acme"))
        .isInstanceOf(NotDeveloperException.class);
    assertThatThrownBy(() -> access.developer("no-such-space"))
        .isInstanceOf(NotDeveloperException.class);
    verify(spaces, times(1)).list();
    verify(spaces, never()).find(anyString());
  }

  @Test
  void givenNoSpaceAtAll_whenTheListChecksRun_thenTheEmptyListIsKeptToo() {
    signIn(DEVELOPER);
    startRequest();
    when(spaces.list()).thenReturn(List.of());

    boolean reader = access.auditReader();
    List<String> developed = access.developedSpaces();

    assertThat(reader).isFalse();
    assertThat(developed).isEmpty();
    verify(spaces, times(1)).list();
  }

  @Test
  void givenANewRequest_whenTheListChecksRun_thenTheSpacesAreListedAgain() {
    signIn(DEVELOPER);
    when(spaces.list()).thenReturn(List.of(hr, legal));

    startRequest();
    access.developedSpaces();
    startRequest();
    access.developedSpaces();

    verify(spaces, times(2)).list();
  }

  @Test
  void givenTheAdmin_whenAnyCheckRuns_thenNoSpaceIsRead() {
    signIn("admin@example.com", ADMIN_AUTHORITY);
    startRequest();

    assertThat(access.developer("hr-acme")).isTrue();
    assertThat(access.developerAnywhere()).isTrue();
    assertThat(access.auditReader()).isTrue();
    assertThat(access.auditedSpaces()).isNull();
    assertThat(access.developedSpaces()).isNull();
    assertThat(access.builder("hr-acme")).isTrue();
    assertThat(access.recordReader("hr-acme")).isTrue();

    verifyNoInteractions(spaces);
  }

  @Test
  void givenTheAuditor_whenTheAuditChecksRun_thenNoSpaceIsRead() {
    signIn("auditor@example.com", AUDITOR_AUTHORITY);
    startRequest();

    assertThat(access.auditReader()).isTrue();
    assertThat(access.auditedSpaces()).isNull();
    assertThat(access.recordReader("hr-acme")).isTrue();

    verifyNoInteractions(spaces);
  }

  /** Those the building endpoints of hr-acme admit. */
  static Stream<Arguments> whoBuildsInHr() {
    return Stream.of(
        arguments(named("the admin", Caller.of("admin@example.com", ADMIN_AUTHORITY))),
        arguments(named("a developer of the space", Caller.of(DEVELOPER))),
        arguments(named("a builder of the space", Caller.of(BUILDER))),
        arguments(
            named(
                "a builder whose token writes the e-mail in another case",
                Caller.of("Guest@EXAMPLE.com"))));
  }

  /** Those they refuse: nobody the space lists, however close their e-mail looks. */
  static Stream<Arguments> whoDoesNotBuildInHr() {
    return Stream.of(
        arguments(named("someone the space does not list", Caller.of("nora@example.com"))),
        arguments(named("a developer and builder of another space", Caller.of(LEGAL_DEVELOPER))),
        arguments(named("a token without an e-mail", Caller.of(null))),
        arguments(named("a token whose e-mail is empty", Caller.of(""))),
        arguments(
            named(
                "a dotless i for a builder's i, which equalsIgnoreCase takes for one",
                Caller.of("er" + DOTLESS_I + "k@example.com"))),
        arguments(
            named(
                "the Kelvin sign for a builder's k, which lower-casing folds into one",
                Caller.of("eri" + KELVIN_SIGN + "@example.com"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("whoBuildsInHr")
  void givenTheAdminADeveloperOrABuilderOfTheSpace_whenBuilderRuns_thenAdmitted(Caller caller) {
    // Arrange
    caller.signIn();
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    // Act
    boolean admitted = access.builder("hr-acme");

    // Assert
    assertThat(admitted).isTrue();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("whoDoesNotBuildInHr")
  void givenAnyoneElse_whenBuilderRuns_thenRefusedSayingWhomToAsk(Caller caller) {
    // Arrange
    caller.signIn();
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    // Act
    var refusal = assertThatThrownBy(() -> access.builder("hr-acme"));

    // Assert
    refusal
        .isInstanceOf(NotBuilderException.class)
        .hasMessage("You are not a builder of space hr-acme: ask its admin to add you as Builder.");
  }

  @Test
  void givenTheAuditor_whenBuilderRuns_thenRefused() {
    // Arrange: the auditor reads the record, and builds nothing
    signIn("auditor@example.com", AUDITOR_AUTHORITY);
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    // Act
    var refusal = assertThatThrownBy(() -> access.builder("hr-acme"));

    // Assert
    refusal.isInstanceOf(NotBuilderException.class);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("whoBuildsInHr")
  void givenTheAdminADeveloperOrABuilderOfTheSpace_whenRecordReaderRuns_thenAdmitted(
      Caller caller) {
    // Arrange
    caller.signIn();
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    // Act
    boolean admitted = access.recordReader("hr-acme");

    // Assert
    assertThat(admitted).isTrue();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("whoDoesNotBuildInHr")
  void givenAnyoneElse_whenRecordReaderRuns_thenRefusedAsBuilderRefuses(Caller caller) {
    // Arrange
    caller.signIn();
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    // Act
    var refusal = assertThatThrownBy(() -> access.recordReader("hr-acme"));

    // Assert
    refusal
        .isInstanceOf(NotBuilderException.class)
        .hasMessage("You are not a builder of space hr-acme: ask its admin to add you as Builder.");
  }

  // A refusal says nothing about which spaces exist.
  @Test
  void givenASpaceThatDoesNotExist_whenTheBuildersChecksRun_thenRefusedAsForOneTheyAreNotOf() {
    // Arrange: guest builds in hr-acme; no space has the other id
    signIn(BUILDER);
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));
    when(spaces.find("no-such-space")).thenReturn(Optional.empty());
    when(spaces.find("legal-acme")).thenReturn(Optional.of(legal));

    // Act
    var unknownToBuilder = assertThatThrownBy(() -> access.builder("no-such-space"));
    var unknownToRecordReader = assertThatThrownBy(() -> access.recordReader("no-such-space"));
    var notTheirs = assertThatThrownBy(() -> access.builder("legal-acme"));

    // Assert: the same refusal, each naming only the id that was asked for
    String refused = "You are not a builder of space %s: ask its admin to add you as Builder.";
    unknownToBuilder
        .isInstanceOf(NotBuilderException.class)
        .hasMessage(refused.formatted("no-such-space"));
    unknownToRecordReader
        .isInstanceOf(NotBuilderException.class)
        .hasMessage(refused.formatted("no-such-space"));
    notTheirs.isInstanceOf(NotBuilderException.class).hasMessage(refused.formatted("legal-acme"));
  }

  // The property this role stands on: being a builder opens the building endpoints and nothing
  // that a developer, the auditor or the admin reaches.
  @Test
  void givenABuilderWhoIsNoDeveloper_whenEveryOtherCheckRuns_thenEachRefusesAndNoSpaceIsTheirs() {
    // Arrange
    signIn(BUILDER);
    startRequest();
    when(spaces.list()).thenReturn(List.of(hr, legal));
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    // Act
    var developer = assertThatThrownBy(() -> access.developer("hr-acme"));
    boolean admin = access.admin();
    boolean developerAnywhere = access.developerAnywhere();
    boolean auditReader = access.auditReader();
    boolean developsOrAdmin = access.developsOrAdmin(hr);
    List<String> audited = access.auditedSpaces();
    List<String> developed = access.developedSpaces();
    List<Space> visible = access.visible(List.of(hr, legal));
    String roleInTheSpace = access.withCallerRole(hr).callerRole();

    // Assert
    developer.isInstanceOf(NotDeveloperException.class);
    assertThat(List.of(admin, developerAnywhere, auditReader, developsOrAdmin)).containsOnly(false);
    assertThat(audited).isEmpty();
    assertThat(developed).isEmpty();
    assertThat(visible).isEmpty();
    assertThat(roleInTheSpace).isNull();
  }

  @Test
  void givenARequest_whenBuilderRunsFirst_thenItReadsOneSpaceAndNoList() {
    // Arrange
    signIn(BUILDER);
    startRequest();
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));

    // Act
    boolean builder = access.builder("hr-acme");
    boolean recordReader = access.recordReader("hr-acme");

    // Assert: a building endpoint costs one lookup per check, never every space
    assertThat(builder).isTrue();
    assertThat(recordReader).isTrue();
    verify(spaces, times(2)).find("hr-acme");
    verify(spaces, never()).list();
  }

  static Stream<Arguments> whoDevelopsOrIsAdmin() {
    return Stream.of(
        arguments(named("the admin", Caller.of("admin@example.com", ADMIN_AUTHORITY)), true),
        arguments(named("a developer of the space", Caller.of(DEVELOPER)), true),
        arguments(named("a builder of the space", Caller.of(BUILDER)), false),
        arguments(named("the auditor", Caller.of("auditor@example.com", AUDITOR_AUTHORITY)), false),
        arguments(named("a developer of another space", Caller.of(LEGAL_DEVELOPER)), false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("whoDevelopsOrIsAdmin")
  void givenACaller_whenDevelopsOrAdmin_thenOnlyTheAdminAndTheSpacesDevelopers(
      Caller caller, boolean expected) {
    // Arrange
    caller.signIn();

    // Act
    boolean developsOrAdmin = access.developsOrAdmin(hr);

    // Assert
    assertThat(developsOrAdmin).isEqualTo(expected);
  }

  static Stream<Arguments> whoIsTheAuditor() {
    return Stream.of(
        arguments(named("the auditor", Caller.of("auditor@example.com", AUDITOR_AUTHORITY)), true),
        arguments(named("the admin", Caller.of("admin@example.com", ADMIN_AUTHORITY)), false),
        arguments(named("a developer of the space", Caller.of(DEVELOPER)), false),
        arguments(named("a builder of the space", Caller.of(BUILDER)), false),
        arguments(named("a token without an e-mail", Caller.of(null)), false));
  }

  // The record's readers who read every row of any space: the admin by admin(), the auditor by
  // this, which the admin's role does not answer for.
  @ParameterizedTest(name = "{0}")
  @MethodSource("whoIsTheAuditor")
  void givenACaller_whenAuditor_thenOnlyTheAuditor(Caller caller, boolean expected) {
    // Arrange
    caller.signIn();

    // Act
    boolean auditor = access.auditor();

    // Assert
    assertThat(auditor).isEqualTo(expected);
    verifyNoInteractions(spaces);
  }

  // Who is told what of a lending's record they have not seen yet, and has it kept under their
  // e-mail: a developer of the space with an e-mail. The admin's role and the auditor's answer
  // first, even where the space's list names them, and each reads the record as stored.
  @ParameterizedTest(name = "{0}: {5}")
  @CsvSource({
    "a developer with an e-mail,          dora@example.com, false, false, true,  true",
    "the admin who develops,              dora@example.com, true,  false, true,  false",
    "the auditor who develops,            dora@example.com, false, true,  true,  false",
    "a developer without an e-mail,       '',               false, false, true,  false",
    "someone the list does not name,      nora@example.com, false, false, false, false"
  })
  void givenACaller_whenReadsAsDeveloper_thenOnlyADeveloperOfTheSpaceWithAnEmailAndNeitherRole(
      String caller,
      String email,
      boolean admin,
      boolean auditor,
      boolean develops,
      boolean expected) {
    // Arrange: hr-acme's list names an empty e-mail too, which the admin's form refuses, so a
    // token whose e-mail is empty is on it, and only the want of an e-mail refuses that row
    Space listing =
        new Space(
            "hr-acme",
            "hr-acme",
            "",
            List.of(DEVELOPER, ""),
            List.of(BUILDER),
            List.of(),
            List.of(),
            List.of(),
            "jasmine",
            null,
            null,
            null,
            null);
    List<String> authorities = new ArrayList<>();
    if (admin) {
      authorities.add(ADMIN_AUTHORITY);
    }
    if (auditor) {
      authorities.add(AUDITOR_AUTHORITY);
    }
    signIn(Map.of("email", email), authorities.toArray(String[]::new));
    when(spaces.find("hr-acme")).thenReturn(Optional.of(listing));

    // Act
    boolean developer = passesTheDeveloperCheck("hr-acme");
    boolean readsAsDeveloper = access.readsAsDeveloper("hr-acme");

    // Assert: each but the one the list does not name passes the space's developer check, the one
    // without an e-mail by the list
    assertThat(developer).isEqualTo(develops);
    assertThat(readsAsDeveloper).isEqualTo(expected);
  }

  /** {@link Access#developer}, which refuses by throwing, as true or false. */
  private boolean passesTheDeveloperCheck(String spaceId) {
    try {
      return access.developer(spaceId);
    } catch (NotDeveloperException refused) {
      return false;
    }
  }

  /** Whether each may request an opening, decide one, and read openings and their record. */
  static Stream<Arguments> openingRoles() {
    return Stream.of(
        arguments(named("no role", Caller.of("nora@example.com")), false, false, false),
        arguments(named("a space's developer", Caller.of(DEVELOPER)), true, false, false),
        arguments(named("a space's builder", Caller.of(BUILDER)), false, false, false),
        arguments(
            named("the admin", Caller.of("admin@example.com", ADMIN_AUTHORITY)),
            false,
            false,
            true),
        arguments(
            named("the admin on a space's list", Caller.of(DEVELOPER, ADMIN_AUTHORITY)),
            false,
            false,
            true),
        arguments(
            named("the auditor", Caller.of("auditor@example.com", AUDITOR_AUTHORITY)),
            true,
            false,
            true),
        arguments(
            named("the approver", Caller.of("approver@example.com", APPROVER_AUTHORITY)),
            false,
            true,
            true),
        arguments(
            named(
                "the auditor and approver",
                Caller.of("auditor-approver@example.com", AUDITOR_AUTHORITY, APPROVER_AUTHORITY)),
            true,
            true,
            true));
  }

  // The admin requests nothing, even on a space's list (decision 6): the auditor's role itself
  // answers for a request, as for auditor(), and a space's list for its developers; a builder, who
  // develops nothing, and the approver request nothing. A developer reads no opening but their own,
  // which the service tells. Deciding and reading are roles alone: neither reads a space, so they
  // are asked before the request, which reads the lists.
  @ParameterizedTest(name = "{0}")
  @MethodSource("openingRoles")
  void givenRoles_whenOpeningsAreAsked_thenWhoMay(
      Caller caller, boolean requester, boolean approver, boolean reader) {
    // Arrange
    caller.signIn();
    when(spaces.list()).thenReturn(List.of(hr, legal));

    // Act
    boolean mayDecide = access.approver();
    boolean mayRead = access.openingsReader();
    int spacesReadByTheRoles = mockingDetails(spaces).getInvocations().size();
    boolean mayRequest = access.openingRequester();

    // Assert
    assertThat(mayRequest).isEqualTo(requester);
    assertThat(mayDecide).isEqualTo(approver);
    assertThat(mayRead).isEqualTo(reader);
    assertThat(spacesReadByTheRoles).isZero();
  }

  // The space a developer's request names: one whose list names them, and never for the admin
  @ParameterizedTest(name = "{0} for {1}, admin {2}: {3}")
  @CsvSource({
    "dora@example.com,      hr-acme,    false, true",
    "dora@example.com,      legal-acme, false, false",
    "dora@example.com,      no-space,   false, false",
    "dora@example.com,      hr-acme,    true,  false",
    "guest@example.com,     hr-acme,    false, false",
    "someone@example.com,   legal-acme, false, true"
  })
  void givenACaller_whenAskedWhetherTheyRequestForASpace_thenItsDevelopersAloneButTheAdmin(
      String email, String spaceId, boolean admin, boolean expected) {
    // Arrange
    signIn(email, admin ? new String[] {ADMIN_AUTHORITY} : new String[0]);
    when(spaces.find("hr-acme")).thenReturn(Optional.of(hr));
    when(spaces.find("legal-acme")).thenReturn(Optional.of(legal));

    // Act
    boolean requests = access.requestsFor(spaceId);

    // Assert
    assertThat(requests).isEqualTo(expected);
  }

  // The approver decides who reads a person's text and reads none of it: their role opens no audit
  // read, so an approver who develops no space is no audit reader.
  @Test
  void givenTheApproverAlone_whenTheAuditChecksRun_thenNoLineIsTheirs() {
    // Arrange
    signIn("approver@example.com", APPROVER_AUTHORITY);
    startRequest();
    when(spaces.list()).thenReturn(List.of(hr, legal));

    // Act
    boolean auditReader = access.auditReader();
    List<String> audited = access.auditedSpaces();

    // Assert
    assertThat(auditReader).isFalse();
    assertThat(audited).isEmpty();
  }

  static Stream<Arguments> buildSpaces() {
    return Stream.of(
        arguments(
            named("the admin: every space", Caller.of("admin@example.com", ADMIN_AUTHORITY)),
            List.of(
                new BuildSpaceDTO("hr-acme", "hr-acme", "", "admin"),
                new BuildSpaceDTO("legal-acme", "legal-acme", "", "admin"))),
        arguments(
            named("a developer of one who builds in the other", Caller.of(DEVELOPER)),
            List.of(
                new BuildSpaceDTO("hr-acme", "hr-acme", "", "developer"),
                new BuildSpaceDTO("legal-acme", "legal-acme", "", "builder"))),
        arguments(
            named("a builder of one", Caller.of(BUILDER)),
            List.of(new BuildSpaceDTO("hr-acme", "hr-acme", "", "builder"))),
        arguments(
            named("one on both lists of a space: its developer", Caller.of(LEGAL_DEVELOPER)),
            List.of(new BuildSpaceDTO("legal-acme", "legal-acme", "", "developer"))),
        arguments(
            named("the auditor: none", Caller.of("auditor@example.com", AUDITOR_AUTHORITY)),
            List.of()),
        arguments(named("someone no space lists: none", Caller.of("nora@example.com")), List.of()),
        arguments(named("a token without an e-mail: none", Caller.of(null)), List.of()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("buildSpaces")
  void givenACaller_whenBuildSpaces_thenTheSpacesTheyBuildInEachWithTheirRole(
      Caller caller, List<BuildSpaceDTO> expected) {
    // Arrange
    caller.signIn();

    // Act
    List<BuildSpaceDTO> theirs = access.buildSpaces(List.of(hr, legal));

    // Assert
    assertThat(theirs).isEqualTo(expected);
  }

  static Stream<Arguments> emailClaims() {
    Map<String, Object> listed = Map.of("email", List.of("guest@example.com"));
    String kelvin = "eri" + KELVIN_SIGN + "@example.com";
    return Stream.of(
        arguments(named("in another case", Map.of("email", "Guest@EXAMPLE.com")), BUILDER),
        arguments(named("with a letter that is no A to Z", Map.of("email", kelvin)), kelvin),
        arguments(named("none", Map.of()), null),
        arguments(named("empty", Map.of("email", "")), null),
        arguments(named("blank", Map.of("email", "  ")), null),
        arguments(named("no string", listed), null));
  }

  @ParameterizedTest(name = "an e-mail claim {0}")
  @MethodSource("emailClaims")
  void givenAToken_whenCallerEmail_thenItsEmailWithTheLettersAToZLowerCasedOrNull(
      Map<String, Object> claims, String expected) {
    // Arrange
    signIn(claims);

    // Act
    String email = access.callerEmail();

    // Assert
    assertThat(email).isEqualTo(expected);
  }

  static Stream<Arguments> actorClaims() {
    return Stream.of(
        arguments(
            named(
                "an e-mail: as sent",
                Map.of("email", "Guest@EXAMPLE.com", "preferred_username", "guest")),
            "Guest@EXAMPLE.com"),
        arguments(named("no e-mail: the username", Map.of("preferred_username", "guest")), "guest"),
        arguments(
            named("a blank e-mail: the username", Map.of("email", " ", "preferred_username", "g")),
            "g"),
        arguments(named("neither: the subject", Map.of()), "4f1c-sub"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("actorClaims")
  void givenAToken_whenActor_thenTheEmailAsSentElseTheUsername(
      Map<String, Object> claims, String expected) {
    // Arrange
    signIn(claims);

    // Act
    String actor = access.actor();

    // Assert
    assertThat(actor).isEqualTo(expected);
  }

  @Test
  void givenAToken_whenCreator_thenTheUsernameAndTheNameARowRecordsItsCreatorBy() {
    // Arrange
    signIn(
        Map.of(
            "email", "Guest@EXAMPLE.com", "preferred_username", "guest", "name", "Guest Visitor"));

    // Act
    Creator creator = access.creator();

    // Assert: as a controller reads it from the token it is handed
    assertThat(creator).isEqualTo(new Creator("guest", "Guest Visitor"));
  }

  @Test
  void givenNobodySignedIn_whenCreator_thenNone() {
    // Arrange: work outside a request, where no token is bound

    // Act
    Creator creator = access.creator();

    // Assert
    assertThat(creator).isNull();
  }

  @Test
  void givenNobodySignedIn_whenTheCallerIsAsked_thenNoEmailAndNoActor() {
    // Arrange: work outside a request, where no token is bound

    // Act
    String email = access.callerEmail();
    String actor = access.actor();

    // Assert
    assertThat(email).isNull();
    assertThat(actor).isNull();
  }

  @Test
  void givenAToken_whenTheSubjectIsAsked_thenItsSub() {
    // Arrange: an opening is its requester's by the subject, which no change of e-mail moves
    signIn("auditor@example.com", AUDITOR_AUTHORITY);

    // Act
    String subject = access.callerSubject();
    SecurityContextHolder.clearContext();
    String nobody = access.callerSubject();

    // Assert
    assertThat(subject).isEqualTo("4f1c-sub");
    assertThat(nobody).isNull();
  }

  static Stream<Arguments> tokensWithoutASub() {
    return Stream.of(
        arguments(named("no sub", (Object) null)),
        arguments(named("an empty sub", "")),
        arguments(named("a blank sub", " \t ")));
  }

  // An opening is its requester's by the sub, and an approver is told from the requester by it:
  // a token without one is refused as a role it lacks is, whoever it names otherwise
  @ParameterizedTest(name = "{0}")
  @MethodSource("tokensWithoutASub")
  void givenATokenWithoutASub_whenTheRequiredSubjectIsAsked_thenRefused(String sub) {
    // Arrange: the auditor's role and an e-mail, which do not stand in for it
    Jwt.Builder jwt =
        Jwt.withTokenValue("token").header("alg", "none").claim("email", "auditor@example.com");
    if (sub != null) {
      jwt.subject(sub);
    }
    SecurityContextHolder.getContext()
        .setAuthentication(
            new JwtAuthenticationToken(
                jwt.build(), List.of(new SimpleGrantedAuthority(AUDITOR_AUTHORITY))));

    // Act / Assert
    assertThatThrownBy(access::requiredSubject).isInstanceOf(AuthorizationDeniedException.class);
  }

  @Test
  void givenATokenWithASub_whenTheRequiredSubjectIsAsked_thenItsSub() {
    // Arrange
    signIn("auditor@example.com", AUDITOR_AUTHORITY);

    // Act
    String subject = access.requiredSubject();

    // Assert
    assertThat(subject).isEqualTo("4f1c-sub");
  }
}
