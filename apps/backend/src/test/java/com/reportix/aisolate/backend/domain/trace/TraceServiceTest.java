package com.reportix.aisolate.backend.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.reportix.aisolate.backend.domain.audit.AuditException;
import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.audit.AuditService;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.infrastructure.tracing.JaegerClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * What TraceIntegrationTest cannot reach with its trace store: none, a path smuggled in, what a
 * list reads of each line, and spans forged into a trace in shapes no recorded trace has.
 */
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
   * put one. The callers read planning, or planning and hr-acme, never {@code other}.
   */
  @ParameterizedTest
  @ValueSource(strings = {"planning", "planning,hr-acme"})
  void givenSpansOfAThirdSpaceUnderATraceId_whenRead_thenNeverShown(String read) {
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
            // Untagged in other's pod: of other, as its pod is
            span("orphan-child", "orphan", "forged orphan child", "p9", null),
            // The id of planning's exchange span again: its untagged child could be either's
            span("exchange", null, "forged namesake", "p9", "other"),
            span("namesake-child", "exchange", "forged namesake child", "p8", null),
            // A cycle: no root reaches it, and a walk up from either span never ends
            span("loop-a", "loop-b", "forged loop a", "p9", "other"),
            span("loop-b", "loop-a", "forged loop b", "p8", null)));
    TraceService service = service(spans);

    // Act
    TraceService.Trace trace = service.get(TRACE_ID, List.of(read.split(",")));

    // Assert: planning's spans are shown, so the absence of the forged ones is no empty tree's
    assertThat(trace.spansStatus()).isEqualTo("held");
    assertThat(names(trace.steps()))
        .contains("exchange planning/workforce-cost")
        .noneMatch(n -> n.startsWith("forged"));
  }

  /**
   * A span that neither its pod nor an ancestor places in a space, in a trace of two: an orphan of
   * a process that tags nothing. It is shown only to who reads every space of the trace.
   */
  @ParameterizedTest
  @CsvSource({"planning, false", "hr-acme, false", "planning;hr-acme, true", ", true"})
  void givenASpanNothingPlacesInASpace_whenRead_thenShownOnlyToWhoReadsEverySpaceOfTheTrace(
      String read, boolean shown) {
    // Arrange
    List<TraceTree.Span> spans = new ArrayList<>(JOINED);
    spans.add(span("stray", "not-in-the-trace", "stray http post", "p4", null));
    TraceService service = service(spans);

    // Act
    TraceService.Trace trace =
        service.get(TRACE_ID, read == null ? null : List.of(read.split(";")));

    // Assert: a span of a space the caller reads is shown, so the tree is not empty for nothing
    List<String> names = names(trace.steps());
    assertThat(names)
        .containsAnyOf("exchange planning/workforce-cost", "lending hr-acme/hr-contracts");
    assertThat(names.contains("stray http post")).isEqualTo(shown);
  }

  /**
   * A process whose spans name two spaces is no one pod of one space: its untagged spans are shown
   * only to who reads both. Its untagged span sits under planning's exchange, so an ancestor would
   * place it in planning: its process comes first.
   */
  @ParameterizedTest
  @CsvSource({"planning, false", "hr-acme, false", "planning;hr-acme, true", ", true"})
  void givenAProcessTaggedWithTwoSpaces_whenRead_thenItsUntaggedSpansShownOnlyToWhoReadsBoth(
      String read, boolean shown) {
    // Arrange
    List<TraceTree.Span> spans = new ArrayList<>(JOINED);
    spans.addAll(
        List.of(
            span("mixed-planning", "exchange", "mixed planning", "p5", "planning"),
            span("mixed-hr-acme", "lending", "mixed hr-acme", "p5", "hr-acme"),
            span("mixed-untagged", "exchange", "mixed untagged", "p5", null)));
    TraceService service = service(spans);

    // Act
    TraceService.Trace trace =
        service.get(TRACE_ID, read == null ? null : List.of(read.split(";")));

    // Assert
    List<String> names = names(trace.steps());
    assertThat(names)
        .containsAnyOf("exchange planning/workforce-cost", "lending hr-acme/hr-contracts");
    assertThat(names.contains("mixed untagged")).isEqualTo(shown);
  }

  private static TraceTree.Span span(
      String id, String parent, String name, String process, String space) {
    Map<String, Object> tags = space == null ? Map.of() : Map.of("aisolate.space", space);
    return new TraceTree.Span(id, parent, name, "aisolate-airlock", process, 1_000, 50, tags);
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
   * The trace's lines, newest first: the borrowing exchange's in planning and the lent call's in
   * hr-acme.
   */
  private static final List<AuditRepository.Row> LINES =
      List.of(
          line(3, "planning", "workforce-cost", "exchange"),
          line(2, "hr-acme", "hr-contracts", "tool_call"));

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
