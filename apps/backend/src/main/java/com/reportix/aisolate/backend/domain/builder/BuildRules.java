package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import java.util.ArrayList;
import java.util.List;

/** What the building steps allow, as rules over stored rows: no database, no caller. */
public final class BuildRules {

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

  private BuildRules() {}
}
