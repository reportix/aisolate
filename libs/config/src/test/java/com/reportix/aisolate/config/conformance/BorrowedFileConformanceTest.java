package com.reportix.aisolate.config.conformance;

import static java.util.stream.Collectors.toMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.config.Borrowed;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/lending/borrowed-file.json}: the lendings a chat version's airlock pod
 * reads from its borrowed file, or none; shared with the Python reader.
 */
class BorrowedFileConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode FILE = read();

  @TempDir Path dir;

  /** An entry as the case expects it: everything but the secret, which is compared apart. */
  private record Lending(
      String space, String airlock, String version, String kind, String url, List<String> tools) {}

  static Stream<Arguments> cases() {
    return StreamSupport.stream(FILE.path("cases").spliterator(), false)
        .map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenABorrowedFile_whenRead_thenItsLendingsWhenItIsTheControllersElseNone(JsonNode c)
      throws IOException {
    // Arrange: the case's text in the file's place, else the controller's; null is no file
    JsonNode text = c.has("file") ? c.path("file") : FILE.path("file");
    if (!text.isNull()) {
      Files.writeString(dir.resolve(Borrowed.FILE), text.asString());
    }

    // Act
    Borrowed borrowed = Borrowed.read(dir.toString());

    // Assert
    List<Lending> read =
        borrowed.lendings().stream()
            .map(
                e -> new Lending(e.space(), e.airlock(), e.version(), e.kind(), e.url(), e.tools()))
            .toList();
    List<Lending> expected =
        c.path("expect")
            .path("lendings")
            .valueStream()
            .map(e ->
                new Lending(
                    e.path("space").asString(),
                    e.path("airlock").asString(),
                    e.path("version").asString(),
                    e.path("kind").asString(),
                    e.path("url").asString(),
                    strings(e.path("tools"))))
            .toList();
    assertThat(read).isEqualTo(expected);
    Map<String, String> secrets =
        borrowed.lendings().stream()
            .collect(toMap(Borrowed.Entry::airlock, Borrowed.Entry::secret));
    Map<String, String> expectedSecrets =
        c.path("expect").path("secrets").properties().stream()
            .collect(toMap(Map.Entry::getKey, secret -> secret.getValue().asString()));
    assertThat(secrets).isEqualTo(expectedSecrets);
  }

  private static List<String> strings(JsonNode array) {
    return array.valueStream().map(JsonNode::asString).toList();
  }

  private static JsonNode read() {
    String dir = System.getProperty("aisolate.conformance.dir");
    if (dir == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(dir, "lending", "borrowed-file.json").toFile());
  }
}
