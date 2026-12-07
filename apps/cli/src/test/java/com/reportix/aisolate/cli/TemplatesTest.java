package com.reportix.aisolate.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class TemplatesTest {

  @TempDir Path parent;

  @Test
  void givenDocumentsPage_whenRead_thenItsProjectFileIsTheHrTemplatesVerbatim() throws Exception {
    // Arrange: the page says it shows the file as create writes it, with the template's airlock
    String template =
        Files.readString(Path.of("src/main/templates/company-hr/aisolate.yaml"))
            .replace("${AIRLOCK}", "hr-contracts");

    // Act
    String page = Files.readString(Path.of("../../docs/documents.md"));

    // Assert
    assertThat(page).contains("```yaml\n" + template + "```\n");
  }

  @Test
  void givenPlanningPrompts_whenTheirExamplesAreRead_thenEachIsAGoldenCaseEveryFigureOfWhichPasses()
      throws Exception {
    // Arrange: both airlocks ground the golden cases, so an example among them passes the grounding
    JsonMapper json = JsonMapper.builder().build();
    List<JsonNode> passing = new ArrayList<>();
    for (String set : List.of("company-planning", "company-planning-budget")) {
      JsonNode golden = json.readTree(Path.of("../../conformance/cases/grounding", set + ".json"));
      for (JsonNode golden1 : golden.path("cases")) {
        List<String> statuses = new ArrayList<>();
        golden1.path("expect").forEach(status -> statuses.add(status.asString()));
        if (Set.of("sourced", "computed").containsAll(statuses)) {
          passing.add(golden1.path("answer"));
        }
      }
    }

    for (String prompt :
        List.of(
            "src/main/templates/company-planning/aisolate.yaml",
            "src/main/templates-python/company-planning/aisolate.yaml")) {
      // Act: an example is a line of the prompt holding one whole answer, a full stop after it
      List<JsonNode> examples =
          Files.readAllLines(Path.of(prompt)).stream()
              .map(String::strip)
              .filter(line -> line.startsWith("{\"text\""))
              .map(line ->
                  json.readTree(line.endsWith(".") ? line.substring(0, line.length() - 1) : line))
              .toList();

      // Assert
      assertThat(examples).as(prompt).hasSize(2);
      assertThat(passing).as(prompt).containsAll(examples);
    }
  }

  @Test
  void givenEntryClimbingOutOfTheTarget_whenExtract_thenRefusedAndNothingWrittenOutside()
      throws Exception {
    // Arrange
    InputStream templates = zip(Map.of("hr/../x", "escaped"));
    Path target = parent.resolve("hr-lab");

    // Act
    Throwable thrown =
        catchThrowable(() ->
            Templates.extract(templates, "hr", Map.of("SPACE", "hr-lab", "AIRLOCK", "hr"), target));

    // Assert
    assertThat(thrown).isInstanceOf(IOException.class).hasMessage("bad entry hr/../x");
    assertThat(parent.resolve("x")).doesNotExist();
  }

  @Test
  void givenListedAndUnlistedExtensions_whenExtract_thenOnlyListedOnesGetTheSpaceAndAirlock()
      throws Exception {
    // Arrange
    String text = "space: ${SPACE}\nairlock: ${AIRLOCK}\n";
    InputStream templates = zip(Map.of("hr/aisolate.yaml", text, "hr/notes.cfg", text));
    Path target = parent.resolve("hr-lab");

    // Act
    Templates.extract(templates, "hr", Map.of("SPACE", "hr-lab", "AIRLOCK", "payroll"), target);

    // Assert
    assertThat(target.resolve("aisolate.yaml")).hasContent("space: hr-lab\nairlock: payroll");
    assertThat(target.resolve("notes.cfg")).hasContent(text.strip());
  }

  private static InputStream zip(Map<String, String> entries) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      for (Map.Entry<String, String> entry : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
      }
    }
    return new ByteArrayInputStream(bytes.toByteArray());
  }
}
