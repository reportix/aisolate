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
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingConsumer;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class LentTest {

  /**
   * lent-file.json's secret for workforce-cost: the base64url of the text {@code lending
   * conformance secret no. 1}, no credential.
   */
  private static final String SECRET = "bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDE";

  /** Its SHA-256 as lent-file.json's file holds it, computed apart from both readers. */
  private static final String SECRET_SHA256 =
      "da966880baf30464701ba6875687dd774c46a35183c5179db034eca508f22830";

  @TempDir Path dir;

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " ", "\t"})
  void givenADirectoryThatIsNullOrBlank_whenRead_thenNothing(String directory) {
    // Arrange: a blank directory would read lent.json of the pod's working directory, which is no
    // file the controller wrote

    // Act
    Lent lent = Lent.read(directory);

    // Assert
    assertThat(lent).isEqualTo(Lent.NOTHING);
  }

  static Stream<Arguments> unreadableFiles() {
    // The controller's file but for a byte that is no UTF-8 in a member the reader does not know:
    // a decoder that replaced it would read a file that lends
    String text = "{\"v\":\"?\"," + lentFile("planning", "workforce-cost").substring(1);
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
  void givenAFileThatCannotBeRead_whenRead_thenNothing(ThrowingConsumer<Path> placed)
      throws Throwable {
    // Arrange
    placed.accept(dir.resolve(Lent.FILE));

    // Act
    Lent lent = Lent.read(dir.toString());

    // Assert
    assertThat(lent).isEqualTo(Lent.NOTHING);
  }

  @Test
  void givenAFileReplaced_whenReadAgain_thenTheNewFile() throws IOException {
    // Arrange: the kubelet swaps a Secret's files under the running pods, so a lending moved to
    // another airlock must be read at the next request, with no restart
    Path file = dir.resolve(Lent.FILE);
    Files.writeString(file, lentFile("planning", "workforce-cost"));
    Lent before = Lent.read(dir.toString());
    Files.writeString(file, lentFile("finance", "budget-view"));

    // Act
    Lent after = Lent.read(dir.toString());

    // Assert
    assertThat(before.holderOf(SECRET)).map(Lent.Entry::airlock).contains("workforce-cost");
    assertThat(after.holderOf(SECRET)).map(Lent.Entry::airlock).contains("budget-view");
  }

  static Stream<Arguments> texts() {
    return Stream.of(
        arguments(named("null", null)),
        arguments(named("1 MiB of {", "{".repeat(1 << 20))),
        arguments(named("1 MiB of [, past the parser's depth limit", "[".repeat(1 << 20))),
        arguments(
            named(
                "a lone surrogate",
                "{\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\",\"tools\":[],"
                    + "\"secretSha256\":\"\uD800\"}]}")),
        arguments(named("to null", "{\"to\":null}")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("texts")
  void givenAnyText_whenParsed_thenItNeverThrows(String text) {
    // Arrange: both pods read the file at each request, and a throw there would answer something
    // other than the entry's one 404
    Lent[] parsed = new Lent[1];

    // Act
    Throwable thrown = catchThrowable(() -> parsed[0] = Lent.parse(text));

    // Assert
    assertThat(thrown).isNull();
    assertThat(parsed[0]).isEqualTo(Lent.NOTHING);
  }

  static Stream<Arguments> secretShapes() {
    String base = SECRET.substring(0, 42);
    return Stream.of(
        arguments(named("workforce-cost's secret", SECRET), true),
        arguments(
            named("budget-view's secret", "bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDI"), true),
        arguments(named("42 characters", base), false),
        arguments(named("44 characters", SECRET + "A"), false),
        arguments(named("padding", SECRET + "="), false),
        arguments(named("a + of the standard alphabet", base + "+"), false),
        arguments(named("a / of the standard alphabet", base + "/"), false),
        arguments(named("a space", base + " "), false),
        arguments(named("a line break", base + "\n"), false),
        arguments(named("a letter beyond ASCII", base + "\u00e9"), false),
        arguments(named("empty", ""), false),
        arguments(named("null", null), false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("secretShapes")
  void givenAText_whenCheckedAsASecret_thenOnlyFortyThreeBase64UrlCharactersPass(
      String text, boolean secret) {
    // Arrange: a +, a /, a space, a line break and a letter beyond ASCII each stand in place of the
    // last character, so that the length alone decides none of them

    // Act
    boolean isSecret = Lent.isSecret(text);

    // Assert
    assertThat(isSecret).isEqualTo(secret);
  }

  @Test
  void givenTwoEntriesHoldingOneHash_whenItsSecretIsAsked_thenNeither() {
    // Arrange: parse never gives two such entries, but holderOf answers one holder or none on its
    // own, whatever Lent it is asked of
    Lent lent =
        new Lent(
            List.of(
                new Lent.Entry(
                    "planning", "workforce-cost", List.of("read_records"), SECRET_SHA256),
                new Lent.Entry("finance", "budget-view", List.of("read_records"), SECRET_SHA256)));

    // Act
    Optional<Lent.Entry> holder = lent.holderOf(SECRET);

    // Assert
    assertThat(holder).isEmpty();
  }

  @Test
  void givenASecretsHash_whenComputed_thenTheControllersOwn() {
    // Arrange: the controller writes LendingSecrets.sha256Hex, which is this one, into the file

    // Act
    String hash = Lent.sha256Hex(SECRET);

    // Assert
    assertThat(hash).isEqualTo(SECRET_SHA256);
  }

  static Stream<Arguments> borrowingAirlocks() {
    return Stream.of(
        arguments(named("one lent to", "workforce-cost"), Optional.of("planning")),
        arguments(named("another lent to", "budget-view"), Optional.of("finance")),
        arguments(named("one nothing is lent to", "hr"), Optional.empty()),
        arguments(named("one in another case", "Workforce-Cost"), Optional.empty()),
        arguments(named("null", null), Optional.empty()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("borrowingAirlocks")
  void givenABorrowingAirlock_whenItsEntryIsAsked_thenItsOwnOrNone(
      String airlock, Optional<String> space) {
    // Arrange: what the MCP server reads for a call marked as lent to that airlock
    Lent lent =
        new Lent(
            List.of(
                new Lent.Entry(
                    "planning", "workforce-cost", List.of("read_records"), SECRET_SHA256),
                new Lent.Entry("finance", "budget-view", List.of(), "0".repeat(64))));

    // Act
    Optional<Lent.Entry> entry = lent.lentTo(airlock);

    // Assert
    assertThat(entry.map(Lent.Entry::space)).isEqualTo(space);
  }

  /** The controller's file lending one tool to that airlock under SECRET's hash. */
  private static String lentFile(String space, String airlock) {
    return "{\"to\":[{\"space\":\""
        + space
        + "\",\"airlock\":\""
        + airlock
        + "\",\"tools\":[\"read_records\"],\"secretSha256\":\""
        + SECRET_SHA256
        + "\"}]}";
  }
}
