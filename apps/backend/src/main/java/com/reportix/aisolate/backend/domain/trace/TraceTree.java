package com.reportix.aisolate.backend.domain.trace;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * A trace's spans as the AIsolate UI's trace page shows them: a tree of steps, each with its kind,
 * its time from the trace's start, whether it failed and its attributes (docs/observability.md).
 *
 * <p>It builds a tree of the spans it is given. Which spans a caller is given is {@link
 * SpanSpaces}'s choice, by space, and each span carries its process for it: an untagged span of an
 * airlock pod takes the space of its own process's tagged spans below it.
 */
public final class TraceTree {

  /**
   * Every span repeats the airlock, which the page's header shows once; the rest is the exporter's
   * bookkeeping. A status description or an exception attribute may quote what never goes into a
   * span (the runtime sets neither): dropped, should a span carry one anyway.
   */
  private static final Set<String> NOT_SHOWN =
      Set.of(
          "aisolate.space",
          "aisolate.airlock",
          "aisolate.revision",
          "error",
          "error.type",
          "otel.status_code",
          "otel.status_description",
          "otel.scope.name",
          "otel.scope.version",
          "otel.library.name",
          "otel.library.version",
          "span.kind",
          "internal.span.format",
          "thread.id",
          "thread.name");

  /**
   * The deepest tree the trace page is answered with, in levels; a root alone is one. The answer
   * nests two JSON levels for each, a step and its children, and the serializer refuses to nest
   * past 500 (Jackson's default), which a tree of about 250 levels reaches. It refuses mid-answer,
   * after the 200 is sent, so the page would get a body cut short and lose its audit line with it.
   * A deeper tree is refused whole instead, as a trace over JaegerClient's span cap is; an
   * exchange's tree is a few levels deep.
   */
  static final int MAX_DEPTH = 200;

  private TraceTree() {}

  /**
   * One span as the trace store holds it.
   *
   * @param parentId null for a root
   * @param process the trace store's id, within this trace alone, of the Jaeger process that
   *     recorded it; null when the store gives none. Pods whose resources are identical share one
   *     process, so a process counts as one pod's only when it names its instance
   * @param instance the process's {@code service.instance.id}, which each pod makes at random once
   *     per process, when that is a non-blank string; else null, and {@link SpanSpaces} takes the
   *     span to be of no process. Only {@link SpanSpaces} reads it, and it never reaches a {@link
   *     Step}
   * @param startUs microseconds since the epoch
   */
  public record Span(
      String id,
      String parentId,
      String name,
      String service,
      String process,
      String instance,
      long startUs,
      long durationUs,
      Map<String, Object> tags) {

    /** A blank instance names nothing, whoever builds the span. */
    public Span {
      if (instance != null && instance.isBlank()) instance = null;
    }
  }

