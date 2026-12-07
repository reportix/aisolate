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
 *   <li>else, when its process names its instance, the space of the tagged spans of that process
 *       that first meet it from below: walking down through its children of the same process that
 *       carry no tag, stopping at each one that carries one, when all those agree. That is an
 *       airlock pod's HTTP server span, which carries no tag, above its pod's {@code exchange},
 *       {@code lending} or {@code door} span. The span above it is another pod's (the borrowing
 *       tool span above the lending entry's) or none (above the borrowing exchange's), so it cannot
 *       say;
 *   <li>else, when its process names its instance, its parent's space, as resolved from the roots
 *       down: the tool server's spans carry no tag and have none of their process below them, and
 *       are of the airlock pod that called it.
 * </ol>
 *
 * <p>A process counts as one pod's only when it names its instance: a {@code service.instance.id},
 * which each pod makes at random once per process. The trace store gives one process to every span
 * whose resource is the same, so a process that names none may be one pod or several the store
 * merged, and nothing in it says which.
 *
 * <p>Below, never the process as a whole. A forger that learns a pod's instance id can put spans
 * into that pod's process. Were the whole process to place its untagged spans, an airlock pod's
 * would fail closed rather than be taken, as the forger's tag disagrees with the pod's own. But a
 * tool server's process tags nothing, so the forger's one tagged span there would take every span
 * of it, without the id of any. To be met from below, it needs the id of a span to put its own
 * under as well, and neither id leaves the pod but for the collector and the trace store. The walk
 * costs one case the whole process could place better: a lending pod's HTTP span that the entry
 * answers before it opens its {@code lending} span has no tagged span below it, so it is of its
 * parent's space, the borrowing pod's.
 *
 * <p>A span still without a space fails closed: one whose own process's tagged spans below it
 * disagree; one the trace store gives no process, or whose process names no instance, which is as
 * no process; one whose walk down comes back to a span on the way, or one under a cycle, both of
 * which only a forged trace has; and an untagged root that nothing below places. It is shown only
 * to a caller who reads every space present in the trace, so a trace of one space is shown to its
 * readers as it always was.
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

  /** The span's process when that names its instance, else null: then nothing says whose it is. */
  private static String pod(TraceTree.Span span) {
    return span.instance() == null ? null : span.process();
  }

  /**
   * One trace's spans by id and by parent id. Each span is kept by identity, as a record's hash
   * would read all its attributes, and a forged trace may hold two spans of one id. Each step below
   * is one pass over the spans, so a trace of n spans costs about n, whatever its shape, but for
   * namesakes: k spans that bear one id each look at the m spans under it, k times m, which only a
   * forged trace has and JaegerClient's cap of 2000 spans bounds, to a million at most.
   */
  private static final class Spans {

    /** What a walk down meets: nothing yet, two spaces, or a span already on the way down. */
    private static final Object NONE = new Object();

    private static final Object CONFLICT = new Object();
    private static final Object CYCLE = new Object();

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
     * reaches it. The children of an id are resolved once, when every span that bears it is: a span
     * under an id two spans bear is {@link #UNKNOWN} unless they agree.
     */
    Map<TraceTree.Span, Object> spaces() {
      Map<TraceTree.Span, Object> below = below();
      Map<TraceTree.Span, Object> space = new IdentityHashMap<>();
      Deque<TraceTree.Span> resolved = new ArrayDeque<>();
      for (TraceTree.Span span : spans) {
        Object of = own(span, below.get(span));
        if (of != null) {
          space.put(span, of);
          resolved.add(span);
        }
      }
      Map<String, Integer> waiting = new HashMap<>();
      byId.forEach((id, bearers) -> waiting.put(id, bearers.size()));
      while (!resolved.isEmpty()) {
        String id = resolved.poll().id();
        if (waiting.merge(id, -1, Integer::sum) > 0) continue;
        Object of = agreed(byId.get(id), space);
        for (TraceTree.Span child : children.getOrDefault(id, List.of())) {
          // A child not resolved yet is one whose parent decides: own said nothing of it
          if (space.putIfAbsent(child, of) == null) resolved.add(child);
        }
      }
      for (TraceTree.Span span : spans) space.putIfAbsent(span, UNKNOWN);
      return space;
    }

    /**
     * What the span's own tag, or its own pod's tagged spans below it, say of its space; {@link
     * #UNKNOWN} when they disagree, or nothing can say; null when its parent's decides.
     *
     * @param below what the walk down met, for an untagged span of a pod; null for any other
     */
    private Object own(TraceTree.Span span, Object below) {
      Object tag = tag(span);
      if (tag != null) return tag;
      // No process, or one that names no instance, so nothing says which pod's it is
      if (pod(span) == null) return UNKNOWN;
      if (below == CONFLICT || below == CYCLE) return UNKNOWN;
      if (below != NONE) return below;
      if (span.parentId() == null || !byId.containsKey(span.parentId())) return UNKNOWN;
      return null;
    }

    /**
     * For each untagged span of a pod, what the tagged spans of its own pod that first meet it from
     * below say: {@link #NONE}, their one space, {@link #CONFLICT} or {@link #CYCLE}. Each span's
     * is made of its children's, so each is worked out once: depth first, on a stack of its own
     * rather than the thread's, so no depth can overflow it. A span whose walk down would come back
     * to a span on the way, which only a forged trace has, meets {@link #CYCLE}, and so does every
     * span above it whose walk goes through it.
     */
    private Map<TraceTree.Span, Object> below() {
      Map<TraceTree.Span, Object> below = new IdentityHashMap<>();
      Set<TraceTree.Span> onTheWay = Collections.newSetFromMap(new IdentityHashMap<>());
      for (TraceTree.Span start : spans) {
        if (tag(start) != null || pod(start) == null || below.containsKey(start)) continue;
        Deque<Walk> stack = new ArrayDeque<>();
        stack.push(new Walk(start, children));
        onTheWay.add(start);
        while (!stack.isEmpty()) {
          Walk walk = stack.peek();
          TraceTree.Span child = walk.next();
          if (child == null) {
            stack.pop();
            onTheWay.remove(walk.span);
            below.put(walk.span, walk.met);
            if (!stack.isEmpty()) stack.peek().meet(walk.met);
          } else if (pod(walk.span).equals(pod(child))) {
            Object tag = tag(child);
            if (tag != null) {
              walk.meet(tag);
            } else if (onTheWay.contains(child)) {
              walk.meet(CYCLE);
            } else if (below.containsKey(child)) {
              walk.meet(below.get(child));
            } else {
              stack.push(new Walk(child, children));
              onTheWay.add(child);
            }
          }
        }
      }
      return below;
    }

    /** One span on the way down: its children still to look at, and what they met so far. */
    private static final class Walk {

      private final TraceTree.Span span;
      private final List<TraceTree.Span> children;
      private int next;
      private Object met = NONE;

      Walk(TraceTree.Span span, Map<String, List<TraceTree.Span>> children) {
        this.span = span;
        this.children = children.getOrDefault(span.id(), List.of());
      }

      /** Its next child; null when none is left. */
      TraceTree.Span next() {
        return next < children.size() ? children.get(next++) : null;
      }

      void meet(Object other) {
        if (met == CYCLE || other == CYCLE) {
          met = CYCLE;
        } else if (met == NONE) {
          met = other;
        } else if (other != NONE && met != CONFLICT && !met.equals(other)) {
          met = CONFLICT;
        }
      }
    }

    /** The space of the spans that bear one id, all resolved: theirs, or {@link #UNKNOWN}. */
    private static Object agreed(List<TraceTree.Span> bearers, Map<TraceTree.Span, Object> space) {
      Object agreed = space.get(bearers.getFirst());
      for (TraceTree.Span bearer : bearers) {
        if (!agreed.equals(space.get(bearer))) return UNKNOWN;
      }
      return agreed;
    }
  }
}
