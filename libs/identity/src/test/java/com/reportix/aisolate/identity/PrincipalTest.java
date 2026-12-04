package com.reportix.aisolate.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class PrincipalTest {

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

  private static Principal employeeWithEmail(String email) {
    Map<String, Object> claims = new HashMap<>(KEYCLOAK_CLAIMS);
    claims.put("email", email);
    return Principal.of(claims, Principal.DEFAULT_ROLES_CLAIM);
  }
}
