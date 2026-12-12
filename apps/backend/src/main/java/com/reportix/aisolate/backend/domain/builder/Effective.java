package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import java.util.Optional;
import java.util.function.Function;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a version runs, which for a version built in the AIsolate UI is not what its row holds. Its
 * row holds what its builder decides: the model, the prompt, the tools. Its handlers and its code
 * are those of the version it follows, read from that version every time and copied nowhere: the
 * rules ship in the code, and a copy would keep a rule loose after its developer tightened it. The
 * models that version defines for itself come with them: its handlers may ask for one at run time.
 *
 * <p>The one place that says so. The version's document, the code its pods are served and what a
 * save of the catalogue must leave it with are all read from here, so none of them can take a built
 * version for what its row alone says.
 *
 * @param form the definition it runs by
 * @param jar the code it runs; null for a developer's version no deploy brought code to
 */
public record Effective(VersionFormDTO form, JarInspector.Contents jar) {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * What the version runs: a developer's version, its own definition and code; a built version that
   * runs, its own model, prompt and tools with the handlers, the current code and the own models of
   * the version it follows; a built version that runs nothing (stopped, withdrawn or Invalid),
   * nothing.
   *
   * @param versionOfTheAirlock a version of the same airlock by its name, as stored now; null for
   *     none
   * @return empty for a version that runs nothing: it has no document, is served no code and holds
   *     nothing a save could take from it
   */
  public static Optional<Effective> of(Row row, Function<String, Row> versionOfTheAirlock) {
    VersionFormDTO own = VersionFormDTO.from(row, JSON);
    if (row.built() == null) {
      return Optional.of(new Effective(own, row.jar()));
    }
    if (!row.built().runs()) {
      return Optional.empty();
    }
    Row followed = versionOfTheAirlock.apply(row.built().from());
    if (followed == null || followed.built() != null) {
      // The table keeps both from happening: a version follows one that exists, and only a
      // developer's version is opened. Without a version to take the code from it runs nothing.
      return Optional.empty();
    }
    VersionFormDTO theirs = VersionFormDTO.from(followed, JSON);
    return Optional.of(
        new Effective(
            new VersionFormDTO(
                own.version(),
                own.description(),
                theirs.contextPreparators(),
                theirs.memoryHandlers(),
                own.llm(),
                own.prompt(),
                own.tools(),
                theirs.verifiers(),
                // For the handlers. The model that answers is never one of them: a builder is
                // offered none of their ids, and a version naming one is Invalid (BuildRules).
                theirs.llms(),
                // A built version is never a gateway or a connector: neither can be opened
                // (BuildRules).
                null,
                null),
            followed.jar()));
  }
}
