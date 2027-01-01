package com.reportix.aisolate.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ResultTest {

  static Stream<Named<Result>> resultsWithoutAFingerprint() {
    return Stream.of(
        named(
            "the constructor before the fingerprint",
            new Result(
                "e", 1, List.of("a"), List.of(Map.of("a", 1)), "rv", List.of("r"), "h", null)),
        named(
            "the constructor before labels",
            new Result("e", 1, List.of("a"), List.of(Map.of("a", 1)), "rv", List.of("r"), "h")),
        named("a denied query", Result.empty("e", "rv")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("resultsWithoutAFingerprint")
  void givenAResultBuiltWithoutTheFingerprint_whenRead_thenItCarriesTheEmptyOne(Result result) {
    // Arrange: plugin code compiled before the fingerprint, or a query that applied nothing

    // Act
    String fingerprint = result.obligationsHash();

    // Assert: empty, never null, so the audit line tells "nothing applied" from "not sent"
    assertThat(fingerprint).isEmpty();
  }

  @Test
  void givenTheLabelsConstructorBeforeFacts_whenLabelsAreBuilt_thenTheyListNoFacts() {
    // Arrange: the eight arguments a plugin compiled against the SDK before facts passes

    // Act
    Result.Labels labels =
        new Result.Labels(
            "id", "name", null, Map.of("amount", "EUR"), Map.of(), Map.of(), List.of("iban"), null);

    // Assert
    assertThat(labels)
        .isEqualTo(
            new Result.Labels(
                "id",
                "name",
                null,
                Map.of("amount", "EUR"),
                Map.of(),
                Map.of(),
                List.of("iban"),
                null,
                List.of()));
  }

  @Test
  void givenTheLabelsConstructorsBeforeGroups_whenLabelsAreBuilt_thenTheyListNoGroups() {
    // Arrange: the eight and nine arguments a plugin compiled against an earlier SDK passes

    // Act
    Result.Labels eight =
        new Result.Labels("id", "name", null, Map.of(), Map.of(), Map.of(), List.of(), null);
    Result.Labels nine =
        new Result.Labels(
            "id", "name", null, Map.of(), Map.of(), Map.of(), List.of(), null, List.of("drug"));

    // Assert
    assertThat(eight)
        .isEqualTo(
            new Result.Labels(
                "id", "name", null, Map.of(), Map.of(), Map.of(), List.of(), null, List.of(),
                List.of()));
    assertThat(nine)
        .isEqualTo(
            new Result.Labels(
                "id",
                "name",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                List.of(),
                null,
                List.of("drug"),
                null));
    assertThat(nine.groups()).isEmpty();
  }
}
