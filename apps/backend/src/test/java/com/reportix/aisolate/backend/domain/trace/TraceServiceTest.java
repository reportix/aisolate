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

  /**
   * A forged join: spans tagged {@code other} under the trace id of an exchange of planning that
   * borrows from hr-acme, each where a pod of a third space could put one. The callers read
   * planning, or planning and hr-acme, never {@code other}.
   */
  @ParameterizedTest
  @ValueSource(strings = {"planning", "planning,hr-acme"})
  void givenSpansOfAThirdSpaceUnderATraceId_whenRead_thenNeverShown(String read) {
    // Arrange
    String traceId = "d8d28384dc929754bbc0261b191068f0";
    List<TraceTree.Span> spans =
        List.of(
            span("exchange", null, "exchange planning/workforce-cost", "planning"),
            span("tool", "exchange", "tool hr-contracts/read_contract_terms", "planning"),
            span("lending", "tool", "lending hr-acme/hr-contracts", "hr-acme"),
            span("mcp", "lending", "http POST /mcp", null),
            // Under a span of planning: dropped by its own tag, whatever its parent
            span("grafted", "tool", "forged grafted", "other"),
            // Untagged under it: of other too, as its nearest tagged ancestor is
            span("grafted-child", "grafted", "forged grafted child", null),
            span("grafted-grandchild", "grafted-child", "forged grafted grandchild", null),
            // Its parent is not in the trace: a root, as every orphan is
            span("orphan", "not-in-the-trace", "forged orphan", "other"),
            span("orphan-child", "orphan", "forged orphan child", null),
            // The id of planning's exchange span again: its untagged children could be either's
            span("exchange", null, "forged namesake", "other"),
            span("namesake-child", "exchange", "forged namesake child", null),
            // A cycle: no root reaches it, and a walk up from either span never ends
            span("loop-a", "loop-b", "forged loop a", "other"),
            span("loop-b", "loop-a", "forged loop b", null));
    TraceService service = service(spans, exchangeLine(traceId));

    // Act
    TraceService.Trace trace = service.get(traceId, List.of(read.split(",")));

    // Assert: planning's spans are shown, so the absence of the forged ones is no empty tree's
    assertThat(trace.spansStatus()).isEqualTo("held");
    List<String> shown = names(trace.steps());
    assertThat(shown)
        .contains("exchange planning/workforce-cost")
        .noneMatch(n -> n.startsWith("forged"));
  }

  private static TraceTree.Span span(String id, String parent, String name, String space) {
    Map<String, Object> tags = space == null ? Map.of() : Map.of("aisolate.space", space);
    return new TraceTree.Span(id, parent, name, "aisolate-airlock", 1_000, 50, tags);
  }

  private static List<String> names(List<TraceTree.Step> steps) {
    List<String> names = new ArrayList<>();
    for (TraceTree.Step step : steps) {
      names.add(step.name());
      names.addAll(names(step.children()));
    }
    return names;
  }

  /** The borrowing exchange's line, the one line of the trace every caller here reads. */
  private static AuditRepository.Row exchangeLine(String traceId) {
    AuditLine.Columns c = columns();
    return new AuditRepository.Row(
        3,
        Instant.EPOCH,
        new AuditLine.Columns(
            c.ts(),
            "planning",
            "workforce-cost",
            c.version(),
            c.revision(),
            "exchange",
            traceId,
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

  /** A service over a store that holds these spans and an audit trail of this one line. */
  private static TraceService service(List<TraceTree.Span> spans, AuditRepository.Row line) {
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
            boolean read = spaces == null || spaces.contains(line.columns().space());
            return new Page(read ? List.of(line) : List.of(), null);
          }

          @Override
          public AuditRepository.Row find(long id) {
            return line;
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
