package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.reportix.aisolate.airlock.domain.airlock.DocumentsAirlockCatalog;
import com.reportix.aisolate.airlock.support.Documents;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.DiscoveredAirlock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiscoveringAirlockCatalogTest {

  private static final Path OTHERS = Path.of("src/test/resources/documents-security");

  /** An airlock of hr-acme whose tools agents reaches through the door, with its one version. */
  private static final String TOOLS_DESK =
      """
      ---
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: tools-desk}
      spec:
        space: hr-acme
        displayName: Tools desk
        access: {roles: [employee], callers: [acme-chat], toolCallers: [agents]}
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: tools-desk-v1}
      spec:
        airlock: tools-desk
        version: v1
        llm: qwen
        prompt: You answer through the door.
      """;

  /**
   * The fixture's two airlocks, which name no tool caller, as the controller projected them before
   * tool callers existed: the bytes the discovery ConfigMap of a running install holds. That
   * release already wrote whether each keeps conversations.
   */
  private static final String BEFORE_TOOL_CALLERS =
      "[{\"id\":\"hr-assistant\",\"space\":\"hr-acme\",\"name\":\"Acme HR assistant\","
          + "\"description\":\"Answers people, pay and HR document questions.\","
          + "\"conversations\":false,\"roles\":[\"ceo\",\"employee\"],\"callers\":[\"*\"],"
          + "\"versions\":[{\"version\":\"v1\",\"description\":\"First version of the HR"
          + " assistant.\",\"tools\":[\"read_records\",\"aggregate_records\"]}]},"
          + "{\"id\":\"founders-finance\",\"space\":\"hr-acme\",\"name\":\"Founders finance\","
          + "\"description\":\"\",\"conversations\":false,\"roles\":[\"ceo\"],\"callers\":[\"*\"],"
          + "\"versions\":[{\"version\":\"v1\",\"description\":\"\","
          + "\"tools\":[\"aggregate_records\"]}]}]";

  @TempDir Path mount;

  @Test
  void givenKubeletSwapsTheMount_whenListed_thenTheNewDocumentsWithoutARestart()
      throws IOException {
    // Arrange: the kubelet's layout, every file a link through ..data to a timestamped directory
    swapTo(Documents.DIR, "..2026_10_01_1");
    DocumentsAirlockCatalog served =
        new DocumentsAirlockCatalog(ConfigurationLoader.load(Documents.DIR), "hr-assistant", "v1");
    DiscoveringAirlockCatalog catalog = new DiscoveringAirlockCatalog(served, mount);
    List<String> before = ids(catalog.listAirlocks());

    // Act
    swapTo(OTHERS, "..2026_10_01_2");
    List<String> after = ids(catalog.listAirlocks());

    // Assert: discovery follows the mount; chat still answers from the pod's own documents
    assertThat(before).containsExactly("hr-assistant", "founders-finance");
    assertThat(after).containsExactly("acme-hr", "strict-app", "short-app", "closed-app");
    assertThat(catalog.findAirlock("hr-assistant", "v1")).isPresent();
  }

  @Test
  void givenAnAirlockWithToolCallers_whenProjectedIntoTheMount_thenTheDiscoveryPodReadsThem()
      throws IOException {
    // Arrange: tools-desk beside the fixture's two airlocks, which name none
    Configuration release = Documents.parseWith(TOOLS_DESK);

    // Act
    String projected = DiscoveredAirlock.toJson(DiscoveredAirlock.of(release));
    swapTo(projected, "..2026_12_04_1");
    List<DiscoveredAirlock> listed = catalog().listAirlocks();

    // Assert: the tool callers travel to the pod that lists the door, the others' bytes as before
    assertThat(listed)
        .extracting(DiscoveredAirlock::id, DiscoveredAirlock::toolCallers)
        .containsExactly(
            tuple("hr-assistant", List.of()),
            tuple("founders-finance", List.of()),
            tuple("tools-desk", List.of("agents")));
    assertThat(projected)
        .startsWith(BEFORE_TOOL_CALLERS.substring(0, BEFORE_TOOL_CALLERS.length() - 1) + ",")
        .contains("\"callers\":[\"acme-chat\"],\"toolCallers\":[\"agents\"],\"versions\":");
  }

  @Test
  void givenAirlocksWithoutToolCallers_whenProjected_thenTheBytesOfBeforeThem() {
    // Arrange: the fixture, where no airlock names a tool caller
    Configuration release = ConfigurationLoader.load(Documents.DIR);

    // Act
    String projected = DiscoveredAirlock.toJson(DiscoveredAirlock.of(release));

    // Assert: the ConfigMap is rendered as before, so no running install sees it change
    assertThat(projected).isEqualTo(BEFORE_TOOL_CALLERS);
  }

  @Test
  void givenAMountWrittenBeforeToolCallers_whenListed_thenNoneAndTheSameBytesWrittenAgain()
      throws IOException {
    // Arrange: a ConfigMap an earlier controller wrote, still mounted when this pod starts
    swapTo(BEFORE_TOOL_CALLERS, "..2026_12_04_1");

    // Act
    List<DiscoveredAirlock> listed = catalog().listAirlocks();

    // Assert: read as no tool callers, never as a list admission could not consult
    assertThat(listed)
        .extracting(DiscoveredAirlock::toolCallers)
        .containsExactly(List.of(), List.of());
    assertThat(DiscoveredAirlock.toJson(listed)).isEqualTo(BEFORE_TOOL_CALLERS);
  }

  /** A pod's catalog over the mount: discovery lists the mount, whatever the pod serves. */
  private DiscoveringAirlockCatalog catalog() {
    return new DiscoveringAirlockCatalog(
        new DocumentsAirlockCatalog(ConfigurationLoader.load(Documents.DIR), null, null), mount);
  }

  /** The controller's projection of {@code documents}, as one space's file in the mount. */
  private void swapTo(Path documents, String timestamped) throws IOException {
    swapTo(
        DiscoveredAirlock.toJson(DiscoveredAirlock.of(ConfigurationLoader.load(documents))),
        timestamped);
  }

  /** {@code json} as one space's file in the mount, swapped in as the kubelet swaps it. */
  private void swapTo(String json, String timestamped) throws IOException {
    Path target = Files.createDirectory(mount.resolve(timestamped));
    Path file = Path.of("space.json");
    Files.writeString(target.resolve(file), json);
    Path link = mount.resolve(file);
    if (!Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      Files.createSymbolicLink(link, Path.of("..data").resolve(file));
    }
    Path data = mount.resolve("..data");
    Files.deleteIfExists(data);
    Files.createSymbolicLink(data, Path.of(timestamped));
  }

  private static List<String> ids(List<DiscoveredAirlock> airlocks) {
    return airlocks.stream().map(DiscoveredAirlock::id).toList();
  }
}
