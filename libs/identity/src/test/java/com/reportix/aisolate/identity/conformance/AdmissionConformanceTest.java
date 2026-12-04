package com.reportix.aisolate.identity.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.identity.Principal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/admission/airlock.json}: gate 2 and gate 5's admission over the
 * validated token's claims, and a draft's testers after it, shared with the Python runtimes; a case
 * marked {@code door} by the door's admission, which takes the airlock's tool callers in the place
 * of its callers.
 */
class AdmissionConformanceTest {

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final JsonNode FILE = read();

  static Stream<Arguments> cases() {
    return casesWhereDoorIs(false);
  }

  static Stream<Arguments> doorCases() {
    return casesWhereDoorIs(true);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenClaimsAndAirlockLists_whenAdmitted_thenAdmittedOrRefusedForTheExpectedReason(
      JsonNode admission) {
    // Arrange
    JsonNode airlock = airlockOf(admission);
    List<String> callers = strings(airlock.path("callers"));
    List<String> clients = strings(airlock.path("clients"));
    Principal principal = principalOf(admission);

    // Act
    Optional<Principal.AdmissionFailure> failure =
        principal.admissionFailure(rolesOf(airlock), callers, clients, testersOf(admission));

    // Assert
    assertExpected(admission, failure);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("doorCases")
  void givenClaimsAndAirlockLists_whenAdmittedAtTheDoor_thenAdmittedOrRefusedForTheExpectedReason(
      JsonNode admission) {
    // Arrange
    JsonNode airlock = airlockOf(admission);
    List<String> toolCallers = strings(airlock.path("toolCallers"));
    List<String> clients = strings(airlock.path("clients"));
    Principal principal = principalOf(admission);

    // Act
    Optional<Principal.AdmissionFailure> failure =
        principal.toolCallerAdmissionFailure(
            rolesOf(airlock), toolCallers, clients, testersOf(admission));

    // Assert
    assertExpected(admission, failure);
  }

  private static Stream<Arguments> casesWhereDoorIs(boolean door) {
    List<Arguments> cases = new ArrayList<>();
    FILE.path("cases")
        .forEach(c -> {
          if (isDoor(c) == door) {
            cases.add(arguments(named(c.path("id").asString(), c)));
          }
        });
    return cases.stream();
  }

  /**
   * The JSON value {@code true} alone, as Python's {@code is True}: never a coerced string or 1.
   */
  private static boolean isDoor(JsonNode admission) {
    return admission.path("door").isBoolean() && admission.path("door").booleanValue();
  }

  private static JsonNode airlockOf(JsonNode admission) {
    return FILE.path("airlocks").path(admission.path("airlock").asString());
  }

  /** The space's roles followed by the airlock's own, without duplicates. */
  private static List<String> rolesOf(JsonNode airlock) {
    Set<String> roles = new LinkedHashSet<>(strings(FILE.path("space").path("roles")));
    roles.addAll(strings(airlock.path("roles")));
    return List.copyOf(roles);
  }

  /** Absent is a version that is no draft; an empty list is a draft nobody can ask. */
  private static List<String> testersOf(JsonNode admission) {
    return admission.has("testers") ? strings(admission.path("testers")) : null;
  }

  private static Principal principalOf(JsonNode admission) {
    Map<String, Object> claims =
        JSON.treeToValue(admission.path("claims"), new TypeReference<Map<String, Object>>() {});
    return Principal.of(claims, Principal.DEFAULT_ROLES_CLAIM);
  }

  private static void assertExpected(
      JsonNode admission, Optional<Principal.AdmissionFailure> failure) {
    JsonNode expect = admission.path("expect");
    assertThat(failure.isEmpty()).isEqualTo(expect.path("admitted").asBoolean());
    if (failure.isPresent()) {
      assertThat(failure.get().name().toLowerCase(Locale.ROOT))
          .isEqualTo(expect.path("reason").asString());
    }
  }

  private static List<String> strings(JsonNode array) {
    List<String> strings = new ArrayList<>();
    array.forEach(item -> strings.add(item.asString()));
    return strings;
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "admission", "airlock.json").toFile());
  }
}
