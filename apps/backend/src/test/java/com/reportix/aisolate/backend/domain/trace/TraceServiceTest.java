package com.reportix.aisolate.backend.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.reportix.aisolate.backend.domain.audit.AuditException;
import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.audit.AuditService;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.infrastructure.tracing.JaegerClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * What TraceIntegrationTest cannot reach with its trace store: none, a path smuggled in, what a
 * list reads of each line, and spans forged into a trace in shapes no recorded trace has.
 */
@ExtendWith(OutputCaptureExtension.class)
class TraceServiceTest {

  @Test
  void givenNoTraceStore_whenATraceIsAsked_then404() {
    // Arrange
    TraceService service = new TraceService(null, Optional.empty(), JsonMapper.builder().build());

    // Act / Assert
    assertThatThrownBy(() -> service.get("4bf92f3577b34da6a3ce929d0e0e4736", null))
        .isInstanceOfSatisfying(
            AuditException.class, e -> assertThat(e.getStatus().value()).isEqualTo(404));
  }

  @Test
  void givenAPageOfTraces_whenListed_thenEachSummaryReadsTheReadablePartAloneNeverAWholeLine() {
    // Arrange: a gateway's answer line, whose sealed answer can pass a megabyte
    JsonMapper json = JsonMapper.builder().build();
    AuditRepository.Row answer =
        new AuditRepository.Row(7, Instant.EPOCH, columns(), "p", "h", null);
    AuditService audit =
        new AuditService(
            null,
            new AuditProperties("key", 8085, 84, null, ""),
            new AuditProperties.Gateway(1_048_576, 1_048_576),
            null) {
          @Override
          public Page traces(
              String space,
              List<String> spaces,
              String airlock,
              String version,
              String from,
              String to,
              String cursor,
              int limit) {
            return new Page(List.of(answer), null);
          }

          @Override
          public Map<Long, String> bodies(List<Long> ids) {
            throw new AssertionError("a whole line was read for a summary");
          }

          @Override
          public Map<Long, String> readable(List<Long> ids) {
            return Map.of(7L, "{\"model\":{\"name\":\"qwen3:8b\"},\"status\":200}");
          }
        };
    TraceService service =
        new TraceService(audit, Optional.of(new JaegerClient("http://localhost:1", json)), json);

    // Act
    TraceService.Page page = service.list(null, null, null, null, null, null, null, 50);

    // Assert
    assertThat(page.traces())
        .singleElement()
        .satisfies(summary -> {
          assertThat(summary.model()).isEqualTo("qwen3:8b");
          assertThat(summary.status()).isEqualTo(200);
        });
  }

  /** The trace id of every trace below. */
  private static final String TRACE_ID = "d8d28384dc929754bbc0261b191068f0";

  /**
   * What every trace below starts from: an exchange of planning, in its pod's process p1, that
   * borrowed a tool of hr-acme, whose lending pod is p2 and its tool server p3.
   */
  private static final List<TraceTree.Span> JOINED =
      List.of(
          span("exchange", null, "exchange planning/workforce-cost", "p1", "planning"),
          span("tool", "exchange", "tool hr-contracts/read_contract_terms", "p1", "planning"),
          span("lending", "tool", "lending hr-acme/hr-contracts", "p2", "hr-acme"),
          span("mcp", "lending", "http POST /mcp", "p3", null));

