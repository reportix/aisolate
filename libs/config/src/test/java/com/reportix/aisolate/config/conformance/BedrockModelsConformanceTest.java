package com.reportix.aisolate.config.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.config.BedrockModels;
import com.reportix.aisolate.config.BedrockModels.CrossRegion;
import com.reportix.aisolate.config.BedrockModels.Residency;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/llm/bedrock.json}: the Region a Bedrock URL names, where a model id's
 * requests are processed, and which ids the cross-Region setting admits; shared with the Python
 * runtime, which reads the Region.
 */
class BedrockModelsConformanceTest {

  private static final JsonNode FILE = read();

  static Stream<Arguments> regions() {
    return list("regions", c -> c.path("url").asString());
  }

  static Stream<Arguments> residency() {
    // Quoted: the empty id would otherwise be a blank name, which JUnit refuses.
    return list("residency", c -> '"' + c.path("model").asString() + '"');
  }

  static Stream<Arguments> crossRegion() {
    return list(
        "cross_region", c -> c.path("setting").asString() + " " + c.path("model").asString());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("regions")
  void givenAUrl_whenItsRegionIsRead_thenTheCasesRegion(JsonNode c) {
    // Arrange
    String url = c.path("url").asString();

    // Act
    String region = BedrockModels.region(url);

    // Assert
    assertThat(region).isEqualTo(text(c.path("region")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("residency")
  void givenAModelId_whenPlaced_thenTheCasesKindGeographyAndNotice(JsonNode c) {
    // Arrange
    String model = c.path("model").asString();
    String region = BedrockModels.region(c.path("url").asString());

    // Act
    Residency residency = Residency.of(model);

    // Assert
    assertThat(residency.kind().name().toLowerCase(Locale.ROOT))
        .isEqualTo(c.path("kind").asString());
    assertThat(residency.geography()).isEqualTo(text(c.path("geography")));
    assertThat(residency.notice(model, region)).isEqualTo(c.path("notice").asString());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("crossRegion")
  void givenASettingAndAModelId_whenAdmitted_thenTheCasesProblemOrNone(JsonNode c) {
    // Arrange
    CrossRegion setting = CrossRegion.of(c.path("setting").asString());
    String model = c.path("model").asString();

    // Act
    String problem = setting.problem(model);

    // Assert
    assertThat(setting.value()).isEqualTo(c.path("setting").asString());
    assertThat(problem).isEqualTo(text(c.path("problem")));
    assertThat(setting.admits(Residency.of(model).kind())).isEqualTo(problem == null);
  }

  private static Stream<Arguments> list(String name, Function<JsonNode, String> caseName) {
    return StreamSupport.stream(FILE.path(name).spliterator(), false)
        .map(c -> arguments(named(caseName.apply(c), c)));
  }

  private static String text(JsonNode node) {
    return node.isNull() ? null : node.asString();
  }

  private static JsonNode read() {
    String dir = System.getProperty("aisolate.conformance.dir");
    if (dir == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JsonMapper.shared().readTree(Path.of(dir, "llm", "bedrock.json").toFile());
  }
}
