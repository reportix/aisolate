package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.ConflictException;
import com.reportix.aisolate.backend.domain.airlock.LlmFormDTO;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
   * The models a version built from {@code opened} may choose: those every version of its airlock
   * sees (the airlock's, its space's and AIsolate's), each id once and as the nearest level defines
   * it, which is the one a version naming that id answers with; without the ids {@code opened}
   * defines for itself. A built version's document carries those models of its own for the
   * handlers, and under one of their ids its pods would answer with that model, whatever its
   * airlock, its space or AIsolate define under the same id. So a built version's model is always
   * one the admin and the developers keep in the catalogue.
   *
   * <p>The one derivation of it: what a builder is offered, what a build and a save are checked
   * against and what a deploy re-checks against are this list.
   */
  public static List<OpenedVersionDTO.Model> modelsOffered(
      Row opened, GlobalDocument global, Space space, Airlock airlock) {
    List<String> itsOwn = ownModelIds(opened);
    Map<String, List<Llm>> levels = AirlockService.airlockLlmLevels(global, space, airlock);
    return levels.values().stream()
        .flatMap(List::stream)
        .map(Llm::id)
        .distinct()
        .filter(id -> !itsOwn.contains(id))
        .map(id -> AirlockVersion.MainLlm.of(id, levels))
        .map(llm -> new OpenedVersionDTO.Model(llm.id(), llm.model()))
        .toList();
  }

  /** The ids of the models a version defines for itself. */
  private static List<String> ownModelIds(Row version) {
    return VersionFormDTO.from(version, JSON).llms().stream().map(LlmFormDTO::id).toList();
  }

  /**
   * {@link #fitProblems(Row, List, String, List)} against {@link #modelsOffered}: the check of a
   * build, of a save and of the re-check after the opened version was saved.
   */
  public static List<String> fitProblems(
      Row opened,
      GlobalDocument global,
      Space space,
      Airlock airlock,
      String llm,
      List<String> tools) {
    List<String> modelIds =
        modelsOffered(opened, global, space, airlock).stream()
            .map(OpenedVersionDTO.Model::id)
            .toList();
    return fitProblems(opened, modelIds, llm, tools);
  }

  /**
   * What keeps a built version's choice from fitting the version it follows; empty when it fits.
   * The tools are those the opened version lists, not all its code publishes: what its developer
   * left out is not offered. The model is one of {@link #modelsOffered}, never under an id the
   * opened version defines for itself, which says so in its own words.
   *
   * @param opened the version it follows, as stored now
   * @param modelIds the ids of {@link #modelsOffered}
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
    if (ownModelIds(opened).contains(llm)) {
      problems.add("llm: " + llm + " is " + opened.version() + "'s own model");
    } else if (!llm.isEmpty() && !modelIds.contains(llm)) {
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