  /**
   * @param kind {@code exchange}, {@code door}, {@code lending}, {@code borrowed}, {@code
   *     admission}, {@code handler}, {@code verifier}, {@code embedding}, {@code model}, {@code
   *     tool}, {@code mcp}, {@code query}, {@code sql}, {@code http} or {@code other}
   * @param startUs microseconds after the first of the tree's spans started: of a joined trace, the
   *     first the caller reads, so no span of another space sets the clock
   * @param errorType the exception's class when the runtime recorded one
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Step(
      String id,
      String name,
      String kind,
      String service,
      long startUs,
      long durationUs,
      boolean error,
      String errorType,
      Map<String, Object> attributes,
      List<Step> children) {}

  /**
   * The roots, each with its children by start; a span whose parent the trace lacks is a root.
   *
   * @return empty when the tree is deeper than {@value #MAX_DEPTH} levels
   */
  public static Optional<List<Step>> of(List<Span> spans) {
    long start = spans.stream().mapToLong(Span::startUs).min().orElse(0);
    Map<String, Span> byId = new HashMap<>();
    spans.forEach(s -> byId.put(s.id(), s));
    Map<String, List<Span>> children = new HashMap<>();
    List<Span> roots = new ArrayList<>();
    for (Span span : spans) {
      if (span.parentId() != null && byId.containsKey(span.parentId())) {
        children.computeIfAbsent(span.parentId(), k -> new ArrayList<>()).add(span);
      } else {
        roots.add(span);
      }
    }
    Comparator<Span> byStart = Comparator.comparingLong(Span::startUs);
    roots.sort(byStart);
    children.values().forEach(list -> list.sort(byStart));
    // Each span once, by identity: a forged trace's span under an id it bears itself, or under a
    // namesake below it, would otherwise nest under itself without end
    Set<Span> placed = Collections.newSetFromMap(new IdentityHashMap<>());
    // Depth first on a stack of its own rather than the thread's, so no depth can overflow it
    List<Step> steps = new ArrayList<>();
    Deque<Building> stack = new ArrayDeque<>();
    for (Span root : roots) {
      if (!placed.add(root)) continue;
      stack.push(new Building(root, children));
      while (!stack.isEmpty()) {
        Building building = stack.peek();
        if (building.next < building.children.size()) {
          Span child = building.children.get(building.next++);
          if (!placed.add(child)) continue;
          // The stack holds the child's ancestors: the child is one level below them all
          if (stack.size() >= MAX_DEPTH) return Optional.empty();
          stack.push(new Building(child, children));
        } else {
          stack.pop();
          Step step = step(building.span, building.built, start);
          (stack.isEmpty() ? steps : stack.peek().built).add(step);
        }
      }
    }
    return Optional.of(List.copyOf(steps));
  }

  /** A span whose step is being built: its children by start, those placed so far as steps. */
  private static final class Building {

    private final Span span;
    private final List<Span> children;
    private final List<Step> built = new ArrayList<>();
    private int next;

    Building(Span span, Map<String, List<Span>> children) {
      this.span = span;
      this.children = children.getOrDefault(span.id(), List.of());
    }
  }

  private static Step step(Span s, List<Step> children, long start) {
    return new Step(
        s.id(),
        s.name(),
        kind(s.name(), s.tags()),
        s.service(),
        s.startUs() - start,
        s.durationUs(),
        Boolean.TRUE.equals(s.tags().get("error"))
            || "ERROR".equals(s.tags().get("otel.status_code")),
        s.tags().get("error.type") instanceof String t ? t : null,
        attributes(s.tags()),
        List.copyOf(children));
  }

  /** What a span is, read from the names and attributes docs/observability.md gives it. */
  static String kind(String name, Map<String, Object> tags) {
    if (tags.containsKey("aisolate.verdict")) return "verifier";
    if (tags.containsKey("aisolate.handler")) return "handler";
    if (name.startsWith("exchange ")) return "exchange";
    // A client's request at an airlock's door, the root as an exchange is at the chat
    if (name.startsWith("door ")) return "door";
    // A lent call at the lending airlock's pod, the root its spans nest under in a joined trace
    if (name.startsWith("lending ")) return "lending";
    // The borrowing exchange's lists of its lending airlocks' tools
    if (name.equals("borrowed tools")) return "borrowed";
    if (name.equals("admission")) return "admission";
    if (name.startsWith("embedding")) return "embedding";
    if (name.startsWith("chat ")) return "model";
    if (name.startsWith("tool ")) return "tool";
    if (name.startsWith("governed query ")) return "query";
    if (name.startsWith("sql ")) return "sql";
    if (name.startsWith("http ") && name.endsWith(" /mcp")) return "mcp";
    if (name.startsWith("http ")) return "http";
    return "other";
  }

  /** Sorted by name, so the page lists them alike for every span. */
  private static Map<String, Object> attributes(Map<String, Object> tags) {
    Map<String, Object> shown = new TreeMap<>();
    tags.forEach((key, value) -> {
      if (!NOT_SHOWN.contains(key) && !key.startsWith("exception.")) shown.put(key, value);
    });
    return shown;
  }
}
