package com.reportix.aisolate.backend.domain.trace;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which spans of a trace a caller is shown: those of the spaces it reads, and nothing of the
 * others. A lent call joins the borrowing exchange's trace, so one trace holds the spans of two
 * spaces' pods (docs/observability.md, A borrowing exchange).
 *
 * <p>A span's space is the first of:
 *
 * <ol>
 *   <li>its own {@code aisolate.space}, which an airlock pod sets on its spans;
 *   <li>else the space of the tagged spans of its own process that first meet it from below:
 *       walking down through its children of the same process that carry no tag, stopping at each
 *       one that carries one, when all those agree. That is an airlock pod's HTTP server span,
 *       which carries no tag, above its pod's {@code exchange}, {@code lending} or {@code door}
 *       span. The span above it is another pod's (the borrowing tool span above the lending
 *       entry's) or none (above the borrowing exchange's), so it cannot say;
 *   <li>else its parent's space, as resolved from the roots down: the tool server's spans carry no
 *       tag and have none of their process below them, and are of the airlock pod that called it.
 * </ol>
 *
 * <p>Below, never the process as a whole: a forger whose spans the trace store merged into another
 * pod's process (resource attributes alike are one process to it) could tag one span with its own
 * space and take every untagged span of that process. To be met from below it would have to add a
 * child under that pod's span, whose id it does not know.
 *
 * <p>A span still without a space fails closed: one whose own process's tagged spans below it
 * disagree, one the trace store gives no process, one under a cycle, and an untagged root that
 * nothing below places. It is shown only to a caller who reads every space present in the trace, so
 * a trace of one space is shown to its readers as it always was.
 */
final class SpanSpaces {

  /** The one place the tag is read. */
  private static final String TAG = "aisolate.space";

  /** The space of a span nothing places in one: compared by identity, so no tag can be it. */
  private static final Object UNKNOWN = new Object();

  private SpanSpaces() {}

  /**
   * The spans the caller is shown, in the trace's order; a span whose parent is left out is a root
   * of the tree ({@link TraceTree#of}).
   *
   * @param spaces the spaces the caller reads; null for every space
   */
  static List<TraceTree.Span> shown(List<TraceTree.Span> spans, List<String> spaces) {
    if (spaces == null) return spans;
    Set<Object> present = new HashSet<>();
    for (TraceTree.Span span : spans) {
      Object tag = tag(span);
      if (tag != null) present.add(tag);
    }
    boolean readsAll = spaces.containsAll(present);
    Map<TraceTree.Span, Object> space = new Spans(spans).spaces();
    return spans.stream()
        .filter(span -> {
          Object of = space.get(span);
          return of == UNKNOWN ? readsAll : spaces.contains(of);
        })
        .toList();
  }

  private static Object tag(TraceTree.Span span) {
    return span.tags().get(TAG);
  }

  /**
   * One trace's spans by id and by parent id. Each span is kept by identity, as a record's hash
   * would read all its attributes, and a forged trace may hold two spans of one id.
   */
  private static final class Spans {

    private final List<TraceTree.Span> spans;
    private final Map<String, List<TraceTree.Span>> byId = new HashMap<>();
    private final Map<String, List<TraceTree.Span>> children = new HashMap<>();

    Spans(List<TraceTree.Span> spans) {
      this.spans = spans;
      for (TraceTree.Span span : spans) {
        byId.computeIfAbsent(span.id(), id -> new ArrayList<>()).add(span);
        if (span.parentId() != null) {
          children.computeIfAbsent(span.parentId(), id -> new ArrayList<>()).add(span);
        }
      }
    }

    /**
     * Each span's space, or {@link #UNKNOWN}. Parents are resolved before their children, from the
     * spans that need none, never by walking up from a span: a forged cycle then ends, as no root
     * reaches it, and a span under an id two spans bear waits for both, and is {@link #UNKNOWN}
     * unless they agree.
     */
    Map<TraceTree.Span, Object> spaces() {
      Map<TraceTree.Span, Object> space = new IdentityHashMap<>();
      Deque<TraceTree.Span> resolved = new ArrayDeque<>();
      for (TraceTree.Span span : spans) {
        Object of = own(span);
        if (of != null) {
          space.put(span, of);
          resolved.add(span);
        }
      }
      while (!resolved.isEmpty()) {
        for (TraceTree.Span child : children.getOrDefault(resolved.poll().id(), List.of())) {
          if (space.containsKey(child)) continue;
          Object of = parents(byId.get(child.parentId()), space);
          if (of != null) {
            space.put(child, of);
            resolved.add(child);
          }
        }
      }
      for (TraceTree.Span span : spans) space.putIfAbsent(span, UNKNOWN);
      return space;
    }

    /**
     * What the span's own tag, or its own process's tagged spans below it, say of its space; {@link
     * #UNKNOWN} when they disagree, or nothing can say; null when its parent's decides.
     */
    private Object own(TraceTree.Span span) {
      Object tag = tag(span);
      if (tag != null) return tag;
      // No process, so nothing says which pod's it is
      if (span.process() == null) return UNKNOWN;
      Set<Object> below = below(span);
      if (below.size() == 1) return below.iterator().next();
      if (below.size() > 1) return UNKNOWN;
      if (span.parentId() == null || !byId.containsKey(span.parentId())) return UNKNOWN;
      return null;
    }

    /** The tags of the spans of its own process that first meet it from below. */
    private Set<Object> below(TraceTree.Span span) {
      Set<Object> met = new HashSet<>();
      Set<TraceTree.Span> seen = Collections.newSetFromMap(new IdentityHashMap<>());
      seen.add(span);
      Deque<TraceTree.Span> next = new ArrayDeque<>(List.of(span));
      while (!next.isEmpty()) {
        for (TraceTree.Span child : children.getOrDefault(next.poll().id(), List.of())) {
          if (!span.process().equals(child.process()) || !seen.add(child)) continue;
          Object tag = tag(child);
          if (tag != null) {
            met.add(tag);
          } else {
            next.add(child);
          }
        }
      }
      return met;
    }

    /**
     * The space of the spans that bear a parent id: theirs when they agree, {@link #UNKNOWN} when
     * not; null while one of them is not resolved.
     */
    private static Object parents(List<TraceTree.Span> parents, Map<TraceTree.Span, Object> space) {
      Object agreed = null;
      for (TraceTree.Span parent : parents) {
        Object of = space.get(parent);
        if (of == null) return null;
        if (agreed == null) {
          agreed = of;
        } else if (!agreed.equals(of)) {
          return UNKNOWN;
        }
      }
      return agreed;
    }
  }
}
