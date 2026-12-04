package com.reportix.aisolate.toolserver.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.toolserver.domain.rules.Obligations;
import com.reportix.aisolate.toolserver.domain.rules.ObligationsHash;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;

/**
 * {@code conformance/cases/rules/obligations-hash.json}: the fingerprint of the restrictions a
 * governed query applied, its canonical text and its hash. The file's hashes were taken of the
 * hand-written texts, not of this code's output, so the code is held to the rule, not to itself.
 */
class ObligationsHashConformanceTest {

  private static final JsonNode FILE = ConformanceCases.file("rules", "obligations-hash.json");

  static Stream<Arguments> cases() {
    return ConformanceCases.cases(FILE);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenObligations_whenFingerprinted_thenTheCasesTextAndHash(JsonNode testCase) {
    // Arrange: read with decimals kept exact, so 2.50 reaches the code as the decimal it is
    String ruleVersion = testCase.path("rule_version").asString();
    Obligations obligations = ConformanceCases.obligations(testCase.path("obligations"));
    JsonNode expect = testCase.path("expect");

    // Act
    String canonical = ObligationsHash.canonical(ruleVersion, obligations);
    String hash = ObligationsHash.of(ruleVersion, obligations);

    // Assert
    assertThat(canonical).isEqualTo(expect.path("canonical").asString());
    assertThat(hash).isEqualTo(expect.path("obligations_hash").asString());
  }
}
