package com.reportix.aisolate.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * One airlock as discovery lists it, the projection the discovery pods mount for every space
 * ({@code aisolate-discovery}): no prompt, model name or URL, data source or Secret name; a
 * gateway's models by their catalogue ids alone, which a caller names in its requests. Its roles
 * are names the identity provider defines, not people, so they travel as they are; the only people
 * it names are a draft's testers, by e-mail. No version's pod mounts it.
 *
 * @param space the id of its space
 * @param description its description, {@code ""} without one
 * @param conversations whether it keeps conversations; a file written before the key existed reads
 *     false
 * @param roles its space's roles and its own, each once
 * @param callers its callers by {@code azp}, {@code *} for any
 * @param clients its machine clients by {@code azp}, exact; none when absent
 * @param toolCallers the clients that may call its versions' tools through the door, by {@code
 *     azp}, exact; none when absent, and then left out, so an airlock without a door is projected
 *     as before doors, and a projection an earlier controller wrote reads as none
 * @param versions in version order, a connector left out; none before its first deploy
 */
public record DiscoveredAirlock(
    String id,
    String space,
    String name,
    String description,
    boolean conversations,
    List<String> roles,
    List<String> callers,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> clients,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> toolCallers,
    List<Version> versions) {

  /**
   * @param version its label within the airlock, the chat path's last segment
   * @param tools the tools its model may call, as the version names them: one another airlock lends
   *     it as {@code <airlock>/<tool>}
   * @param testers a draft's testers, none for a draft nobody can ask; null for a version that is
   *     no draft, and then left out, so such a version is listed as it was
   * @param models a gateway's models, in its order; null for a chat version, and then left out, so
   *     such a version is listed as it was
   */
  public record Version(
      String version,
      String description,
      List<String> tools,
      // NON_NULL, not the NON_EMPTY of clients: a draft without testers must not read back as a
      // version that is no draft.
      @JsonInclude(JsonInclude.Include.NON_NULL) List<String> testers,
      @JsonInclude(JsonInclude.Include.NON_NULL) List<String> models) {}

  public DiscoveredAirlock {
    clients = clients == null ? List.of() : List.copyOf(clients);
    toolCallers = toolCallers == null ? List.of() : List.copyOf(toolCallers);
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * Every airlock of a release, with the versions a client may use: discovery lists endpoints, and
   * a connector has none, so it is left out, and so is an airlock whose every version is one, which
   * listed with none would read as one before its first deploy. An airlock with no version at all
   * is listed with none.
   */
  public static List<DiscoveredAirlock> of(Configuration release) {
    return release.airlocks().values().stream()
        .filter(airlock -> {
          List<AirlockVersionDocument> versions = release.versionsOf(airlock.name());
          return versions.isEmpty()
              || versions.stream().anyMatch(version -> !version.isConnector());
        })
        .map(airlock -> {
          AirlockDocument.Access access = release.accessOf(airlock.name());
          return new DiscoveredAirlock(
              airlock.name(),
              release.spaceOf(airlock.name()).name(),
              airlock.displayName(),
              Objects.requireNonNullElse(airlock.spec().description(), ""),
              airlock.keepsConversations(),
              access.roles(),
              access.callers(),
              access.clients(),
              access.toolCallers(),
              release.versionsOf(airlock.name()).stream()
                  .filter(v -> !v.isConnector())
                  .sorted(
                      Comparator.comparing(
                          v -> v.spec().version(), AirlockVersionDocument.VERSION_ORDER))
                  .map(v ->
                      new Version(
                          v.spec().version(),
                          Objects.requireNonNullElse(v.spec().description(), ""),
                          v.tools(),
                          v.spec().draftTesters(),
                          v.isGateway() ? v.spec().gateway().models() : null))
                  .toList());
        })
        .toList();
  }

  public static String toJson(List<DiscoveredAirlock> airlocks) {
    return JSON.writeValueAsString(airlocks);
  }

  public static List<DiscoveredAirlock> fromJson(String json) {
    return JSON.readValue(json, new TypeReference<List<DiscoveredAirlock>>() {});
  }
}
