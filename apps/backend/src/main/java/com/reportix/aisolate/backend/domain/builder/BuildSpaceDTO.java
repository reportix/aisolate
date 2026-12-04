package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.space.Space;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * A space as the building pages show it: what it is called and what the caller is in it, and
 * nothing else it holds. A builder is shown no developer, role, model or data source of a space, so
 * none of them is a field here.
 *
 * @param callerRole {@code admin}, {@code developer} or {@code builder}; one the space lists as
 *     both developer and builder is its developer
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record BuildSpaceDTO(String id, String name, String description, String callerRole) {

  public static BuildSpaceDTO of(Space space, String callerRole) {
    return new BuildSpaceDTO(space.id(), space.name(), space.description(), callerRole);
  }
}
