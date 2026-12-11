package com.reportix.aisolate.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PrincipalTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final Map<String, Object> KEYCLOAK_CLAIMS =
      Map.of(
          "sub", "u-1",
          "email", "eric@example.com",
          "azp", "acme-chat",
          "realm_access", Map.of("roles", List.of("employee", "offline_access")),
          "roles", "single");

  @ParameterizedTest
  @CsvSource({
    "realm_access.roles, 'employee,offline_access'",
    "roles, single",
    "missing.path, ''",
  })
  void givenClaims_whenRolesAtPath_thenListOrEmpty(String path, String expected) {
    // Arrange
    List<String> want = expected.isEmpty() ? List.of() : List.of(expected.split(","));

    // Act
    List<String> roles = Principal.roles(KEYCLOAK_CLAIMS, path);

    // Assert
    assertThat(roles).containsExactlyElementsOf(want);
  }

  @Test
  void givenKeycloakClaims_whenOf_thenSubRolesCallerAndEmail() {
    // Arrange / Act
    Principal principal = Principal.of(KEYCLOAK_CLAIMS, "realm_access.roles");

    // Assert
    assertThat(principal.sub()).isEqualTo("u-1");
    assertThat(principal.roles()).containsExactlyInAnyOrder("employee", "offline_access");
    assertThat(principal.azp()).isEqualTo("acme-chat");
    assertThat(principal.email()).isEqualTo("eric@example.com");
  }

  @Test
  void givenNoSub_whenOf_thenRejected() {
    // Arrange / Act
    Throwable thrown =
        catchThrowable(() -> Principal.of(Map.of("email", "x"), "realm_access.roles"));

    // Assert
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void givenIdentityJoin_whenOf_thenAttributesComeOnlyFromClaimsAndJoin() {
    // Arrange / Act
    Principal principal = Principal.of(KEYCLOAK_CLAIMS, "realm_access.roles", "employee_id", 2);

    // Assert
    assertThat(principal.attribute("employee_id")).isEqualTo(2);
    assertThat(principal.attribute("email")).isEqualTo("eric@example.com");
    assertThat(principal.attribute("badge")).isNull();
    assertThat(principal.attribute(null)).isNull();
  }

  static Stream<Arguments> testerLists() {
    return Stream.of(
        arguments(named("an empty entry", List.of(""))),
        arguments(named("an empty entry among others", List.of("", "eric@example.com"))),
        arguments(named("one tester", List.of("eric@example.com"))),
        arguments(named("none", List.of())));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("testerLists")
  void givenDraftAndEmptyEmail_whenAdmissionAsked_thenRefusedAsNoTester(List<String> testers) {
    // Arrange: admission holds on its own inputs, not only behind a loader that refuses a blank
    // tester
    Principal principal = employeeWithEmail("");

    // Act
    Optional<Principal.AdmissionFailure> failure =
        principal.admissionFailure(List.of("employee"), List.of("*"), List.of(), testers);

    // Assert
    assertThat(failure).contains(Principal.AdmissionFailure.TESTER);
  }

  @ParameterizedTest
  @ValueSource(strings = {" ", "\t", "\u00a0", "\u2003"})
  void givenDraftAndEmailOfWhiteSpace_whenAdmissionAsked_thenComparedAsAnyOtherEmail(String email) {
    // Arrange: only the empty string is empty. What white space is differs between Java and Python
    // (a no-break space is none to isBlank), so neither language trims the e-mail or tests it for
    // one
    Principal principal = employeeWithEmail(email);

    // Act
    Optional<Principal.AdmissionFailure> listed =
        principal.admissionFailure(List.of("employee"), List.of("*"), List.of(), List.of(email));
    Optional<Principal.AdmissionFailure> notListed =
        principal.admissionFailure(
            List.of("employee"), List.of("*"), List.of(), List.of("eric@example.com"));

    // Assert
    assertThat(listed).isEmpty();
    assertThat(notListed).contains(Principal.AdmissionFailure.TESTER);
  }

  /**
   * Every case of {@code conformance/cases/admission/airlock.json}, whichever form judges it there:
   * the principal, the airlock's roles (its space's then its own), its machine clients and the
   * case's testers.
   */
  static Stream<Arguments> everyAdmissionCase() {
    JsonNode file =
        JSON.readTree(
            Path.of(System.getProperty("aisolate.conformance.dir"), "admission", "airlock.json")
                .toFile());
    return file.path("cases")
        .valueStream()
        .map(c -> {
          JsonNode airlock = file.path("airlocks").path(c.path("airlock").asString());
          Set<String> roles = new LinkedHashSet<>(strings(file.path("space").path("roles")));
          roles.addAll(strings(airlock.path("roles")));
          Map<String, Object> claims =
              JSON.treeToValue(c.path("claims"), new TypeReference<Map<String, Object>>() {});
          return arguments(
              named(c.path("id").asString(), Principal.of(claims, Principal.DEFAULT_ROLES_CLAIM)),
              List.copyOf(roles),
              strings(airlock.path("clients")),
              c.has("testers") ? strings(c.path("testers")) : null);
        });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("everyAdmissionCase")
  void givenALendingAdmission_whenItRefuses_thenNeverForTheClient(
      Principal principal, List<String> roles, List<String> clients, List<String> testers) {
    // Arrange: every token of the file, those the chat and the door refuse for their calling
    // client among them (no azp, one no list holds, a tool caller at the chat, a caller at the
    // door): the lending stands in the place of every caller list, so no client is refused

    // Act
    Optional<Principal.AdmissionFailure> failure =
        principal.lendingAdmissionFailure(roles, clients, testers);

    // Assert
    assertThat(failure).isNotEqualTo(Optional.of(Principal.AdmissionFailure.CLIENT));
  }

  /**
   * A connector listing employee, with knime among its machine clients: each token, and what its
   * form answers.
   */
  static Stream<Arguments> tokensAtAConnector() {
    Optional<Principal.AdmissionFailure> admitted = Optional.empty();
    Optional<Principal.AdmissionFailure> role = Optional.of(Principal.AdmissionFailure.ROLE);
    Optional<Principal.AdmissionFailure> client = Optional.of(Principal.AdmissionFailure.CLIENT);
    return Stream.of(
        arguments(
            named(
                "a person with a listed role",
                tokenOf("acme-chat", "eric@example.com", "employee")),
            admitted),
        arguments(
            named("a person without one", tokenOf("acme-chat", "eric@example.com", "intern")),
            role),
        arguments(
            named("a machine client with a listed role", tokenOf("knime", null, "employee")),
            client),
        arguments(named("a machine client without one", tokenOf("knime", null)), client),
        arguments(
            named(
                "a token without an e-mail from a client not listed, with a listed role",
                tokenOf("acme-chat", null, "employee")),
            admitted),
        arguments(
            named(
                "a token without an e-mail from a client not listed, without one",
                tokenOf("acme-chat", null, "intern")),
            role),
        arguments(
            named(
                "a person with a listed role and no calling client",
                tokenOf(null, "eric@example.com", "employee")),
            admitted));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tokensAtAConnector")
  void givenATokenAtAConnector_whenAdmitted_thenAsTheConnectorsFormSays(
      Principal principal, Optional<Principal.AdmissionFailure> expected) {
    // Arrange: a machine client's token is never admitted, whatever its roles; any other token is
    // judged by its role, as at every gate, so an identity provider that puts no e-mail in its
    // people's tokens still has them admitted. Callers are not read: the lending stands where they
    // would. No draft is asked, since a connector is none

    // Act
    Optional<Principal.AdmissionFailure> failure =
        principal.connectorAdmissionFailure(List.of("employee"), List.of("knime"));

    // Assert
    assertThat(failure).isEqualTo(expected);
  }

  private static List<String> strings(JsonNode array) {
    return array.valueStream().map(JsonNode::asString).toList();
  }

  /**
   * A token through {@code azp} with {@code email}, holding {@code roles}; null claims left out.
   */
  private static Principal tokenOf(String azp, String email, String... roles) {
    Map<String, Object> claims = new HashMap<>();
    claims.put("sub", "u-1");
    claims.put("realm_access", Map.of("roles", List.of(roles)));
    if (azp != null) {
      claims.put("azp", azp);
    }
    if (email != null) {
      claims.put("email", email);
    }
    return Principal.of(claims, Principal.DEFAULT_ROLES_CLAIM);
  }

  private static Principal employeeWithEmail(String email) {
    Map<String, Object> claims = new HashMap<>(KEYCLOAK_CLAIMS);
    claims.put("email", email);
    return Principal.of(claims, Principal.DEFAULT_ROLES_CLAIM);
  }
}