  /**
   * A forged join: spans of a pod of a third space under the trace id, each where that pod could
   * put one, and a line of its own naming the trace, as any pod may write. Each caller is shown the
   * spans of the spaces it reads alone: the forger, through its own line, its pod's spans alone.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "planning | exchange planning/workforce-cost;tool hr-contracts/read_contract_terms",
        "planning;hr-acme | exchange planning/workforce-cost;tool hr-contracts/read_contract_terms;"
            + "lending hr-acme/hr-contracts;http POST /mcp",
        // The loop is other's too, but no root reaches it; the namesake's child is of no one space
        "other | forged grafted;forged grafted child;forged grafted grandchild;forged orphan;"
            + "forged orphan child;forged namesake"
      })
  void givenSpansOfAThirdSpaceUnderATraceId_whenRead_thenShownToThatSpaceAlone(
      String read, String shown) {
    // Arrange: other's pod is p9, its tool server p8, which tags nothing
    List<TraceTree.Span> spans = new ArrayList<>(JOINED);
    spans.addAll(
        List.of(
            // Under a span of planning: left out by its own tag, whatever its parent
            span("grafted", "tool", "forged grafted", "p9", "other"),
            // Untagged, of a process that tags nothing: of other, as its parent is
            span("grafted-child", "grafted", "forged grafted child", "p8", null),
            span("grafted-grandchild", "grafted-child", "forged grafted grandchild", "p8", null),
            // Its parent is not in the trace: a root, as every orphan is
            span("orphan", "not-in-the-trace", "forged orphan", "p9", "other"),
            span("orphan-child", "orphan", "forged orphan child", "p9", null),
            // The id of planning's exchange span again: its untagged child could be either's
            span("exchange", null, "forged namesake", "p9", "other"),
            span("namesake-child", "exchange", "forged namesake child", "p8", null),
            // A cycle: no root reaches it, and a walk up from either span never ends
            span("loop-a", "loop-b", "forged loop a", "p9", "other"),
            span("loop-b", "loop-a", "forged loop b", "p8", null)));
    TraceService service = service(spans);

    // Act
    TraceService.Trace trace = service.get(TRACE_ID, List.of(read.split(";")));

    // Assert
    assertThat(trace.spansStatus()).isEqualTo("held");
    assertThat(names(trace.steps())).containsExactly(shown.split(";"));
  }

  /**
   * Guards the cost of a trace at JaegerClient's cap: 1999 untagged spans of one process in a chain
   * over the one tagged span at its foot, the shape on which a walk down from each span grew with
   * the square of the spans and a tree built by recursion overflowed. Placed in their spaces and
   * refused for its depth in well under a second; the bound is generous, so that a slow machine
   * never fails it.
   */
  @Test
  void givenAChainOfAsManySpansAsTheBackendReads_whenRead_thenPlacedAndRefusedWithinTwoSeconds() {
    // Arrange
    List<TraceTree.Span> spans = new ArrayList<>();
    for (int i = 0; i < 1999; i++) {
      spans.add(span("c" + i, i == 0 ? null : "c" + (i - 1), "chain " + i, "p1", null));
    }
    spans.add(span("foot", "c1998", "exchange planning/workforce-cost", "p1", "planning"));
    TraceService service = service(spans);

    // Act
    long began = System.nanoTime();
    TraceService.Trace trace = service.get(TRACE_ID, List.of("planning"));
    Duration took = Duration.ofNanos(System.nanoTime() - began);

    // Assert: its 2000 levels pass the depth cap
    assertThat(took).isLessThan(Duration.ofSeconds(2));
    assertThat(trace.spansStatus()).isEqualTo("gone");
    assertThat(trace.steps()).isNull();
  }

  /**
   * The page answers a kept tree of 200 levels at most, and reads a deeper one as gone, as a trace
   * over the span cap is: deeper, its JSON would pass the nesting the serializer writes, after the
   * 200 was sent. Counted on the tree of the spans the caller is shown: planning's chain, with
   * other's spans below it when there are, as a lent call's sit under the borrowing tool span.
   */
  @ParameterizedTest
  @CsvSource({
    "200, 0, planning, held, 200",
    "201, 0, planning, gone, 0",
    // The 300 levels are planning's 200 and other's 100: planning keeps its own 200
    "200, 100, planning, held, 200",
    "200, 100, planning;other, gone, 0"
  })
  void givenAKeptChainOfSomeDepth_whenRead_thenHeldUpToTwoHundredLevelsAndGoneBeyond(
      int planning, int other, String read, String spansStatus, int depth) {
    // Arrange
    List<TraceTree.Span> spans = new ArrayList<>();
    for (int i = 0; i < planning + other; i++) {
      boolean own = i < planning;
      spans.add(
          span(
              "d" + i,
              i == 0 ? null : "d" + (i - 1),
              "step " + i,
              own ? "p1" : "p9",
              own ? "planning" : "other"));
    }
    TraceService service = service(spans);

    // Act
    TraceService.Trace trace = service.get(TRACE_ID, List.of(read.split(";")));

    // Assert
    assertThat(trace.spansStatus()).isEqualTo(spansStatus);
    assertThat(trace.steps() == null ? 0 : depth(trace.steps())).isEqualTo(depth);
  }

  /**
   * The page refuses a trace deeper than its levels whole, and says so as the store's other caps
   * are: a trace none of whose spans is the caller's, however deep, is not a refusal, and is not
   * logged. The two rows differ in the spans' space alone.
   */
  @ParameterizedTest
  @CsvSource({"201, planning, 1", "201, other, 0"})
  void givenATraceThePageCannotShow_whenRead_thenGoneAndAWarningOnlyForTheDepthCap(
      int chain, String spanSpace, int warnings, CapturedOutput output) {
    // Arrange: read as planning, so a chain of other's spans is none of the caller's
    List<TraceTree.Span> spans = new ArrayList<>();
    for (int i = 0; i < chain; i++) {
      spans.add(span("d" + i, i == 0 ? null : "d" + (i - 1), "step " + i, "p1", spanSpace));
    }
    TraceService service = service(spans);

    // Act
    TraceService.Trace trace = service.get(TRACE_ID, List.of("planning"));

    // Assert
    assertThat(trace.spansStatus()).isEqualTo("gone");
    assertThat(
            output
                .getAll()
                .lines()
                .filter(line ->
                    line.contains(
                        "trace "
                            + TRACE_ID
                            + ": its spans nest deeper than the 200 levels the page shows:"
                            + " shown as gone")))
        .hasSize(warnings);
  }

