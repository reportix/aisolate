package com.reportix.aisolate.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingConsumer;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class BorrowedTest {

  /**
   * borrowed-file.json's secret for hr-contracts: the base64url of the text {@code borrowing
   * conformance secret #01}, no credential.
   */
  private static final String SECRET = "Ym9ycm93aW5nIGNvbmZvcm1hbmNlIHNlY3JldCAjMDE";

  /** What a secret looks like wherever it is: 43 characters of the base64url alphabet in a row. */
  private static final Pattern LIKE_A_SECRET = Pattern.compile("[A-Za-z0-9_-]{43}");

  private static final Borrowed.Entry HR_CONTRACTS =
      new Borrowed.Entry(
          "hr-acme",
          "hr-contracts",
          "v2",
          Borrowed.AIRLOCK,
          "http://hr-acme-hr-contracts-v2-airlock:8082/lending/mcp",
          SECRET,
          List.of("read_headcount", "read_salaries"));

  @TempDir Path dir;

  @Test
  void givenAnEntry_whenPrinted_thenItsKindAndNoSecret() {
    // Arrange: an entry may land in a log line or an exception's message, and the secret goes in
    // the AIsolate-Lending header alone; hr-contracts lent by a connector, so that its kind is a
    // word no other field of the entry holds
    Borrowed.Entry connector =
        new Borrowed.Entry(
            HR_CONTRACTS.space(),
            HR_CONTRACTS.airlock(),
            HR_CONTRACTS.version(),
            Borrowed.CONNECTOR,
            HR_CONTRACTS.url(),
            SECRET,
            HR_CONTRACTS.tools());
    Borrowed borrowed = new Borrowed(List.of(connector));

    // Act
    String entry = connector.toString();
    String whole = borrowed.toString();

    // Assert: nor any part long enough to be one; the rest stays, so a line still tells which
    // lending it is and what lends it
    assertThat(entry).doesNotContain(SECRET).doesNotContainPattern(LIKE_A_SECRET);
    assertThat(whole).doesNotContain(SECRET).doesNotContainPattern(LIKE_A_SECRET);
    assertThat(entry)
        .contains(
            "hr-acme", "hr-contracts", "v2", "kind=connector", HR_CONTRACTS.url(), "read_salaries");
    assertThat(whole).contains(entry);
  }

  static Stream<Arguments> kinds() {
    return Stream.of(
        arguments(named("an airlock", Borrowed.AIRLOCK), false),
        arguments(named("a connector", Borrowed.CONNECTOR), true));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("kinds")
  void givenAnEntryOfEachKind_whenParsed_thenConnectorTellsThem(String kind, boolean connector) {
    // Arrange: the controller's word on what lends, which the asking pod takes from this file
    // alone and never from what a lender answers
    String text = borrowedFile("v2", kind);

    // Act
    Borrowed.Entry entry = Borrowed.parse(text).lending("hr-contracts").orElseThrow();

    // Assert
    assertThat(entry.kind()).isEqualTo(kind);
    assertThat(entry.connector()).isEqualTo(connector);
  }

  static Stream<Arguments> unreadableFiles() {
    // The controller's file but for a byte that is no UTF-8 in a member the reader does not know:
    // a decoder that replaced it would read a file that lends
    String text = "{\"v\":\"?\"," + borrowedFile("v2").substring(1);
    byte[] notUtf8 = text.getBytes(StandardCharsets.US_ASCII);
    notUtf8[text.indexOf('?')] = (byte) 0xFF;
    return Stream.of(
        arguments(
            named(
                "a directory in the file's place",
                (ThrowingConsumer<Path>) Files::createDirectory)),
        arguments(
            named(
                "bytes that are not UTF-8",
                (ThrowingConsumer<Path>) file -> Files.write(file, notUtf8))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unreadableFiles")
  void givenADirectory_whenTheFileIsUnreadable_thenNothingIsLent(ThrowingConsumer<Path> placed)
      throws Throwable {
    // Arrange
    placed.accept(dir.resolve(Borrowed.FILE));

    // Act
    Borrowed borrowed = Borrowed.read(dir.toString());

    // Assert
    assertThat(borrowed).isEqualTo(Borrowed.NOTHING);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " ", "\t"})
  void givenADirectoryThatIsNullOrBlank_whenRead_thenNothing(String directory) {
    // Arrange: a blank directory would read borrowed.json of the pod's working directory, which is
    // no file the controller wrote

    // Act
    Borrowed borrowed = Borrowed.read(directory);

    // Assert
    assertThat(borrowed).isEqualTo(Borrowed.NOTHING);
  }

  @Test
  void givenAFileReplaced_whenReadAgain_thenTheNewFile() throws IOException {
    // Arrange: the kubelet swaps a Secret's files under the running pod, so a lending moved to
    // another version must be read at the next exchange, with no restart
    Path file = dir.resolve(Borrowed.FILE);
    Files.writeString(file, borrowedFile("v2"));
    Borrowed before = Borrowed.read(dir.toString());
    Files.writeString(file, borrowedFile("v3"));

    // Act
    Borrowed after = Borrowed.read(dir.toString());

    // Assert
    assertThat(before.lending("hr-contracts")).contains(HR_CONTRACTS);
    assertThat(after.lending("hr-contracts").map(Borrowed.Entry::url))
        .contains("http://hr-acme-hr-contracts-v3-airlock:8082/lending/mcp");
  }

  static Stream<Arguments> texts() {
    return Stream.of(
        arguments(named("null", null)),
        arguments(named("1 MiB of {", "{".repeat(1 << 20))),
        arguments(named("1 MiB of [, past the parser's depth limit", "[".repeat(1 << 20))),
        arguments(
            named(
                "a lone surrogate in a space",
                borrowedFile("v2").replace("\"space\":\"hr-acme\"", "\"space\":\"\\uD800\""))),
        arguments(named("from null", "{\"from\":null}")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("texts")
  void givenAnyText_whenParsed_thenItNeverThrows(String text) {
    // Arrange: the pod reads the file at each exchange, and a throw there would fail the exchange
    // for a file that should lend nothing
    Borrowed[] parsed = new Borrowed[1];

    // Act
    Throwable thrown = catchThrowable(() -> parsed[0] = Borrowed.parse(text));

    // Assert
    assertThat(thrown).isNull();
    assertThat(parsed[0]).isEqualTo(Borrowed.NOTHING);
  }

  static Stream<Arguments> lendingAirlocks() {
    return Stream.of(
        arguments(named("one that lends", "hr-contracts"), Optional.of("hr-acme")),
        arguments(named("another that lends", "budget"), Optional.of("finance")),
        arguments(named("one that lends nothing", "planning"), Optional.empty()),
        arguments(named("one in another case", "HR-Contracts"), Optional.empty()),
        arguments(named("null", null), Optional.empty()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lendingAirlocks")
  void givenALendingAirlock_whenItsEntryIsAsked_thenItsOwnOrNone(
      String airlock, Optional<String> space) {
    // Arrange: what the pod reads for a borrowed tool of that airlock
    Borrowed borrowed =
        new Borrowed(
            List.of(
                new Borrowed.Entry(
                    "finance",
                    "budget",
                    "v3",
                    Borrowed.AIRLOCK,
                    "http://finance-budget-v3-airlock:8082/lending/mcp",
                    SECRET,
                    List.of()),
                HR_CONTRACTS));

    // Act
    Optional<Borrowed.Entry> entry = borrowed.lending(airlock);

    // Assert
    assertThat(entry.map(Borrowed.Entry::space)).isEqualTo(space);
  }

  @Test
  void givenTheControllersAddress_whenAddressed_thenItIsThePodsName() {
    // Arrange: the lending version's airlock pod, on its lending port, at its lending entry

    // Act
    String address = Borrowed.address("hr-acme", "hr-contracts", "v2");

    // Assert
    assertThat(address).isEqualTo("http://hr-acme-hr-contracts-v2-airlock:8082/lending/mcp");
  }

  /** The controller's file lending hr-contracts' two tools from that version under SECRET. */
  private static String borrowedFile(String version) {
    return borrowedFile(version, Borrowed.AIRLOCK);
  }

  /** The same, its lending version of that kind. */
  private static String borrowedFile(String version, String kind) {
    return "{\"from\":[{\"space\":\"hr-acme\",\"airlock\":\"hr-contracts\",\"version\":\""
        + version
        + "\",\"kind\":\""
        + kind
        + "\",\"url\":\"http://hr-acme-hr-contracts-"
        + version
        + "-airlock:8082/lending/mcp\",\"secret\":\""
        + SECRET
        + "\",\"tools\":[\"read_headcount\",\"read_salaries\"]}]}";
  }
}
