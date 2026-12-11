package com.reportix.aisolate.airlock.domain.connector;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.connector.ToolServer.ListedTool;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.io.JsonStringEncoder;
import tools.jackson.databind.JsonNode;

/**
 * The tools a connector offers a borrower (design section 5.5), and so the only ones it may call
 * ({@link Offer#find}): each lent to that borrower, listed by its version, and listed by the tool
 * server for the person, marked read-only ({@code annotations.readOnlyHint} exactly {@code true})
 * and of the protocol's shape. The mark is the server's own statement, which AIsolate cannot
 * verify; a tool without it is never offered, whatever else the server says of it.
 *
 * <p>A lent tool of the version that is left out is counted in {@value #LEFT_OUT} at each list, by
 * its reason, and warned about once per pod per tool and reason (Decision 18). A tool the server
 * lists that the version does not, or that the lending does not lend, is neither counted nor warned
 * about: its name is the server's text, no label of a closed set.
 */
@Slf4j
public final class OfferedTools {

  /** The most characters a description may hold, each counted once, not by UTF-16 units. */
  public static final int MAX_DESCRIPTION = 4000;

  /** Prometheus {@code aisolate_connector_tools_left_out_total}. */
  public static final String LEFT_OUT = "aisolate.connector.tools.left.out";

  private final MeterRegistry meters;

  /**
   * The tools whose leaving out the pod has warned of, by version, tool and reason: the list is
   * asked at every exchange, and one line says what each would repeat.
   */
  private final Set<Warned> warned = ConcurrentHashMap.newKeySet();

  public OfferedTools(MeterRegistry meters) {
    this.meters = Objects.requireNonNull(meters);
  }

  /**
   * Lent ∩ the version's tools, in the lending's order, each listed by the server with the mark and
   * valid.
   *
   * @param connector the version the pod serves
   * @param lent the tools the lending lends to the borrower, in its order
   * @param listed the server's list for the person, in its order: a name listed more than once is
   *     left out, invalid, whatever its marks
   */
  public Offer offer(AirlockDefinition connector, List<String> lent, List<ListedTool> listed) {
    Map<String, ListedTool> byName = new HashMap<>();
    Set<String> repeated = new HashSet<>();
    for (ListedTool tool : listed) {
      if (tool.name() != null && byName.putIfAbsent(tool.name(), tool) != null) {
        repeated.add(tool.name());
      }
    }
    List<Offered> offered = new ArrayList<>();
    for (String name : lent.stream().filter(connector.tools()::contains).distinct().toList()) {
      ListedTool tool = byName.get(name);
      // Which of its listings the server means cannot be told, so none is taken, a marked one
      // included: a name is a tool's in the protocol, and the borrower calls it by its name alone
      Reason reason = repeated.contains(name) ? Reason.INVALID : leftOutFor(tool);
      if (reason != null) {
        leaveOut(connector, name, reason);
        continue;
      }
      offered.add(
          new Offered(
              name,
              tool.description() == null ? "" : tool.description().stringValue(),
              tool.inputSchema(),
              DescriptionHash.of(name, tool.description(), tool.inputSchema())));
    }
    return new Offer(offered);
  }

  /**
   * Why the tool is left out, null when it is offered; in the design's order (5.5), so a tool that
   * is neither marked nor of the protocol's shape is left out for the mark, the one change asked of
   * a server.
   *
   * @param tool null when the server does not list it
   */
  private static Reason leftOutFor(ListedTool tool) {
    if (tool == null) {
      return Reason.UNLISTED;
    }
    if (!marked(tool.annotations())) {
      return Reason.UNMARKED;
    }
    if (!DoorRequest.isToolName(tool.name())
        || !schemaOfTheProtocol(tool.inputSchema())
        || !descriptionOfTheProtocol(tool.description())) {
      return Reason.INVALID;
    }
    return null;
  }

  /** {@code readOnlyHint} is {@code true} itself: not the text, not 1, not a missing hint. */
  private static boolean marked(JsonNode annotations) {
    if (annotations == null || !annotations.isObject()) {
      return false;
    }
    JsonNode hint = annotations.get("readOnlyHint");
    return hint != null && hint.isBoolean() && hint.booleanValue();
  }

