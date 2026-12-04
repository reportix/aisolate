package com.reportix.aisolate.backend.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The largest line the ingest takes follows a gateway's limits, a gateway's line holding a whole
 * request or answer sealed, as base64; and it is a size in bytes, as sent.
 */
class AuditServiceTest {

  @ParameterizedTest
  @CsvSource({
    // The defaults: 4 × ceil((1,048,576 + 16) / 3) + 65,536
    "1048576, 1048576, 1463660",
    // The larger limit decides, the answer's as the request's: 4 × ceil(4,194,320 / 3) + 65,536
    "4194304, 1048576, 5657964",
    "1048576, 4194304, 5657964",
    // A part and its tag of 1,048,593 bytes, a multiple of 3, then one byte more: a quartet more
    "1048577, 0, 1463660",
    "1048578, 0, 1463664",
    // Never below the 1 MiB an exchange had
    "1000, 1000, 1048576",
    "0, 0, 1048576"
  })
  void givenAGatewaysLimits_whenTheLargestLineIsComputed_thenTheLargerPartSealedAndRoomBesideIt(
      long maxRequestBytes, long maxAnswerBytes, long largest) {
    // Arrange / Act
    long computed = AuditService.maxLine(maxRequestBytes, maxAnswerBytes);

    // Assert
    assertThat(computed).isEqualTo(largest);
  }

  static Stream<Arguments> bodiesBySize() {
    return Stream.of(
        // Within the limit, the size lets it by and the line is read
        arguments(named("1,463,660 bytes", "x".repeat(1_463_660)), "400 not a JSON object"),
        arguments(named("1,463,661 bytes", "x".repeat(1_463_661)), "400 larger than 1463660 bytes"),
        // Two bytes a char: within the limit in chars, past it in bytes
        arguments(
            named("731,831 chars of 2 bytes", "é".repeat(731_831)),
            "400 larger than 1463660 bytes"),
        // Four bytes a pair of chars
        arguments(
            named("365,916 pairs of 4 bytes", "😀".repeat(365_916)),
            "400 larger than 1463660 bytes"));
  }

  @ParameterizedTest
  @MethodSource("bodiesBySize")
  void givenABody_whenIngested_thenRefusedPastTheLargestLineInBytesWhateverItsLengthInChars(
      String body, String expected) {
    // Arrange: the defaults; nothing past the size and the reading is reached
    AuditService audit =
        new AuditService(
            null,
            new AuditProperties("key", 8085, 84, null),
            new AuditProperties.Gateway(1_048_576, 1_048_576),
            null);

    // Act
    String verdict;
    try {
      audit.ingest("token", body);
      verdict = "taken";
    } catch (AuditException refused) {
      verdict = refused.getStatus().value() + " " + refused.getMessage();
    }

    // Assert
    assertThat(verdict).isEqualTo(expected);
  }
}
