package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.ConflictException;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** What the building steps allow, as rules over stored rows: no database, no caller. */
public final class BuildRules {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * What keeps a version from being opened for building; empty when nothing does. The one place
   * that says it: a kind of version that cannot be opened adds its line here.
   */
  public static List<String> openProblems(Row row) {
    List<String> problems = new ArrayList<>();
    if (row.built() != null) {
      // It has no code of its own either, but being built is what keeps it closed: a builder
      // builds from the version it follows.
      problems.add("opened: a built version cannot be opened for building");
    } else if (row.jar() == null) {
      problems.add("opened: a version without code cannot be opened for building");
    }
    return List.copyOf(problems);
  }

  /**
   * What keeps a built version's choice from fitting the version it follows; empty when it fits.
   * The tools are those the opened version lists, not all its code publishes: what its developer
   * left out is not offered. The model is one every version of the airlock sees, never one the
   * opened version defines for itself, which no other version's document would resolve.
   *
   * @param opened the version it follows, as stored now
   * @param modelIds the ids of the models the airlock sees: its own, its space's and AIsolate's
   * @param llm the model chosen, by id; none chosen is the form's to refuse, not a problem here
   * @param tools the tools chosen; a blank one is the form's to refuse
   */
  public static List<String> fitProblems(
      Row opened, List<String> modelIds, String llm, List<String> tools) {
    List<String> offered = VersionFormDTO.from(opened, JSON).tools();
    List<String> problems = new ArrayList<>();
    tools.stream()
        .filter(tool -> tool != null && !tool.isBlank() && !offered.contains(tool))
        .distinct()
        .forEach(tool ->
            problems.add("tools: " + tool + " is not a tool " + opened.version() + " offers"));
    if (!llm.isEmpty() && !modelIds.contains(llm)) {
      problems.add("llm: no model named " + llm + " in this airlock, its space or AIsolate");
    }
    return List.copyOf(problems);
  }

  /**
   * Refuses a step taken from a state it does not start from.
   *
   * @param verb what the step would have done to the version, as the refusal says it: {@code saved}
   * @param from the states the step starts from
   * @throws ConflictException 409 {@code state: a stopped version cannot be saved}
   */
  public static void requireState(Built built, String verb, Built.State... from) {
    if (!List.of(from).contains(built.state())) {
      String state = built.state().stored();
      throw new ConflictException(
          "state",
          ("aeiou".indexOf(state.charAt(0)) >= 0 ? "an " : "a ")
              + state
              + " version cannot be "
              + verb);
    }
  }

  /**
   * Refuses a step that starts one more draft for a builder who already runs as many in the space
   * as a builder may.
   *
   * @param running the drafts the builder runs in the space, those awaiting approval included
   * @param most {@code platform.builder.maxDrafts}
   * @throws ConflictException 409, naming the limit
   */
  public static void requireRoomForADraft(int running, int most) {
    if (running >= most) {
      String drafts = running + (running == 1 ? " draft" : " drafts");
      throw new ConflictException(
          "state",
          "you run "
              + drafts
              + " in this space, "
              // More than the most: the limit was lowered since they were built.
              + (running == most ? "the most" : "more than the " + most)
              + " a builder may (platform.builder.maxDrafts)");
    }
  }

  private BuildRules() {}
}
