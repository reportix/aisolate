package com.reportix.aisolate.backend.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The largest line the ingest takes follows a gateway's limits, a gateway's line holding a whole
 * request or answer sealed, as base64; and it is a size in bytes, as sent. What a read holds in
 * memory is bounded too, since such lines can pass a megabyte each: the JSON export by its stored
 * size, the PDF's and the XBRL report's lines without a gateway's, verify's pages in bytes. The
 * data error names a data source of the airlock's own, never one a borrowed call read.
 */
class AuditServiceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** When the borrowing example's exchange began. */
  private static final Instant BORROWED_AT = Instant.parse("2026-12-06T10:42:17.381Z");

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
            new AuditProperties("key", 8085, 84, null, ""),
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

  @Test
  void givenStoredLinesPastTheExportsBound_whenExportedAsJson_then400AndNoBodyRead() {
    // Arrange: the lines' stored sizes, as PostgreSQL keeps them, one byte past the bound
    Recording repository = new Recording(AuditService.EXPORT_BYTES + 1);
    AuditService audit = service(repository);

    // Act
    Throwable thrown =
        catchThrowable(() -> audit.exported("hr", null, null, null, null, null, null));

    // Assert: refused before a page is listed, so before a body is read
    assertThat(thrown)
        .isInstanceOfSatisfying(
            AuditException.class,
            e -> {
              assertThat(e.getStatus().value()).isEqualTo(400);
              assertThat(e.getMessage()).isEqualTo(AuditService.EXPORT_TOO_LARGE);
            });
    assertThat(repository.listed).isEmpty();
    assertThat(repository.bodiesAsked).isEmpty();
  }

  @Test
  void givenStoredLinesWithinTheExportsBound_whenExportedAsJson_thenEveryLineWithItsBody() {
    // Arrange
    Recording repository = new Recording(AuditService.EXPORT_BYTES);
    AuditService audit = service(repository);

    // Act
    List<AuditRepository.Row> rows = audit.exported("hr", null, null, null, null, null, null);

    // Assert: a gateway's lines among them, as the JSON export holds them
    assertThat(rows).extracting(AuditRepository.Row::body).containsExactly("{\"id\":1}");
    assertThat(repository.listed)
        .singleElement()
        .satisfies(f -> {
          assertThat(f.gatewayLines()).isTrue();
          assertThat(f.space()).isEqualTo("hr");
        });
  }

  @Test
  void givenAnyLines_whenTheReportsLinesAreRead_thenTheListLeavesAGatewaysOutUnmeasured() {
    // Arrange: the PDF and the XBRL report, which hold an airlock's lines alone
    Recording repository = new Recording(Long.MAX_VALUE);
    AuditService audit = service(repository);

    // Act
    audit.reported("hr", null, null, null, null, null, null);

    // Assert: left out by the list's own query, so no body of one is read
    assertThat(repository.listed)
        .singleElement()
        .satisfies(f -> assertThat(f.gatewayLines()).isFalse());
    assertThat(repository.measured).isZero();
  }

  @Test
  void givenAChain_whenVerified_thenEachPageIsBoundedInBytesAsWellAsInLines() {
    // Arrange
    Recording repository = new Recording(0);
    AuditService audit = service(repository);

    // Act
    audit.verify("hr", "contracts");

    // Assert
    assertThat(repository.chainBytes).containsExactly(AuditService.CHAIN_BYTES);
  }

  static Stream<Arguments> borrowedCallsThatFailed() {
    List<Arguments> lines = new ArrayList<>();
    // The words a borrowed call's entry takes, and the two a tool server's own _meta gives, which
    // the borrowing pod never writes on one (Decision 7) but the ingest stores unchecked
    for (String error :
        List.of(
            "failed", "not_lent", "lender_unreachable", "limit", "login_refused", "unreachable")) {
      lines.add(
          arguments(
              named("the borrowed call " + error, borrowedExchange(line -> failed(line, 1, error))),
              null));
    }
    // The airlock's own call that failed after it is still the airlock's to fix
    lines.add(
        arguments(
            named(
                "the borrowed call login_refused, then an own call unreachable",
                borrowedExchange(line -> {
                  failed(line, 1, "login_refused");
                  failed(line, 0, "unreachable");
                  ArrayNode tools = (ArrayNode) line.path("tools");
                  tools.add(tools.remove(0));
                })),
            new AuditService.DataError("planning", "unreachable", BORROWED_AT)));
    return lines.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("borrowedCallsThatFailed")
  void givenABorrowedCallThatFailed_whenTheDataErrorIsAsked_thenItIsNoDataSourceOfThisAirlock(
      String body, AuditService.DataError expected) {
    // Act
    Optional<AuditService.DataError> error = AuditService.dataErrorOf(body, BORROWED_AT);

    // Assert: a borrowed call read the lending airlock's data source, which no setting of this
    // airlock's owner fixes, whatever its entry says
    assertThat(error).isEqualTo(Optional.ofNullable(expected));
  }

  /** The borrowing example's exchange line, as its pod writes it, after {@code change}. */
  private static String borrowedExchange(Consumer<ObjectNode> change) {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    ObjectNode line =
        (ObjectNode) JSON.readTree(Path.of(cases, "audit", "exchange-borrowed.json").toFile());
    change.accept(line);
    return JSON.writeValueAsString(line);
  }

  /** The line's call at this place failed for this reason: it read no row. */
  private static void failed(ObjectNode line, int call, String error) {
    ObjectNode tool = (ObjectNode) line.path("tools").path(call);
    tool.putNull("rows");
    tool.put("error", error);
  }

  private static AuditService service(AuditRepository repository) {
    return new AuditService(
        repository,
        new AuditProperties("key", 8085, 84, null, ""),
        new AuditProperties.Gateway(1_048_576, 1_048_576),
        TransactionOperations.withoutTransaction());
  }

  /**
   * The table as the service asks it: one line, stored at the size given, and what was asked.
   * Nothing reaches a database.
   */
  private static final class Recording extends AuditRepository {

    private final long size;
    private final List<Filter> listed = new ArrayList<>();
    private final List<Long> bodiesAsked = new ArrayList<>();
    private final List<Long> chainBytes = new ArrayList<>();
    private int measured;

    Recording(long size) {
      super(null);
      this.size = size;
    }

    @Override
    public void becomeWriter() {}

    @Override
    public long size(Filter f) {
      measured++;
      return size;
    }

    @Override
    public List<Row> list(Filter f, Long before, int limit) {
      listed.add(f);
      return List.of(new Row(1, Instant.EPOCH, null, AuditLine.GENESIS, "h", null));
    }

    @Override
    public Map<Long, String> bodies(List<Long> ids) {
      bodiesAsked.addAll(ids);
      return Map.of(1L, "{\"id\":1}");
    }

    @Override
    public Extent extent(String space, String airlock) {
      return new Extent(0, null, null);
    }

    @Override
    public Optional<String> head(String space, String airlock) {
      return Optional.empty();
    }

    @Override
    public List<Row> chain(String space, String airlock, long after, int limit, long maxBytes) {
      chainBytes.add(maxBytes);
      return List.of();
    }
  }
}
