package com.reportix.aisolate.config;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An airlock's tool servers and a connector's block, checked as written, by the loader and by the
 * backend's forms alike, so the two refuse the same document in the same words: the loader puts its
 * document and {@code spec.} in front of each sentence, a form nothing. Whether a tool server's
 * host is mapped and whether its Secret holds the client's secret change without the document
 * changing, so the controller tells them. No sentence of these rules echoes an address, since one
 * can carry a password; the reader's refusal of a scalar where an entry stands can quote the
 * scalar, as for every record.
 */
public final class ConnectorRules {

  /**
   * The address a tool server may have, whole: https, or http (checked apart, for a service inside
   * the cluster), a host of letters, digits, dots and dashes, so no IPv6 literal, which no egress
   * entry names; a port of one to five digits; and a path of printable ASCII without a space.
   */
  public static final Pattern ADDRESS =
      Pattern.compile("^(https?)://([A-Za-z0-9.-]+)(:[0-9]{1,5})?(/[!-~]*)?$");

  // Java's \s, written out: the Python loader's twin must take the very same characters.
  private static final Pattern SPACE = Pattern.compile("[ \\t\\n\\x0B\\f\\r]");

  private ConnectorRules() {}

  /**
   * An airlock's toolServers, each entry in order: id, url, audience, clientId. Empty for null. In
   * the loader's words after its "spec.": "toolServers[0].audience is required". {@code secretRef}
   * is not required here: the backend sets it in the airlock's form, and the controller requires it
   * for the tool server a connector names.
   */
  public static List<String> toolServerProblems(List<AirlockDocument.ToolServer> toolServers) {
    if (toolServers == null) {
      return List.of();
    }
    List<String> problems = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for (int i = 0; i < toolServers.size(); i++) {
      AirlockDocument.ToolServer toolServer = toolServers.get(i);
      String entry = "toolServers[" + i + "]";
      if (blank(toolServer.id())) {
        problems.add(entry + ".id is required");
      } else if (!Names.DATA_SOURCE_ID.matcher(toolServer.id()).matches()) {
        problems.add(entry + ".id " + toolServer.id() + ": " + Names.DATA_SOURCE_ID_RULE);
      } else if (!ids.add(toolServer.id())) {
        problems.add(entry + ".id " + toolServer.id() + " is listed twice");
      }
      String url = toolServer.url();
      if (blank(url)) {
        problems.add(entry + ".url is required");
      } else if (url.indexOf('@') >= 0 || url.indexOf('?') >= 0 || url.indexOf('#') >= 0) {
        problems.add(entry + ".url must hold no user, no query and no fragment");
      } else if (!addressAllowed(url)) {
        problems.add(entry + ".url must be https, or http for a service inside the cluster");
      }
      if (blank(toolServer.audience())) {
        problems.add(entry + ".audience is required");
      }
      String clientId = toolServer.clientId();
      if (clientId != null && (clientId.isBlank() || SPACE.matcher(clientId).find())) {
        problems.add(
            entry
                + ".clientId must be a client id without spaces; leave it out for AIsolate's own");
      }
    }
    return problems;
  }

  /**
   * A connector's block and the fields beside it, in the loader's words after its "spec.":
   * "connector.toolServer is required", "connector: a connector has no llm", "tools: a connector
   * lists at least one tool". Empty for a version that is no connector. A connector has no model,
   * prompt, stage or code, is never a draft and is no gateway; its tools are its tool server's, so
   * a name with {@code /}, which would be borrowed, is told whatever its form.
   *
   * @param toolServers its airlock's; null when its airlock is unknown, which is told already, and
   *     then {@code connector.toolServer} is not looked up
   */
  public static List<String> connectorProblems(
      AirlockVersionDocument version, List<AirlockDocument.ToolServer> toolServers) {
    AirlockVersionDocument.Connector connector = version.spec().connector();
    if (connector == null) {
      return List.of();
    }
    AirlockVersionDocument.Spec spec = version.spec();
    List<String> problems = new ArrayList<>();
    String toolServer = connector.toolServer();
    if (blank(toolServer)) {
      problems.add("connector.toolServer is required");
    } else if (toolServers != null
        && toolServers.stream().noneMatch(entry -> toolServer.equals(entry.id()))) {
      problems.add("connector.toolServer " + toolServer + " is no tool server of this airlock");
    }
    // A field written is a field, even empty; an empty list is none, since the backend writes
    // empty handler and model lists on every version.
    Map<String, Boolean> fields = new LinkedHashMap<>();
    fields.put("llm", spec.llm() != null);
    fields.put("llms", !spec.llms().isEmpty());
    fields.put("prompt", spec.prompt() != null);
    fields.put(
        "preLLM",
        !version.contextPreparatorHandlers().isEmpty() || !version.memoryHandlers().isEmpty());
    fields.put("postLLM", !version.verifierHandlers().isEmpty());
    fields.put("jar", spec.jar() != null);
    fields.put("draft", spec.draft() != null);
    fields.put("gateway", spec.gateway() != null);
    fields.forEach((field, present) -> {
      if (present) {
        problems.add("connector: a connector has no " + field);
      }
    });
    if (spec.tools().isEmpty()) {
      problems.add("tools: a connector lists at least one tool");
    }
    spec.tools().stream()
        .filter(BorrowedTool::isBorrowed)
        .distinct()
        .forEach(name ->
            problems.add("tools: " + name + " is a borrowed tool: a connector borrows nothing"));
    return problems;
  }

  /** The address rule: the pattern whole, and with http a host inside the cluster. */
  private static boolean addressAllowed(String url) {
    Matcher address = ADDRESS.matcher(url);
    if (!address.matches()) {
      return false;
    }
    if (address.group(1).equals("https")) {
      return true;
    }
    // The host holds ASCII alone (the pattern), so the root locale lower-cases it in ASCII.
    String host = address.group(2).toLowerCase(Locale.ROOT);
    return host.endsWith(".svc") || host.endsWith(".cluster.local");
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }
}
