package com.reportix.aisolate.config;

import java.util.List;

/**
 * A tool another airlock lends a version, as the version's {@code spec.tools} names it: {@code
 * <airlock>/<tool>}, the lending airlock's id and the tool's name in its lending version. The name
 * is the lending airlock's: no pod takes it for a tool of its own, and a borrowed tool is never
 * lent onward. Whether that airlock lends the tool, and to this airlock, is the controller's to
 * tell.
 *
 * @param airlock the lending airlock's id
 * @param tool the tool's name in the lending version
 */
public record BorrowedTool(String airlock, String tool) {

  /**
   * Whether the name is a borrowed one: it holds a {@code /}. Such a name is never read as a tool
   * of the version's own code, whatever its code publishes.
   */
  public static boolean isBorrowed(String name) {
    return name != null && name.contains("/");
  }

  /**
   * The borrowed tool the name is; null unless it is one {@code /} with an airlock id before it
   * ({@link Names#SLUG}, the whole id) and a tool after it that is not blank.
   */
  public static BorrowedTool parse(String name) {
    if (name == null) {
      return null;
    }
    int slash = name.indexOf('/');
    if (slash < 0 || slash != name.lastIndexOf('/')) {
      return null;
    }
    String airlock = name.substring(0, slash);
    String tool = name.substring(slash + 1);
    return Names.SLUG.matcher(airlock).matches() && !tool.isBlank()
        ? new BorrowedTool(airlock, tool)
        : null;
  }

  /**
   * The names that hold a {@code /} and are no borrowed tool, each once, in list order: a name with
   * a {@code /} is never the code's, so one {@link #parse} refuses would name nothing at all.
   */
  public static List<String> problems(List<String> tools) {
    return tools.stream()
        .filter(name -> isBorrowed(name) && parse(name) == null)
        .distinct()
        .map(name -> name + " is no borrowed tool: write it as <airlock>/<tool>")
        .toList();
  }

  /** {@code <airlock>/<tool>}: as the documents, the events and the audit trail write it. */
  public String name() {
    return airlock + "/" + tool;
  }

  /**
   * {@code <airlock>__<tool>}: as the model is offered it, a model's tool names taking no slash.
   */
  public String modelName() {
    return airlock + "__" + tool;
  }
}
