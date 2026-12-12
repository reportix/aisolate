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
 * @param tools the tools it lists, in its order, the borrowed ones included; a tool its code
 *     publishes and it does not list is not offered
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
   * One tool it lists: one its code publishes, or one another airlock lends it, which a built
   * version takes as any tool. Whether a borrowed tool is lent now is said in the positive alone,
   * and for a connector's tool alone, by the mark of an outside tool server, never that one is not:
   * a builder chooses among what the version lists, and the controller leaves out of a built
   * version what is not lent.
   *
   * @param name as the version lists it; {@code <airlock>/<tool>} for a borrowed one
   * @param description what the code says of it; empty for a borrowed tool, whose lending airlock's
   *     code is not read
   * @param dataSource the id of the data source the tool's plugin reads; null when it names none,
   *     and for a borrowed tool
   * @param lender the lending airlock of a borrowed tool, as its name gives it; null for a tool of
   *     the version's own
   * @param outside its lending airlock lends it to the version's airlock now from a connector: an
   *     outside tool server's tool, worked out from the lending side's rows alone ({@code
   *     LendingState#connectorsLendingTo}); false otherwise, a tool that is not lent and a tool of
   *     the version's own included
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Tool(
      String name, String description, String dataSource, String lender, boolean outside) {}

  /**
   * A model a built version may answer with: its id, which the version names, and the model's name.
   */
  public record Model(String id, String model) {}
}
