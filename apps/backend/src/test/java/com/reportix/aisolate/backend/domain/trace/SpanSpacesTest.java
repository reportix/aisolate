package com.reportix.aisolate.backend.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SpanSpacesTest {

  /**
   * An exchange of planning that borrowed a tool of hr-acme, as jaeger-trace-joined.json records
   * it: the borrowing pod's process p1, the lending pod's p2, its tool server's p3. Each pod's HTTP
   * server span carries no space, and each span's id is its name.
   */
  private static final List<TraceTree.Span> JOINED =
      List.of(
          span("root-http", null, "p1", null),
          span("exchange", "root-http", "p1", "planning"),
          span("borrowed", "exchange", "p1", "planning"),
          span("tool", "exchange", "p1", "planning"),
          span("lending-http", "tool", "p2", null),
          span("lending", "lending-http", "p2", "hr-acme"),
          span("mcp", "lending", "p3", null),
          span("query", "mcp", "p3", null),
          span("sql", "query", "p3", null));

  private static final String PLANNING = "root-http;exchange;borrowed;tool";
  private static final String HR_ACME = "lending-http;lending;mcp;query;sql";
  private static final String BOTH = PLANNING + ";" + HR_ACME;

  /**
   * Each pod's HTTP server span is of the space of its pod's span under it, not of the span above
   * it, which is another pod's or none; the tool server's spans are of the pod that called it.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "planning | " + PLANNING,
        "hr-acme | " + HR_ACME,
        "planning;hr-acme | " + BOTH,
        // The admin
        " | " + BOTH
      })
  void givenAJoinedTrace_whenShown_thenEachReaderTheSpansOfItsSpaces(String read, String shown) {
    // Act
    List<TraceTree.Span> kept = SpanSpaces.shown(JOINED, spaces(read));

    // Assert
    assertThat(ids(kept)).containsExactly(shown.split(";"));
  }

  /**
   * A trace of Java airlock pods, which set no {@code service.instance.id}: the trace store gives
   * the borrowing and the lending airlock pods one process, p1. The lending entry's HTTP spans are
   * under the tagged span whose {@code traceparent} the borrowing pod sends: {@code borrowed tools}
   * for the list, the tool span for the call. Each walk down stops at the first tagged span, so
   * each reader of one space still sees its own pod's spans alone.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "planning | root-http;exchange;borrowed;tool",
        "hr-acme | list-http;list-lending;lending-http;lending;mcp;query;sql",
        // The admin
        " | root-http;exchange;borrowed;list-http;list-lending;tool;lending-http;lending;mcp;query;"
            + "sql"
      })
  void givenJavaPodsThatShareOneProcess_whenShown_thenEachReaderItsOwnPodsSpans(
      String read, String shown) {
    // Arrange
    List<TraceTree.Span> spans =
        List.of(
            span("root-http", null, "p1", null),
            span("exchange", "root-http", "p1", "planning"),
            span("borrowed", "exchange", "p1", "planning"),
            span("list-http", "borrowed", "p1", null),
            span("list-lending", "list-http", "p1", "hr-acme"),
            span("tool", "exchange", "p1", "planning"),
            span("lending-http", "tool", "p1", null),
            span("lending", "lending-http", "p1", "hr-acme"),
            span("mcp", "lending", "p3", null),
            span("query", "mcp", "p3", null),
            span("sql", "query", "p3", null));

    // Act
    List<TraceTree.Span> kept = SpanSpaces.shown(spans, spaces(read));

    // Assert
    assertThat(ids(kept)).containsExactly(shown.split(";"));
  }

  /**
   * The borrowing pod's HTTP client span between its tool span and the lending entry's HTTP span:
   * no tagged span of its own process is below it, as the walk down stops at the lending pod's, so
   * it is of its parent's space, not the lending pod's.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "planning | " + PLANNING + ";client",
        "hr-acme | " + HR_ACME,
      })
  void givenAnHttpClientSpanAboveAnotherPodsSpan_whenShown_thenOfThePodThatSentIt(
      String read, String shown) {
    // Arrange
    List<TraceTree.Span> spans = new ArrayList<>(JOINED);
    spans.set(4, span("lending-http", "client", "p2", null));
    spans.add(span("client", "tool", "p1", null));

    // Act
    List<TraceTree.Span> kept = SpanSpaces.shown(spans, spaces(read));

    // Assert
    assertThat(ids(kept)).containsExactly(shown.split(";"));
  }

  /**
   * A span tagged with a third space in the tool server's process, as a forger's would be were the
   * trace store to merge its process with the tool server's: under the lending root, and with an
   * untagged child of its own. The tool server's spans stay of the space whose pod called it.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "hr-acme | " + HR_ACME,
        "other | forged;forged-child",
        // The admin
        " | " + BOTH + ";forged;forged-child"
      })
  void givenASpanOfAThirdSpaceInTheToolServersProcess_whenShown_thenNoneOfTheToolServersSpansIsIts(
      String read, String shown) {
    // Arrange
    List<TraceTree.Span> spans = new ArrayList<>(JOINED);
    spans.add(span("forged", "lending", "p3", "other"));
    spans.add(span("forged-child", "forged", "p3", null));

    // Act
    List<TraceTree.Span> kept = SpanSpaces.shown(spans, spaces(read));

    // Assert
    assertThat(ids(kept)).containsExactly(shown.split(";"));
  }

  /**
   * A span that nothing places in one space, in a trace of two, is shown only to a reader of both:
   * an orphan of a process that tags nothing below it; one whose own process's tagged spans below
   * it disagree; one of no process, as the trace store may give; one whose walk down comes back to
   * a span on the way, through a forged namesake, though a tagged span is below it too.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "stray | planning | " + PLANNING,
        "stray | hr-acme | " + HR_ACME,
        "stray | planning;hr-acme | " + BOTH + ";stray",
        "stray |  | " + BOTH + ";stray",
        "disagree | planning | " + PLANNING + ";mixed-planning",
        "disagree | hr-acme | " + HR_ACME + ";mixed-hr-acme",
        "disagree | planning;hr-acme | " + BOTH + ";mixed;mixed-planning;mixed-hr-acme",
        "disagree |  | " + BOTH + ";mixed;mixed-planning;mixed-hr-acme",
        "no-process | planning | " + PLANNING,
        "no-process | hr-acme | " + HR_ACME,
        "no-process | planning;hr-acme | " + BOTH + ";nameless",
        "no-process |  | " + BOTH + ";nameless",
        "cycle | planning | " + PLANNING + ";tagged",
        "cycle | hr-acme | " + HR_ACME,
        "cycle | planning;hr-acme | " + BOTH + ";looped;below;looped;tagged",
        "cycle |  | " + BOTH + ";looped;below;looped;tagged"
      })
  void givenASpanNothingPlacesInOneSpace_whenShown_thenOnlyToAReaderOfEverySpaceOfTheTrace(
      String shape, String read, String shown) {
    // Arrange
    List<TraceTree.Span> spans = new ArrayList<>(JOINED);
    spans.addAll(
        switch (shape) {
          case "stray" -> List.of(span("stray", "not-in-the-trace", "p4", null));
          // Under planning's exchange, which would place it in planning but for what is below it
          case "disagree" ->
              List.of(
                  span("mixed", "exchange", "p5", null),
                  span("mixed-planning", "mixed", "p5", "planning"),
                  span("mixed-hr-acme", "mixed", "p5", "hr-acme"));
          // Under planning's exchange too: with no process, nothing says it is of that pod
          case "no-process" -> List.of(span("nameless", "exchange", null, null));
          // The second "looped" bears the first's id under "below", which is under the first
          case "cycle" ->
              List.of(
                  span("looped", "exchange", "p6", null),
                  span("below", "looped", "p6", null),
                  span("looped", "below", "p6", null),
                  span("tagged", "below", "p6", "planning"));
          default -> throw new IllegalArgumentException(shape);
        });

    // Act
    List<TraceTree.Span> kept = SpanSpaces.shown(spans, spaces(read));

    // Assert
    assertThat(ids(kept)).containsExactly(shown.split(";"));
  }

  @Test
  void givenATraceOfOneSpace_whenShown_thenASpanOfNoProcessIsOfThatSpace() {
    // Arrange: planning's spans alone, and one the trace store gives no process
    List<TraceTree.Span> spans = new ArrayList<>(JOINED.subList(0, 4));
    spans.add(span("nameless", "exchange", null, null));

    // Act
    List<TraceTree.Span> kept = SpanSpaces.shown(spans, List.of("planning"));

    // Assert
    assertThat(ids(kept)).containsExactly("root-http", "exchange", "borrowed", "tool", "nameless");
  }

  private static TraceTree.Span span(String id, String parent, String process, String space) {
    Map<String, Object> tags = new HashMap<>();
    if (space != null) tags.put("aisolate.space", space);
    return new TraceTree.Span(id, parent, id, "aisolate-airlock", process, 1_000, 50, tags);
  }

  /** The admin reads every space: null, as the trace page is given it. */
  private static List<String> spaces(String read) {
    return read == null ? null : List.of(read.split(";"));
  }

  private static List<String> ids(List<TraceTree.Span> spans) {
    return spans.stream().map(TraceTree.Span::id).toList();
  }
}
