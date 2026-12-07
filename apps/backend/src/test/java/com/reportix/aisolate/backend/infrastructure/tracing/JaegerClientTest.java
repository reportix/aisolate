package com.reportix.aisolate.backend.infrastructure.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.domain.trace.TraceTree;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class JaegerClientTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * The store's answer is read up to its byte limit and no further: an answer of one span padded to
   * the limit is read, one byte more is refused as a trace over the span cap is, whatever its
   * spans. The 5 seconds bound the wait for the answer's headers alone, so without a limit a store
   * could answer the backend's memory full.
   */
  @ParameterizedTest
  @CsvSource({"0, 1", "1, 0"})
  void givenAnAnswerOfSomeSize_whenATraceIsRead_thenReadUpToTheByteLimitAndGoneBeyond(
      int overTheLimit, int spansRead) throws IOException {
    // Arrange
    byte[] body = padded(JaegerClient.MAX_BYTES + overTheLimit);

    // Act
    Optional<List<TraceTree.Span>> spans = read(body);

    // Assert
    assertThat(spans.map(List::size).orElse(0)).isEqualTo(spansRead);
  }

  /**
   * A process names its instance only with a non-blank string: a forged process may give any value
   * or type, and one that names nothing is as no process to the trace page. A span's own tag of
   * that key names nothing, as the instance is its process's. The process's tags never become the
   * span's, so the id never reaches the page.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "process | string | 5e8f2c1a-9b47-4d3e-8a61-c2f04b7d9e13 | "
            + "5e8f2c1a-9b47-4d3e-8a61-c2f04b7d9e13",
        "process | string | '  ' | ",
        "process | int64 | 42 | ",
        "process | bool | true | ",
        // No tag
        "process | | | ",
        "span | string | 5e8f2c1a-9b47-4d3e-8a61-c2f04b7d9e13 | "
      })
  void givenAProcessTag_whenATraceIsRead_thenTheSpanNamesAnInstanceOnlyForANonBlankString(
      String on, String type, String value, String instance) throws IOException {
    // Arrange
    ArrayNode tags = JSON.createArrayNode();
    if (type != null) {
      ObjectNode tag = tags.addObject().put("key", "service.instance.id").put("type", type);
      switch (type) {
        case "string" -> tag.put("value", value);
        case "int64" -> tag.put("value", Long.parseLong(value));
        case "bool" -> tag.put("value", Boolean.parseBoolean(value));
        default -> throw new IllegalArgumentException(type);
      }
    }
    ArrayNode none = JSON.createArrayNode();
    ObjectNode answer = on.equals("span") ? answer(tags, none) : answer(none, tags);

    // Act
    TraceTree.Span span = read(JSON.writeValueAsBytes(answer)).orElseThrow().getFirst();

    // Assert
    assertThat(span.instance()).isEqualTo(instance);
    assertThat(span.tags().containsKey("service.instance.id")).isEqualTo(on.equals("span"));
  }

  /**
   * Every span names its process, and a forged process may hold as many tags as the byte limit
   * leaves room for: read once per span, they would cost the spans times the tags, about 300
   * million steps here and half a minute of a request thread, within both caps. Read once per
   * trace, the answer is read in time in proportion to its bytes, well under the bound.
   */
  @Test
  void givenTheMostSpansOfOneProcessOfManyTags_whenATraceIsRead_thenItIsReadWithinTenSeconds()
      throws IOException {
    // Arrange
    ArrayNode processTags = JSON.createArrayNode();
    for (int i = 0; i < 150_000; i++) {
      processTags.addObject().put("key", "k" + i).put("type", "string").put("value", "v");
    }
    // Last, so a scan of the tags goes through them all
    processTags
        .addObject()
        .put("key", "service.instance.id")
        .put("type", "string")
        .put("value", "5e8f2c1a-9b47-4d3e-8a61-c2f04b7d9e13");
    ObjectNode answer = answer(JSON.createArrayNode(), processTags);
    ArrayNode spans = (ArrayNode) answer.get("data").get(0).get("spans");
    ObjectNode first = (ObjectNode) spans.get(0);
    for (int i = 1; i < JaegerClient.MAX_SPANS; i++) {
      spans.add(first.deepCopy().put("spanID", "%016x".formatted(i)));
    }
    byte[] body = JSON.writeValueAsBytes(answer);

    // Act
    long start = System.nanoTime();
    Optional<List<TraceTree.Span>> read = read(body);
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    // Assert
    assertThat(read.orElseThrow())
        .hasSize(JaegerClient.MAX_SPANS)
        .allMatch(span -> "5e8f2c1a-9b47-4d3e-8a61-c2f04b7d9e13".equals(span.instance()));
    assertThat(took).isLessThan(Duration.ofSeconds(10));
  }

  /** The trace as the client reads it from a stand-in store that answers with this body. */
  private static Optional<List<TraceTree.Span>> read(byte[] body) throws IOException {
    HttpServer store = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    store.createContext(
        "/api/traces/",
        exchange -> {
          exchange.sendResponseHeaders(200, body.length);
          try {
            exchange.getResponseBody().write(body);
          } catch (IOException e) {
            // The backend closed the answer over the limit once it had read past it: as meant
          }
          exchange.close();
        });
    store.start();
    try {
      return new JaegerClient("http://localhost:" + store.getAddress().getPort(), JSON)
          .spans("4bf92f3577b34da6a3ce929d0e0e4736");
    } finally {
      store.stop(0);
    }
  }

  /** An answer of one span, as Jaeger gives it, and spaces after it to make up this many bytes. */
  private static byte[] padded(int size) {
    byte[] json = JSON.writeValueAsBytes(answer(JSON.createArrayNode(), JSON.createArrayNode()));
    byte[] body = Arrays.copyOf(json, size);
    Arrays.fill(body, json.length, size, (byte) ' ');
    return body;
  }

  /** An answer of one span of process p1, as Jaeger gives it, with these tags on each. */
  private static ObjectNode answer(ArrayNode spanTags, ArrayNode processTags) {
    ObjectNode trace = JSON.createObjectNode();
    ArrayNode spans = trace.putArray("spans");
    ObjectNode span = spans.addObject();
    span.put("spanID", "00f067aa0ba902b7");
    span.put("operationName", "exchange hr-acme/acme-hr");
    span.putArray("references");
    span.put("startTime", 1_792_399_413_459_030L);
    span.put("duration", 10);
    span.put("processID", "p1");
    span.set("tags", spanTags);
    ObjectNode process = trace.putObject("processes").putObject("p1");
    process.put("serviceName", "aisolate-airlock");
    process.set("tags", processTags);
    ObjectNode answer = JSON.createObjectNode();
    answer.putArray("data").add(trace);
    return answer;
  }
}
