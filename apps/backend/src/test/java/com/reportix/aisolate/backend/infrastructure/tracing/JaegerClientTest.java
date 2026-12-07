package com.reportix.aisolate.backend.infrastructure.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.domain.trace.TraceTree;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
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
      JaegerClient client =
          new JaegerClient("http://localhost:" + store.getAddress().getPort(), JSON);

      // Act
      Optional<List<TraceTree.Span>> spans = client.spans("4bf92f3577b34da6a3ce929d0e0e4736");

      // Assert
      assertThat(spans.map(List::size).orElse(0)).isEqualTo(spansRead);
    } finally {
      store.stop(0);
    }
  }

  /** An answer of one span, as Jaeger gives it, and spaces after it to make up this many bytes. */
  private static byte[] padded(int size) {
    ObjectNode trace = JSON.createObjectNode();
    ArrayNode spans = trace.putArray("spans");
    ObjectNode span = spans.addObject();
    span.put("spanID", "00f067aa0ba902b7");
    span.put("operationName", "exchange hr-acme/acme-hr");
    span.putArray("references");
    span.put("startTime", 1_792_399_413_459_030L);
    span.put("duration", 10);
    span.put("processID", "p1");
    span.putArray("tags");
    trace.putObject("processes").putObject("p1").put("serviceName", "aisolate-airlock");
    ObjectNode answer = JSON.createObjectNode();
    answer.putArray("data").add(trace);
    byte[] json = JSON.writeValueAsBytes(answer);
    byte[] body = Arrays.copyOf(json, size);
    Arrays.fill(body, json.length, size, (byte) ' ');
    return body;
  }
}
