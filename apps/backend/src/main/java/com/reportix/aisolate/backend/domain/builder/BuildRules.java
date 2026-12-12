package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.ConflictException;
import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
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

  /** The most characters a note holds, counted as the prompt's limit counts them. */
  static final int MOST_NOTE_CHARS = 2000;

  /**
   * What keeps a version from being opened for building; empty when nothing does. The one place
   * that says it: a kind of version that cannot be opened adds its line here.
   */
  public static List<String> openProblems(Row row) {
    List<String> problems = new ArrayList<>();
    VersionFormDTO form = VersionFormDTO.from(row, JSON);
    if (row.built() != null) {
      // It has no code of its own either, but being built is what keeps it closed: a builder
      // builds from the version it follows.
      problems.add("opened: a built version cannot be opened for building");
    } else if (form.isConnector()) {
      // It has no code either, but being a connector is what keeps it closed: its tools are its
      // tool server's, which a builder reaches through a version that borrows them.
      problems.add("opened: a connector cannot be opened for building");
    } else if (form.isGateway()) {
      // It has no code either, but being a gateway is what keeps it closed: a builder chooses a
      // model that answers, a prompt and tools, and a gateway has none of them.
      problems.add("opened: a gateway cannot be opened for building");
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
   * @param tools the tools chosen; a blank one, or one holding the null character, is the form's to
   *     refuse
   */
  public static List<String> fitProblems(
      Row opened, List<String> modelIds, String llm, List<String> tools) {
    List<String> offered = VersionFormDTO.from(opened, JSON).tools();
    List<String> problems = new ArrayList<>();
    tools.stream()
        .filter(tool -> tool != null && !tool.isBlank() && !BuildFormDTO.holdsNul(tool))
        .filter(tool -> !offered.contains(tool))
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
   * Refuses a step an Invalid version cannot take whatever its state: one that would let it be
   * reviewed or go live while it runs nothing. Its builder repairs it first, by saving it.
   *
   * @param verb what the step would have done to the version: {@code approved}
   * @throws ConflictException 409 {@code state: an Invalid version cannot be approved}
   */
  public static void requireValid(Built built, String verb) {
    if (built.invalidReason() != null) {
      throw new ConflictException("state", "an Invalid version cannot be " + verb);
    }
  }

  /**
   * A note as the row and the record keep it: what its builder wrote asking for publication, or
   * what a reviewer wrote refusing it. Kept as written; a blank one is none.
   *
   * @param note as sent; null for none
   * @param required a refusal's, which says why
   * @return null for none
   * @throws InvalidFormException 400: longer than {@value #MOST_NOTE_CHARS} characters, holding the
   *     null character, or none where one is required
   */
  public static String note(String note, boolean required) {
    if (note == null || note.isBlank()) {
      if (required) {
        throw new InvalidFormException(List.of("note: required"));
      }
      return null;
    }
    // In characters, as the limit is told and as a prompt is measured.
    int length = BuildFormDTO.characters(note);
    if (length > MOST_NOTE_CHARS) {
      throw new InvalidFormException(
          List.of("note: at most " + MOST_NOTE_CHARS + " characters, not " + length));
    }
    if (BuildFormDTO.holdsNul(note)) {
      throw new InvalidFormException(List.of("note: " + BuildFormDTO.NUL_REFUSED));
    }
    return note;
  }

  /**
   * Refuses an approval in an airlock that already has as many published built versions as an
   * airlock may.
   *
   * @param published the airlock's built versions in the state {@code published}, Invalid or not
   * @param most {@code platform.builder.maxPublished}
   * @throws ConflictException 409, naming the limit
   */
  public static void requireRoomToPublish(int published, int most) {
    if (published >= most) {
      String versions =
          published + (published == 1 ? " published built version" : " published built versions");
      throw new ConflictException(
          "state",
          "this airlock has "
              + versions
              + ", "
              // More than the most: the limit was lowered since they were published.
              + (published == most ? "the most" : "more than the " + most)
              + " it may (platform.builder.maxPublished)");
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
