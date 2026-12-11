package com.reportix.aisolate.controller.crd;

import static org.assertj.core.api.Assertions.assertThat;

import io.fabric8.kubernetes.api.model.apiextensions.v1.CustomResourceDefinition;
import io.fabric8.kubernetes.api.model.apiextensions.v1.JSONSchemaProps;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class CrdGenerationTest {

  /** Per file: text present, text absent, and the spec's fields exactly. */
  static Stream<Arguments> schemas() {
    List<String> llms =
        List.of("llms", "llms.id", "llms.provider", "llms.url", "llms.model", "llms.secretRef");
    List<String> dataSources =
        List.of("dataSources", "dataSources.id", "dataSources.url", "dataSources.secretRef");
    return Stream.of(
        Arguments.of(
            "globals.yaml",
            List.of("kind: \"Global\"", "self.metadata.name == 'aisolate'"),
            List.of("password"),
            concat(llms, dataSources)),
        Arguments.of(
            "spaces.yaml",
            List.of("kind: \"Space\"", "self.metadata.name.matches('^[a-z][a-z0-9-]{1,40}$')"),
            // a space may list no role
            List.of("access.users", "size(self.spec.access.callers) > 0"),
            concat(
                List.of("displayName", "description", "access", "access.roles"),
                llms,
                dataSources)),
        Arguments.of(
            "airlocks.yaml",
            List.of(
                "kind: \"Airlock\"",
                "plural: \"airlocks\"",
                "self.metadata.name.matches('^[a-z][a-z0-9-]{1,40}$')",
                "size(self.spec.space) > 0",
                "has(self.spec.access) && size(self.spec.access.callers) > 0",
                "self.spec.conversations.retentionDays >= 1",
                "message: \"spec.conversations.retentionDays must be at least 1\"",
                "!has(self.spec.lending) || !has(self.spec.lending.to) ||"
                    + " size(self.spec.lending.to) == 0 || (has(self.spec.lending.version) &&"
                    + " size(self.spec.lending.version) > 0)",
                "message: \"spec.lending.version is required\"",
                "jsonPath: \".spec.space\""),
            // its roles may be none: the space's roles may ask it; what runs is its versions'; a
            // credential never sits in a resource, a tool server's secret included; no rule walks
            // the tool servers, whose checks stay the loader's
            List.of(
                "access.users",
                "size(self.spec.llm) > 0",
                "size(self.spec.prompt) > 0",
                "jsonPath: \".status.readyReplicas\"",
                "password",
                "clientSecret",
                "self.spec.toolServers"),
            concat(
                List.of(
                    "space",
                    "displayName",
                    "description",
                    "access",
                    "access.roles",
                    "access.callers",
                    "access.clients",
                    "access.toolCallers",
                    "conversations",
                    "conversations.keep",
                    "conversations.retentionDays",
                    "lending",
                    "lending.version",
                    "lending.to",
                    "lending.to.space",
                    "lending.to.airlock",
                    "lending.to.tools",
                    "toolServers",
                    "toolServers.id",
                    "toolServers.url",
                    "toolServers.audience",
                    "toolServers.clientId",
                    "toolServers.secretRef"),
                llms,
                dataSources)),
        Arguments.of(
            "airlockversions.yaml",
            List.of(
                "kind: \"AirlockVersion\"",
                "plural: \"airlockversions\"",
                "self.metadata.name == self.spec.airlock + '-' + self.spec.version",
                "self.spec.version.matches('^[a-z0-9]([a-z0-9-]{0,29}[a-z0-9])?$')",
                "has(self.spec.gateway) || has(self.spec.connector) || (has(self.spec.llm) &&"
                    + " size(self.spec.llm) > 0)",
                "message: \"spec.llm is required\"",
                "has(self.spec.gateway) || has(self.spec.connector) || (has(self.spec.prompt) &&"
                    + " size(self.spec.prompt) > 0)",
                "message: \"spec.prompt is required\"",
                "!has(self.spec.gateway) || (has(self.spec.gateway.models) &&"
                    + " size(self.spec.gateway.models) > 0)",
                "!has(self.spec.gateway) || (!has(self.spec.llm) && !has(self.spec.prompt) &&"
                    + " !has(self.spec.jar) && !has(self.spec.draft))",
                "!has(self.spec.draft) || has(self.spec.draft.testers)",
                "!has(self.spec.connector) || (has(self.spec.connector.toolServer) &&"
                    + " size(self.spec.connector.toolServer) > 0)",
                "message: \"spec.connector.toolServer is required\"",
                "!has(self.spec.connector) || (!has(self.spec.llm) && !has(self.spec.prompt) &&"
                    + " !has(self.spec.jar) && !has(self.spec.draft) && !has(self.spec.gateway))",
                "message: \"a connector names no llm, prompt, code, draft or gateway\"",
                "!has(self.spec.connector) || (has(self.spec.tools) && size(self.spec.tools) >"
                    + " 0)",
                "message: \"spec.tools: a connector lists at least one tool\"",
                "jsonPath: \".spec.airlock\"",
                "jsonPath: \".spec.version\"",
                "jsonPath: \".status.readyReplicas\""),
            // who may ask is the airlock's, as are the data sources: a version holds no credential
            List.of("access", "dataSources", "password"),
            concat(
                List.of(
                    "airlock",
                    "version",
                    "description",
                    "preLLM",
                    "preLLM.contextPreparator",
                    "preLLM.contextPreparator.handlers",
                    "preLLM.conversationMemory",
                    "preLLM.conversationMemory.handlers",
                    "llm",
                    "prompt",
                    "tools",
                    "postLLM",
                    "postLLM.answerVerifier",
                    "postLLM.answerVerifier.handlers",
                    "jar",
                    "jar.digest",
                    "jar.tools",
                    "jar.language",
                    "draft",
                    "draft.testers",
                    "gateway",
                    "gateway.models",
                    "gateway.onBehalfOf",
                    "connector",
                    "connector.toolServer"),
                llms)));
  }

  @SafeVarargs
  private static List<String> concat(List<String>... lists) {
    return Stream.of(lists).flatMap(List::stream).toList();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("schemas")
  void givenResourceClasses_whenGenerated_thenEachSchemaHoldsItsFieldsRulesAndStatus(
      String file,
      List<String> present,
      List<String> absent,
      List<String> fields,
      @TempDir Path dir)
      throws IOException {
    // Arrange
    Path generated = dir.resolve(file);

    // Act
    CrdGeneration.generate(dir);

    // Assert: what the API server refuses at admission, and the status tools read
    String crd = Files.readString(generated);
    String text = unfolded(crd);
    assertThat(text)
        .contains("group: \"aisolate.dev\"")
        .contains("name: \"v1\"")
        .contains("status: {}")
        .contains("jsonPath: \".status.phase\"")
        .contains("lastTransitionTime:")
        .contains(present);
    assertThat(absent).allSatisfy(absentText -> assertThat(text).doesNotContain(absentText));
    // Exactly: a stray field, an old one or a new one, fails here
    assertThat(listSpecFields(crd)).containsExactlyInAnyOrderElementsOf(fields);
  }

  @Test
  void givenCommittedCrds_whenGenerated_thenIdentical(@TempDir Path dir) throws IOException {
    // Arrange: the repository's crds/, which the chart's pin script copies
    Path committed = Path.of("../../crds");

    // Act
    CrdGeneration.generate(dir);

    // Assert: a resource class changed without syncCrds fails here
    assertThat(fileNames(committed))
        .as("crds/: run ./gradlew :apps:controller:syncCrds")
        .isEqualTo(fileNames(dir));
    for (String name : fileNames(dir)) {
      assertThat(committed.resolve(name))
          .as("crds/%s: run ./gradlew :apps:controller:syncCrds", name)
          .hasSameTextualContentAs(dir.resolve(name));
    }
  }

  /**
   * The YAML with the folding of a long quoted string undone, so a rule is found as written: the
   * writer ends a line with a backslash and escapes the space that starts the next.
   */
  private static String unfolded(String yaml) {
    return yaml.replaceAll("\\\\\n\\s*", "").replace("\\ ", " ");
  }

  /** Every property of the spec schema by its dotted path, a list's item fields under its name. */
  private static Set<String> listSpecFields(String crd) {
    JSONSchemaProps spec =
        Serialization.unmarshal(crd, CustomResourceDefinition.class)
            .getSpec()
            .getVersions()
            .getFirst()
            .getSchema()
            .getOpenAPIV3Schema()
            .getProperties()
            .get("spec");
    Set<String> fields = new TreeSet<>();
    collectFields(spec, "", fields);
    return fields;
  }

  private static void collectFields(JSONSchemaProps schema, String prefix, Set<String> fields) {
    JSONSchemaProps object = schema.getItems() == null ? schema : schema.getItems().getSchema();
    if (object.getProperties() == null) {
      return;
    }
    object
        .getProperties()
        .forEach((name, child) -> {
          fields.add(prefix + name);
          collectFields(child, prefix + name + ".", fields);
        });
  }

  private static List<String> fileNames(Path dir) throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      return files.map(f -> f.getFileName().toString()).sorted().toList();
    }
  }
}