  /** The levels of a tree whose roots each have one child at most, as a chain's has. */
  private static int depth(List<TraceTree.Step> steps) {
    int depth = 0;
    for (List<TraceTree.Step> level = steps;
        !level.isEmpty();
        level = level.getFirst().children()) {
      depth++;
    }
    return depth;
  }

  private static TraceTree.Span span(
      String id, String parent, String name, String process, String space) {
    Map<String, Object> tags = space == null ? Map.of() : Map.of("aisolate.space", space);
    String instance = process == null ? null : "instance-" + process;
    return new TraceTree.Span(
        id, parent, name, "aisolate-airlock", process, instance, 1_000, 50, tags);
  }

  private static List<String> names(List<TraceTree.Step> steps) {
    List<String> names = new ArrayList<>();
    for (TraceTree.Step step : steps) {
      names.add(step.name());
      names.addAll(names(step.children()));
    }
    return names;
  }

  /**
   * The trace's lines, newest first: the borrowing exchange's in planning, the lent call's in
   * hr-acme, and one a pod of other wrote under the same trace id, as any pod may.
   */
  private static final List<AuditRepository.Row> LINES =
      List.of(
          line(3, "planning", "workforce-cost", "exchange"),
          line(2, "hr-acme", "hr-contracts", "tool_call"),
          line(1, "other", "forger", "tool_call"));

  private static AuditRepository.Row line(long id, String space, String airlock, String event) {
    AuditLine.Columns c = columns();
    return new AuditRepository.Row(
        id,
        Instant.EPOCH,
        new AuditLine.Columns(
            c.ts(),
            space,
            airlock,
            c.version(),
            c.revision(),
            event,
            TRACE_ID,
            c.user(),
            c.client(),
            "answered",
            c.reason(),
            c.keyId(),
            c.textMode(),
            c.sourced(),
            c.computed(),
            c.unsourced(),
            c.mismatch(),
            c.inputTokens(),
            c.outputTokens(),
            c.durationMs(),
            c.modelId()),
        "p",
        "h",
        "{}");
  }

  /** A service over a store that holds these spans and an audit trail of {@link #LINES}. */
  private static TraceService service(List<TraceTree.Span> spans) {
    JsonMapper json = JsonMapper.builder().build();
    AuditService audit =
        new AuditService(
            null,
            new AuditProperties("key", 8085, 84, null, ""),
            new AuditProperties.Gateway(1_048_576, 1_048_576),
            null) {
          @Override
          public Page list(
              String space,
              List<String> spaces,
              String airlock,
              String version,
              String user,
              String outcome,
              String traceId,
              String keyId,
              String search,
              String from,
              String to,
              String cursor,
              int limit) {
            return new Page(
                LINES.stream()
                    .filter(l -> spaces == null || spaces.contains(l.columns().space()))
                    .toList(),
                null);
          }

          @Override
          public AuditRepository.Row find(long id) {
            return LINES.stream().filter(l -> l.id() == id).findFirst().orElseThrow();
          }
        };
    JaegerClient store =
        new JaegerClient("http://localhost:1", json) {
          @Override
          public Optional<List<TraceTree.Span>> spans(String traceId) {
            return Optional.of(spans);
          }
        };
    return new TraceService(audit, Optional.of(store), json);
  }

  private static AuditLine.Columns columns() {
    return new AuditLine.Columns(
        Instant.EPOCH,
        "hr",
        "models",
        "v1",
        null,
        AuditLine.GATEWAY_ANSWER,
        "4bf92f3577b34da6a3ce929d0e0e4736",
        "u-1",
        "reporting",
        "answered",
        null,
        "pk_00000000000000a1",
        "sealed",
        null,
        null,
        null,
        null,
        214,
        38,
        1657L,
        "qwen");
  }

  @Test
  void givenATraceIdThatIsNotOne_whenAsked_then404BeforeTheStoreIsCalled() {
    // Arrange
    JsonMapper json = JsonMapper.builder().build();
    TraceService service =
        new TraceService(null, Optional.of(new JaegerClient("http://localhost:1", json)), json);

    // Act / Assert
    assertThatThrownBy(() -> service.get("../../api/services", null))
        .isInstanceOfSatisfying(
            AuditException.class, e -> assertThat(e.getMessage()).isEqualTo("unknown trace"));
  }
}
