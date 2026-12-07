package com.reportix.aisolate.config;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * An airlock's lending block, checked alone, as written, by the loader and by the backend's airlock
 * form alike, so the two refuse the same block in the same words: the loader puts its document and
 * {@code spec.} in front of each sentence, the form nothing. What the block names that does not
 * hold now (a version that cannot lend, a tool it lacks, an airlock not in its space) is the
 * controller's to tell, and lends nothing or less. An airlock stands in one entry, whatever the
 * spaces, so what it is lent never depends on which entry is read. A tool with a {@code /} is a
 * borrowed one, never lent onward; a {@code *} is no wildcard, since it would lend tools nobody
 * named.
 */
public final class LendingRules {

  private LendingRules() {}

  /**
   * The block's problems in the loader's words after its "spec." prefix, in the loader's order:
   * "lending.version is required", "lending.to[0].tools hr-a/read is a borrowed tool: no tool is
   * lent onward", "lending.to lists workforce-cost twice". Empty for a null block.
   *
   * @param airlockId the lending airlock's id, which no entry may name
   */
  public static List<String> problems(String airlockId, AirlockDocument.Lending lending) {
    if (lending == null) {
      return List.of();
    }
    List<String> problems = new ArrayList<>();
    if (blank(lending.version())) {
      if (!lending.to().isEmpty()) {
        problems.add("lending.version is required");
      }
    } else if (!Names.VERSION_LABEL.matcher(lending.version()).matches()) {
      problems.add("lending.version " + lending.version() + ": " + Names.VERSION_RULE);
    }
    Set<String> seen = new HashSet<>();
    Set<String> repeated = new LinkedHashSet<>();
    for (int i = 0; i < lending.to().size(); i++) {
      AirlockDocument.Borrower borrower = lending.to().get(i);
      String entry = "lending.to[" + i + "]";
      if (blank(borrower.space())) {
        problems.add(entry + ".space is required");
      } else if (!Names.SLUG.matcher(borrower.space()).matches()) {
        problems.add(entry + ".space " + borrower.space() + ": " + Names.SLUG_RULE);
      }
      if (blank(borrower.airlock())) {
        problems.add(entry + ".airlock is required");
      } else {
        if (!Names.SLUG.matcher(borrower.airlock()).matches()) {
          problems.add(entry + ".airlock " + borrower.airlock() + ": " + Names.SLUG_RULE);
        } else if (borrower.airlock().equals(airlockId)) {
          problems.add(
              entry
                  + ".airlock "
                  + borrower.airlock()
                  + " is this airlock: an airlock cannot lend to itself");
        }
        if (!seen.add(borrower.airlock())) {
          repeated.add(borrower.airlock());
        }
      }
      problems.addAll(lentToolProblems(borrower.tools(), entry + ".tools"));
    }
    repeated.forEach(borrowed -> problems.add("lending.to lists " + borrowed + " twice"));
    return problems;
  }

  private static List<String> lentToolProblems(List<String> tools, String at) {
    if (tools.isEmpty()) {
      return List.of(at + " needs at least one tool");
    }
    List<String> problems = new ArrayList<>();
    Names.problems("name", tools).forEach(problem -> problems.add(at + " " + problem));
    tools.stream()
        .filter(tool -> tool.contains("/"))
        .distinct()
        .forEach(
            tool -> problems.add(at + " " + tool + " is a borrowed tool: no tool is lent onward"));
    if (tools.contains("*")) {
      problems.add(at + " * is no wildcard: list each tool");
    }
    return problems;
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }
}
