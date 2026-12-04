package com.reportix.aisolate.backend.domain.builder;

import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * A version opened for building as a builder reads it: what a version built from it starts as and
 * may choose among. A builder is shown no model's URL, provider or credential and no data source
 * but by id, so none of them is a field here.
 *
 * @param llm the model the opened version answers with, by id, when it is one of {@code models};
 *     empty when the version defines it for itself, so that the editor starts with no model picked
 *     rather than on another model of the same id
 * @param tools the tools it lists, in its order; a tool its code publishes and it does not list is
 *     not offered
 * @param models the models a built version may pick: the airlock's, its space's and AIsolate's,
 *     nearest first, each id once, without the ids the opened version defines for itself ({@link
 *     BuildRules#modelsOffered})
 * @param maxPromptChars the longest prompt a builder may write
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OpenedVersionDTO(
    String airlockId,
    String airlockName,
    String version,
    String description,
    String llm,
    String prompt,
    List<Tool> tools,
    List<Model> models,
    int maxPromptChars) {

  /**
   * One tool its code publishes and it lists.
   *
   * @param dataSource the id of the data source the tool's plugin reads; null when it names none
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Tool(String name, String description, String dataSource) {}

  /**
   * A model a built version may answer with: its id, which the version names, and the model's name.
   */
  public record Model(String id, String model) {}
}
