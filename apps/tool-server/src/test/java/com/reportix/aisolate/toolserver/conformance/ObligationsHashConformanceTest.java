package com.reportix.aisolate.toolserver.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.toolserver.domain.rules.Obligations;
import com.reportix.aisolate.toolserver.domain.rules.ObligationsHash;
import com.reportix.aisolate.toolserver.domain.rules.RowPredicate;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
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

  /**
   * Bytes, which no case can carry (the README's "Values no case can carry"): {@code toString} of a
   * {@code byte[]} is its identity, which changes from call to call. {@code
   * test_obligations_hash.py} pins the same text and hash.
   */
  @Test
  void givenBytes_whenFingerprinted_thenTheirLowerCaseHex() {
    // Arrange: a bytea column's value, as the identity join's driver returns it
    byte[] bytes = {0x00, (byte) 0xFF, 0x10, (byte) 0xAB};
    Obligations obligations =
        new Obligations(
            false, List.of(new RowPredicate("c", bytes)), Set.of(), Set.of(), null, List.of());

    // Act
    String canonical = ObligationsHash.canonical("rv", obligations);
    String hash = ObligationsHash.of("rv", obligations);

    // Assert
    assertThat(canonical)
        .isEqualTo(
            "{\"all_rows\":false,\"hidden\":[],\"masked\":[],\"min_group_size\":null,"
                + "\"rows\":[{\"column\":\"c\",\"value\":\"00ff10ab\"}],\"rule_version\":\"rv\"}");
    assertThat(hash).isEqualTo("689aa9c2988cddcf073e498a7cdefa587eafbf6f6aaa7f374c9ebcac6655c58d");
  }
}
