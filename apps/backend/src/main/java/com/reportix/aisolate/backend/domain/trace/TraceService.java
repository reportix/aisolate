package com.reportix.aisolate.backend.domain.trace;

import com.reportix.aisolate.backend.domain.audit.AuditException;
import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.audit.AuditService;
import com.reportix.aisolate.backend.infrastructure.tracing.JaegerClient;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * Monitoring's traces (docs/observability.md): the list is the audit trail's exchanges, scoped as
 * the audit is; a trace is its audit line and the spans the trace store holds for it, of the spaces
 * the caller reads. Without a trace store every call is 404, as if the endpoints did not exist.
 *
 * <p>A gateway call is one trace with two lines, its request line and, when the call ended, its
 * answer line: listed once, as its answer line, or as its request line with {@link #NO_ANSWER}
 * while no answer line is stored; read as its request line with its answer line beside it.
 *
 * <p>A lent call joins the borrowing exchange's trace: one trace id then names the exchange's line,
 * in the borrowing space, and a line per lent call, in the lending space, and holds the spans of
 * both airlocks' pods. Each caller is shown the lines and the spans of the spaces it reads, and
 * nothing of the others. A span's space is its own tag's, else its process's, else its parent's
 * ({@link #shown}): the pod boundary is a process boundary, and a span with no tag is its pod's,
 * not that of the span above it, which may be another pod's. A span nothing places in a space is
 * shown only to who reads every space of the trace.
 */
@Service
public class TraceService {

  /** The exchange span's trace id; nothing else reaches the trace store's path. */
  private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");

  /**
   * The lines read for one trace. An exchange leaves its own and one per lent call, three at most
   * as its tool calls are; a gateway call leaves two. Eight leaves room above both.
   */
  private static final int LINES = 8;

  /** The line of a question at the chat, which stands for its trace. */
  private static final String EXCHANGE = "exchange";

  /** Whose span it is: an airlock pod tags its own (docs/observability.md), its HTTP span aside. */
  private static final String SPACE = "aisolate.space";

  /** The space of a span nothing places in one: compared by identity, so no tag can be it. */
  private static final Object UNKNOWN = new Object();

  /**
   * The outcome of a gateway call whose answer line is not stored: its pod stopped mid-call, or the
   * call has not ended yet.
   */
  public static final String NO_ANSWER = "no_answer";

  private final AuditService audit;
  private final Optional<JaegerClient> store;
  private final JsonMapper json;

  public TraceService(AuditService audit, Optional<JaegerClient> store, JsonMapper json) {
    this.audit = audit;
    this.store = store;
    this.json = json;
  }

  /**
   * @param event the line that stands for the trace: an exchange's or a refusal's; of a gateway
   *     call, its answer line, or its request line while no answer line is stored
   * @param outcome the line's; {@link #NO_ANSWER} on a gateway's request line
   * @param model the main LLM's name, or the gateway's model's; null on a refusal
   * @param modelCalls every model request of the exchange, failed ones included; null on a
   *     gateway's lines, which make one
   * @param status the HTTP status a gateway's caller got, on its answer line; null otherwise
   */
  public record Summary(
      AuditRepository.Row event,
      String outcome,
      String model,
      Integer modelCalls,
      Integer toolCalls,
      Integer status) {}

  public record Page(List<Summary> traces, String nextCursor) {}

  /**
   * @param spaces the only spaces to list, a developer's; null for every space
   */
  public Page list(
      String space,
      List<String> spaces,
      String airlock,
      String version,
      String from,
      String to,
      String cursor,
      int limit) {
    store();
    AuditService.Page page = audit.traces(space, spaces, airlock, version, from, to, cursor, limit);
    // Each summary reads readable fields alone: a gateway's sealed part can pass a megabyte
    Map<Long, String> bodies =
        audit.readable(page.events().stream().map(AuditRepository.Row::id).toList());
    return new Page(
        page.events().stream().map(row -> summary(row, bodies.get(row.id()))).toList(),
        page.nextCursor());
  }

  /**
   * @param event its line: of a gateway call, its request line; of a joined trace, the exchange's,
   *     or for a caller who reads the lending space alone, its newest lent call's
   * @param answer a gateway call's answer line; null when none is stored, and on any other trace
   * @param spansStatus {@code held}; {@code gone} when the store no longer holds the trace, or
   *     holds no span of it the caller is shown; {@code unavailable} when it did not answer
   * @param steps the span tree of the spans the caller is shown; null unless held
   */
  public record Trace(
      AuditRepository.Row event,
      AuditRepository.Row answer,
      String spansStatus,
      List<TraceTree.Step> steps) {}

  /**
   * @param spaces the only spaces whose traces the caller reads; null for every space
   * @throws AuditException 404 for a trace no audit line of those spaces names
   */
  public Trace get(String traceId, List<String> spaces) {
    JaegerClient jaeger = store();
    if (!TRACE_ID.matcher(traceId).matches()) throw unknown();
    // A pod gives each request a trace of its own, which a lent call joins: newest first, and of
    // the spaces the caller reads alone.
    List<AuditRepository.Row> lines =
        audit
            .list(
                null, spaces, null, null, null, null, traceId, null, null, null, null, null, LINES)
            .events();
    if (lines.isEmpty()) throw unknown();
    // The question stands for its trace, whichever pod's line arrived last
    AuditRepository.Row listed =
        lines.stream()
            .filter(line -> EXCHANGE.equals(line.columns().event()))
            .findFirst()
            .or(() -> lines.stream().filter(TraceService::isRequest).findFirst())
            .orElse(lines.getFirst());
    AuditRepository.Row answered =
        isRequest(listed)
            ? lines.stream().filter(line -> isAnswerTo(line, listed)).findFirst().orElse(null)
            : null;
    AuditRepository.Row event = audit.find(listed.id());
    AuditRepository.Row answer = answered == null ? null : audit.find(answered.id());
    List<TraceTree.Span> spans;
    try {
      spans = jaeger.spans(traceId).orElse(null);
    } catch (JaegerClient.UnavailableException e) {
      return new Trace(event, answer, "unavailable", null);
    }
    if (spans == null) return new Trace(event, answer, "gone", null);
    List<TraceTree.Step> steps = TraceTree.of(shown(spans, spaces));
    // None of it is the caller's: a line naming another space's trace id gets no span of it
    if (steps.isEmpty()) return new Trace(event, answer, "gone", null);
    return new Trace(event, answer, "held", steps);
  }

  /**
   * The spans of the spaces the caller reads. A span's space is the first of:
   *
   * <ol>
   *   <li>its own {@code aisolate.space};
   *   <li>else the one space its process tagged its spans with in this trace. The pod boundary is a
   *       process boundary: one process is one pod, and so one airlock of one space. An airlock
   *       pod's HTTP server span carries no tag, and must not take the space of a span of another
   *       pod above it: the borrowing tool span above the lending entry's, nothing above the
   *       borrowing exchange's;
   *   <li>else its parent's space, as resolved: the tool server's process tags nothing, and its
   *       spans are of the airlock pod that called it.
   * </ol>
   *
   * <p>A span still without a space fails closed, and so does an untagged span of a process that
   * tagged two spaces: it is shown only to a caller who reads every space present in the trace. A
   * trace of one space is shown to its readers as it always was. A span whose parent is left out is
   * a root of the tree ({@link TraceTree#of}).
   *
   * @param spaces the spaces the caller reads; null for every space
   */
  private static List<TraceTree.Span> shown(List<TraceTree.Span> spans, List<String> spaces) {
    if (spaces == null) return spans;
    Set<Object> present = new HashSet<>();
    for (TraceTree.Span span : spans) {
      Object tag = span.tags().get(SPACE);
      if (tag != null) present.add(tag);
    }
    boolean readsAll = spaces.containsAll(present);
    Map<TraceTree.Span, Object> space = spaces(spans);
    return spans.stream()
        .filter(span -> {
          Object of = space.get(span);
          return of == UNKNOWN ? readsAll : spaces.contains(of);
        })
        .toList();
  }

  /**
   * Each span's space as {@link #shown} tells it, {@link #UNKNOWN} when nothing tells it; each span
   * by identity, as a record's hash would read all its attributes.
   *
   * <p>Resolved from the spans that need no parent downwards, never by walking up from a span: a
   * forged trace's cycle then ends, as no root reaches it, and a span under an id that two spans
   * bear waits for both, and is {@link #UNKNOWN} unless they agree.
   */
  private static Map<TraceTree.Span, Object> spaces(List<TraceTree.Span> spans) {
    Map<String, Set<Object>> byProcess = new HashMap<>();
    Map<String, List<TraceTree.Span>> byId = new HashMap<>();
    Map<String, List<TraceTree.Span>> children = new HashMap<>();
    for (TraceTree.Span span : spans) {
      Object tag = span.tags().get(SPACE);
      if (tag != null && span.process() != null) {
        byProcess.computeIfAbsent(span.process(), p -> new HashSet<>()).add(tag);
      }
      byId.computeIfAbsent(span.id(), id -> new ArrayList<>()).add(span);
      if (span.parentId() != null) {
        children.computeIfAbsent(span.parentId(), id -> new ArrayList<>()).add(span);
      }
    }
    Map<TraceTree.Span, Object> space = new IdentityHashMap<>();
    Deque<TraceTree.Span> resolved = new ArrayDeque<>();
    for (TraceTree.Span span : spans) {
      Object of = ownSpace(span, byProcess, byId);
      if (of != null) {
        space.put(span, of);
        resolved.add(span);
      }
    }
    while (!resolved.isEmpty()) {
      for (TraceTree.Span child : children.getOrDefault(resolved.poll().id(), List.of())) {
        if (space.containsKey(child)) continue;
        Object of = parentSpace(byId.get(child.parentId()), space);
        if (of != null) {
          space.put(child, of);
          resolved.add(child);
        }
      }
    }
    // Under a cycle, which only a forged trace has
    for (TraceTree.Span span : spans) space.putIfAbsent(span, UNKNOWN);
    return space;
  }

  /**
   * What the span itself, or its process, says of its space; {@link #UNKNOWN} when neither says and
   * no parent can; null when its parent's decides.
   */
  private static Object ownSpace(
      TraceTree.Span span,
      Map<String, Set<Object>> byProcess,
      Map<String, List<TraceTree.Span>> byId) {
    Object tag = span.tags().get(SPACE);
    if (tag != null) return tag;
    Set<Object> ofProcess =
        span.process() == null ? Set.of() : byProcess.getOrDefault(span.process(), Set.of());
    if (ofProcess.size() == 1) return ofProcess.iterator().next();
    // Two spaces' spans in one process: no one pod, so no one space
    if (ofProcess.size() > 1) return UNKNOWN;
    if (span.parentId() == null || !byId.containsKey(span.parentId())) return UNKNOWN;
    return null;
  }

  /**
   * The space of the spans that bear a parent id: theirs when they agree, {@link #UNKNOWN} when
   * not; null while one of them is not resolved.
   */
  private static Object parentSpace(
      List<TraceTree.Span> parents, Map<TraceTree.Span, Object> space) {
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

  private static boolean isRequest(AuditRepository.Row line) {
    return AuditLine.GATEWAY_REQUEST.equals(line.columns().event());
  }

  /** The answer line of that request line: written by the pod of the same version. */
  private static boolean isAnswerTo(AuditRepository.Row line, AuditRepository.Row request) {
    AuditLine.Columns c = line.columns();
    AuditLine.Columns r = request.columns();
    return AuditLine.GATEWAY_ANSWER.equals(c.event())
        && c.space().equals(r.space())
        && c.airlock().equals(r.airlock())
        && Objects.equals(c.version(), r.version());
  }

  private JaegerClient store() {
    return store.orElseThrow(
        () -> new AuditException(HttpStatus.NOT_FOUND, "no trace store is connected"));
  }

  private static AuditException unknown() {
    return new AuditException(HttpStatus.NOT_FOUND, "unknown trace");
  }

  /**
   * @param body the line's readable part, as {@link AuditService#readable} gives it
   */
  private Summary summary(AuditRepository.Row row, String body) {
    // The body was parsed when it was stored.
    JsonNode line = body == null ? MissingNode.getInstance() : json.readTree(body);
    JsonNode model = line.path("model");
    JsonNode tools = line.path("tools");
    JsonNode status = line.path("status");
    // Listed as itself, a request line has no answer line stored (AuditService#traces).
    return new Summary(
        row,
        isRequest(row) ? NO_ANSWER : row.columns().outcome(),
        model.path("name").isString() ? model.path("name").asString() : null,
        model.path("calls").isIntegralNumber() ? model.path("calls").asInt() : null,
        tools.isArray() ? tools.size() : null,
        AuditLine.GATEWAY_ANSWER.equals(row.columns().event()) && status.isIntegralNumber()
            ? status.asInt()
            : null);
  }
}
