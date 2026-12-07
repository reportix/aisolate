package com.reportix.aisolate.backend.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TraceTreeTest {

  @ParameterizedTest
  @CsvSource({
    "http post /v1/spaces/{spaceId}/airlocks/{airlockId}/chat, , http",
    "exchange hr-space/hr, , exchange",
    // A client's request at an airlock's door: the root its admission and its tool call nest under
    "door hr/x, , door",
    // A lent call at the lending airlock's pod: the root its spans nest under in a joined trace
    "lending hr-acme/hr-contracts, , lending",
    // The borrowing exchange's lists of its lending airlocks' tools
    "borrowed tools, , borrowed",
    "admission, , admission",
    "Read HR documents, aisolate.handler, handler",
    "Remember the conversation, aisolate.handler, handler",
    "Check the totals, aisolate.verdict, verifier",
    "embedding, , embedding",
    "chat granite4.1:8b, , model",
    "tool read_records, , tool",
    "http post /mcp, , mcp",
    "governed query read_records, , query",
    "sql hr, , sql",
    "spring_ai chat_client, , other"
  })
  void givenASpan_whenItsKindIsRead_thenTheStepTheRuntimeContractNames(
      String name, String attribute, String kind) {
    // Arrange
    Map<String, Object> tags = attribute == null ? Map.of() : Map.of(attribute, "x");

    // Act
    String read = TraceTree.kind(name, tags);

    // Assert
    assertThat(read).isEqualTo(kind);
  }

  @Test
  void givenSpansOutOfOrder_whenTreeBuilt_thenChildrenUnderParentsByStartAndTimedFromTheFirst() {
    // Arrange
    List<TraceTree.Span> spans =
        List.of(
            span("sql", "query", "sql hr", 1_400, Map.of()),
            span("tool", "exchange", "tool read_records", 1_200, Map.of("aisolate.rows", 1L)),
            span("chat", "exchange", "chat granite4.1:8b", 1_100, Map.of()),
            span("exchange", null, "exchange hr/v1", 1_000, Map.of("aisolate.space", "hr")),
            span("query", "tool", "governed query read_records", 1_300, Map.of()),
            span("orphan", "not-in-the-trace", "http post", 1_500, Map.of()));

    // Act
    List<TraceTree.Step> roots = TraceTree.of(spans).orElseThrow();

    // Assert
    assertThat(roots).extracting(TraceTree.Step::id).containsExactly("exchange", "orphan");
    TraceTree.Step exchange = roots.getFirst();
    assertThat(exchange.startUs()).isZero();
    assertThat(exchange.children()).extracting(TraceTree.Step::id).containsExactly("chat", "tool");
    TraceTree.Step tool = exchange.children().get(1);
    assertThat(tool.startUs()).isEqualTo(200);
    assertThat(tool.attributes()).containsEntry("aisolate.rows", 1L);
    assertThat(tool.children().getFirst().children())
        .extracting(TraceTree.Step::kind)
        .containsExactly("sql");
  }

  /**
   * Two spans of one id, the second naming that id as its parent, as a forged trace may hold them:
   * the second is the first's child, and so its own, without end were each span not placed once.
   */
  @Test
  void givenASpanUnderAnIdItBearsItself_whenTreeBuilt_thenEachSpanPlacedOnce() {
    // Arrange
    List<TraceTree.Span> spans =
        List.of(
            span("x", null, "exchange hr/v1", 1_000, Map.of()),
            span("x", "x", "forged", 1_100, Map.of()));

    // Act
    List<TraceTree.Step> roots = TraceTree.of(spans).orElseThrow();

    // Assert
    assertThat(roots).extracting(TraceTree.Step::name).containsExactly("exchange hr/v1");
    assertThat(roots.getFirst().children())
        .singleElement()
        .satisfies(forged -> {
          assertThat(forged.name()).isEqualTo("forged");
          assertThat(forged.children()).isEmpty();
        });
  }

  /**
   * A chain of spans, each under the one before: built up to 200 levels, and refused beyond, the
   * deepest trace the backend reads (JaegerClient's cap of 2000 spans) included. Built on a small
   * stack, so a build that took a frame per level would fail here whatever the JVM's default stack
   * size.
   */
  @ParameterizedTest
  @CsvSource({"200, 200", "201, 0", "2000, 0"})
  void givenAChainOfSomeDepth_whenTreeBuilt_thenBuiltUpToTwoHundredLevelsAndRefusedBeyond(
      int spanCount, int depth) throws InterruptedException {
    // Arrange
    List<TraceTree.Span> spans = new ArrayList<>();
    for (int i = 0; i < spanCount; i++) {
      spans.add(span("s" + i, i == 0 ? null : "s" + (i - 1), "step " + i, i, Map.of()));
    }
    AtomicReference<Optional<List<TraceTree.Step>>> built = new AtomicReference<>();
    AtomicReference<Throwable> failed = new AtomicReference<>();
    Thread thread =
        new Thread(
            null,
            () -> {
              try {
                built.set(TraceTree.of(spans));
              } catch (StackOverflowError e) {
                failed.set(e);
              }
            },
            "deep-trace",
            64 * 1024);

    // Act
    thread.start();
    thread.join();

    // Assert: one root, and each span one level below the one before; nothing beyond the cap
    assertThat(failed.get()).isNull();
    int levels = 0;
    for (List<TraceTree.Step> level = built.get().orElse(List.of());
        !level.isEmpty();
        level = level.getFirst().children()) {
      assertThat(level).hasSize(1);
      levels++;
    }
    assertThat(levels).isEqualTo(depth);
    assertThat(built.get().isPresent()).isEqualTo(depth > 0);
  }

  @Test
  void givenAFailedSpan_whenTreeBuilt_thenItsErrorTypeAndNoDescriptionOrBookkeeping() {
    // Arrange
    Map<String, Object> tags =
        Map.of(
            "error", true,
            "error.type", "java.net.ConnectException",
            "otel.status_description", "Connection refused: ollama:11434",
            "exception.message", "Connection refused",
            "aisolate.airlock", "hr",
            "gen_ai.request.model", "granite4.1:8b");

    // Act
    TraceTree.Step step =
        TraceTree.of(List.of(span("chat", null, "chat granite", 0, tags))).orElseThrow().getFirst();

    // Assert
    assertThat(step.error()).isTrue();
    assertThat(step.errorType()).isEqualTo("java.net.ConnectException");
    assertThat(step.attributes()).containsOnlyKeys("gen_ai.request.model");
  }

  private static TraceTree.Span span(
      String id, String parent, String name, long start, Map<String, Object> tags) {
    return new TraceTree.Span(
        id, parent, name, "aisolate-airlock", "p1", "instance-p1", start, 50, tags);
  }
}
