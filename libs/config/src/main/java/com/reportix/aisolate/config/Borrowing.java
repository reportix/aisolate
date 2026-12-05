package com.reportix.aisolate.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a version may borrow: of the borrowed tools its {@code spec.tools} names, the ones it is
 * given, and one sentence for each other. One function, for the controller and the deploy to tell a
 * version the same. A borrowed tool's problem is the first of: past the limit of lending airlocks,
 * not lent, a name the models cannot take.
 */
public final class Borrowing {

  /** The longest name the models take. */
  public static final int MAX_MODEL_NAME = 64;

  /**
   * The characters the models take in a tool's name; MCP's grammar takes more, a dot among them.
   */
  private static final Pattern MODEL_NAME = Pattern.compile("[A-Za-z0-9_-]*");

  /**
   * @param admitted the tools the version may borrow, by lending airlock, airlocks and tools in the
   *     version's order
   * @param problems one sentence per borrowed tool left out, in the version's order
   */
  public record Checked(Map<String, List<String>> admitted, List<String> problems) {}

  private Borrowing() {}

  /**
   * The borrowed tools the version is given and the sentences for the others. A name {@link
   * BorrowedTool#parse} does not take is the loader's to refuse, and is neither.
   *
   * @param tools the version's spec.tools, as written
   * @param lent the tools each airlock lends to this version's airlock, by lending airlock; an
   *     airlock that lends it nothing is absent
   * @param maxAirlocks platform.lending.maxAirlocks
   */
  public static Checked check(
      List<String> tools, Map<String, ? extends Collection<String>> lent, int maxAirlocks) {
    // Every own name, wherever it is listed: an own tool is never refused here, so the borrowed
    // tool gives way, even to an own tool listed after it.
    Set<String> taken = new HashSet<>();
    for (String name : tools) {
      if (!BorrowedTool.isBorrowed(name)) {
        taken.add(name);
      }
    }
    Map<String, Integer> numbers = new LinkedHashMap<>();
    Map<String, List<String>> admitted = new LinkedHashMap<>();
    List<String> problems = new ArrayList<>();
    // A name listed twice is the loader's to refuse; judged once here, it is given or told once.
    for (String name : new LinkedHashSet<>(tools)) {
      BorrowedTool borrowed = BorrowedTool.parse(name);
      if (borrowed == null) {
        continue;
      }
      // An airlock counts from its first borrowed tool, lent or not.
      numbers.putIfAbsent(borrowed.airlock(), numbers.size() + 1);
      String problem = problem(borrowed, numbers.get(borrowed.airlock()), lent, maxAirlocks, taken);
      if (problem != null) {
        problems.add(problem);
        continue;
      }
      // Taken as the rule reads, though no two names parse takes share a model's name: an airlock
      // id holds no _, so the model's name's first _ ends the airlock and tells both parts.
      taken.add(borrowed.modelName());
      admitted
          .computeIfAbsent(borrowed.airlock(), airlock -> new ArrayList<>())
          .add(borrowed.tool());
    }
    admitted.replaceAll((airlock, names) -> List.copyOf(names));
    return new Checked(Collections.unmodifiableMap(admitted), List.copyOf(problems));
  }

  /** The first rule the borrowed tool breaks, as its sentence; null when it breaks none. */
  private static String problem(
      BorrowedTool borrowed,
      int number,
      Map<String, ? extends Collection<String>> lent,
      int maxAirlocks,
      Set<String> taken) {
    String field = "spec.tools " + borrowed.name();
    if (number > maxAirlocks) {
      return field
          + ": this version borrows from more than "
          + maxAirlocks
          + " airlocks (platform.lending.maxAirlocks)";
    }
    // One sentence whether the airlock does not exist, has no such tool or lends it to someone
    // else: it tells a developer nothing about another team's airlock.
    Collection<String> lentTools = lent.get(borrowed.airlock());
    if (lentTools == null || !lentTools.contains(borrowed.tool())) {
      return field + " is not lent to this airlock";
    }
    String model = borrowed.modelName();
    String seen = field + ": the model would see it as " + model;
    // Characters, not UTF-16 units, so that the sentence is true of a name that holds one the
    // models refuse as well.
    if (model.codePointCount(0, model.length()) > MAX_MODEL_NAME) {
      return seen + ", longer than " + MAX_MODEL_NAME + " characters";
    }
    if (!MODEL_NAME.matcher(model).matches()) {
      return seen + ", which holds a character outside A-Z a-z 0-9 _ -";
    }
    if (taken.contains(model)) {
      return seen + ", the name of another tool of this version";
    }
    return null;
  }
}
