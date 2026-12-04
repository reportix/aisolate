package com.reportix.aisolate.backend.domain.deploy;

import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * What one deploy did: the airlock it deployed into, the version as saved with its endpoint, the
 * code as stored, the warnings the deploy went ahead with, and the notices: where the requests of
 * each Bedrock model the version sees are processed, one line per model, by id, then one line when
 * the version lists memory handlers and its airlock keeps no conversations. Nested records do not
 * inherit the naming, so each carries its own.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record DeployResultDTO(
    AirlockOutcome airlock,
    VersionOutcome version,
    Jar jar,
    List<String> warnings,
    List<String> notices,
    Cluster cluster) {

  public DeployResultDTO {
    warnings = warnings == null ? List.of() : List.copyOf(warnings);
    notices = notices == null ? List.of() : List.copyOf(notices);
  }

  /**
   * Whether the space reached the cluster, and why not; the cluster part of a deploy is null when
   * no cluster is configured (the laptop).
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Cluster(boolean applied, String problem) {
    public static Cluster ok() {
      return new Cluster(true, null);
    }

    public static Cluster failed(String problem) {
      return new Cluster(false, problem);
    }
  }

  public DeployResultDTO withCluster(Cluster cluster) {
    return new DeployResultDTO(airlock, version, jar, warnings, notices, cluster);
  }

  /**
   * @param created made by this deploy from the file's Airlock
   * @param updated saved by this deploy from the file's Airlock; neither: as it was
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record AirlockOutcome(String id, String name, boolean created, boolean updated) {}

  /**
   * @param created made by this deploy, else saved in place
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record VersionOutcome(
      String version, String description, int revision, String endpoint, boolean created) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Jar(String digest, List<String> tools, List<String> handlers) {}
}