  /**
   * The protocol's input schema (MCP 2025-06-18): an object whose {@code type} is {@code object},
   * its {@code properties}, if any, an object of objects, its {@code required}, if any, a list of
   * text; and every number of it within what the description hash writes.
   */
  private static boolean schemaOfTheProtocol(JsonNode inputSchema) {
    if (inputSchema == null || !inputSchema.isObject()) {
      return false;
    }
    JsonNode type = inputSchema.get("type");
    if (type == null || !type.isString() || !"object".equals(type.stringValue())) {
      return false;
    }
    JsonNode properties = inputSchema.get("properties");
    if (properties != null) {
      if (!properties.isObject()) {
        return false;
      }
      for (JsonNode property : properties) {
        if (!property.isObject()) {
          return false;
        }
      }
    }
    JsonNode required = inputSchema.get("required");
    if (required != null) {
      if (!required.isArray()) {
        return false;
      }
      for (JsonNode key : required) {
        if (!key.isString()) {
          return false;
        }
      }
    }
    return DescriptionHash.writable(inputSchema);
  }

  /**
   * None, or text of at most {@link #MAX_DESCRIPTION} characters: a {@code null} is no text, the
   * protocol's description being a string when present.
   */
  private static boolean descriptionOfTheProtocol(JsonNode description) {
    if (description == null) {
      return true;
    }
    if (!description.isString()) {
      return false;
    }
    String text = description.stringValue();
    return text.codePointCount(0, text.length()) <= MAX_DESCRIPTION;
  }

  private void leaveOut(AirlockDefinition connector, String tool, Reason reason) {
    meters
        .counter(
            LEFT_OUT,
            "airlock",
            connector.id(),
            "version",
            connector.version(),
            "tool",
            tool,
            "reason",
            reason.json())
        .increment();
    String version = connector.spaceId() + "/" + connector.id() + "/" + connector.version();
    if (warned.add(new Warned(version, tool, reason))) {
      // The version's own name, escaped as a JSON string all the same: a newline in it would start
      // a line of its own on stdout. Never the server's description or schema
      log.warn(
          "{}: {}, so the connector does not offer it",
          version,
          reason.sentence(
              "\"" + new String(JsonStringEncoder.getInstance().quoteAsCharArray(tool)) + "\""));
    }
  }

  /** The metric's {@code reason}, and what the warning says of it. */
  private enum Reason {
    UNLISTED,
    UNMARKED,
    INVALID;

    String json() {
      return name().toLowerCase(Locale.ROOT);
    }

    String sentence(String tool) {
      return switch (this) {
        case UNLISTED -> "its tool server does not list tool " + tool + " for the person asking";
        case UNMARKED ->
            "its tool server does not mark tool "
                + tool
                + " read-only (annotations.readOnlyHint true)";
        case INVALID ->
            "its tool server lists tool "
                + tool
                + " outside MCP's shape (a tool name listed once, an input schema of type object"
                + " with its properties an object of objects and its required a list of text, a"
                + " description of at most "
                + MAX_DESCRIPTION
                + " characters, numbers that can be written back as they came)";
      };
    }
  }

  private record Warned(String version, String tool, Reason reason) {}

  /** What the connector offers the borrower, in the lending's order. Printed by names alone. */
  public record Offer(List<Offered> tools) {
    public Offer {
      tools = List.copyOf(tools);
    }

    /** The tool of that name, which the connector may call; empty for any other. */
    public Optional<Offered> find(String name) {
      return tools.stream().filter(tool -> tool.name().equals(name)).findFirst();
    }
  }

  /**
   * A tool offered, its description and input schema as the server gave them. Printed by its name
   * alone: the rest is the server's text.
   *
   * @param description "" when the server gave none
   * @param descriptionHash {@link DescriptionHash#of} the tool as listed, for its call's line
   */
  public record Offered(
      String name, String description, JsonNode inputSchema, String descriptionHash) {
    @Override
    public String toString() {
      return "Offered[name=" + name + "]";
    }
  }
}
