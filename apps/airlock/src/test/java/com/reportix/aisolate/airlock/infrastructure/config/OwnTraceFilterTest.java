package com.reportix.aisolate.airlock.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.infrastructure.lending.LendingGate;
import com.reportix.aisolate.config.Lent;
import io.opentelemetry.api.baggage.propagation.W3CBaggagePropagator;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.TextMapPropagator;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Which trace headers reach the server's observation: a proven borrowing pod's W3C context alone,
 * and nothing of any other request's.
 */
class OwnTraceFilterTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final JsonNode LENT_FILE = lentFile();

  /** A lending's secret the file holds the hash of: workforce-cost's. */
  private static final String SECRET = LENT_FILE.path("secrets").path("workforce-cost").asString();

  /** A secret in form that the file holds no hash of: 'lending conformance secret no. 3'. */
  private static final String UNKNOWN_SECRET = "bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDM";

  private static final int LENDING_PORT = 8082;

  private static final int CHAT_PORT = 8080;

  /** A caller's context in every format the pod could read. */
  private static final Map<String, String> TRACE_HEADERS = traceHeaders();

  @TempDir Path lending;

  private OwnTraceFilter filter;

  @BeforeEach
  void aPodThatLends() throws IOException {
    Files.writeString(lending.resolve(Lent.FILE), LENT_FILE.path("file").asString());
    StaticListableBeanFactory beans = new StaticListableBeanFactory();
    // The propagator as the pod has it: W3C's trace context and baggage
    beans.addBean(
        "propagator",
        TextMapPropagator.composite(
            W3CTraceContextPropagator.getInstance(), W3CBaggagePropagator.getInstance()));
    beans.addBean("lendingGate", new LendingGate(lending.toString(), () -> LENDING_PORT));
    filter =
        new OwnTraceFilter(
            beans.getBeanProvider(TextMapPropagator.class),
            beans.getBeanProvider(LendingGate.class));
  }

  @Test
  void givenAProvenRequest_whenFiltered_thenItsTraceparentAndTracestateAloneAreKept()
      throws ServletException, IOException {
    // Arrange
    MockHttpServletRequest request = request(LENDING_PORT, SECRET);

    // Act
    HttpServletRequest passedOn = filtered(request);

    // Assert
    assertThat(visibleTraceHeaders(passedOn)).containsOnlyKeys("traceparent", "tracestate");
    assertThat(passedOn.getHeader("traceparent")).isEqualTo(TRACE_HEADERS.get("traceparent"));
    assertThat(passedOn.getHeader("tracestate")).isEqualTo(TRACE_HEADERS.get("tracestate"));
    assertThat(Collections.list(passedOn.getHeaderNames()))
        .map(name -> name.toLowerCase(Locale.ROOT))
        .contains("traceparent", "tracestate")
        .doesNotContain("baggage", "b3", "x-b3-traceid", "x-b3-spanid", "x-b3-sampled");
  }

  static Stream<Arguments> unprovenSecrets() {
    return Stream.of(
        arguments(named("no secret", List.of())),
        arguments(named("a secret the file holds no hash of", List.of(UNKNOWN_SECRET))),
        arguments(named("the secret twice", List.of(SECRET, SECRET))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unprovenSecrets")
  void givenAnUnprovenRequestOnTheLendingPort_whenFiltered_thenEveryTraceHeaderIsHidden(
      List<String> secrets) throws ServletException, IOException {
    // Arrange
    MockHttpServletRequest request = request(LENDING_PORT, secrets.toArray(String[]::new));

    // Act
    HttpServletRequest passedOn = filtered(request);

    // Assert
    assertEveryTraceHeaderHidden(passedOn);
  }

  @Test
  void givenARequestOnTheChatPortWithALendingsSecret_whenFiltered_thenEveryTraceHeaderIsHidden()
      throws ServletException, IOException {
    // Arrange: the port the Ingress reaches, where a lending's secret proves nothing
    MockHttpServletRequest request = request(CHAT_PORT, SECRET);

    // Act
    HttpServletRequest passedOn = filtered(request);

    // Assert
    assertEveryTraceHeaderHidden(passedOn);
  }

  private HttpServletRequest filtered(MockHttpServletRequest request)
      throws ServletException, IOException {
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, new MockHttpServletResponse(), chain);
    return (HttpServletRequest) chain.getRequest();
  }

  private static void assertEveryTraceHeaderHidden(HttpServletRequest passedOn) {
    assertThat(visibleTraceHeaders(passedOn)).isEmpty();
    assertThat(Collections.list(passedOn.getHeaderNames()))
        .map(name -> name.toLowerCase(Locale.ROOT))
        .doesNotContainAnyElementsOf(
            TRACE_HEADERS.keySet().stream().map(name -> name.toLowerCase(Locale.ROOT)).toList());
  }

  /** Every trace header the request still shows, by its sent name, with its fields' values. */
  private static Map<String, List<String>> visibleTraceHeaders(HttpServletRequest request) {
    Map<String, List<String>> visible = new LinkedHashMap<>();
    TRACE_HEADERS
        .keySet()
        .forEach(name -> {
          List<String> values = Collections.list(request.getHeaders(name));
          if (request.getHeader(name) != null || !values.isEmpty()) {
            visible.put(name, values);
          }
        });
    return visible;
  }

  /** A request on that port with every trace header and the secret's header once per value. */
  private static MockHttpServletRequest request(int port, String... secrets) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", LendingGate.PATH);
    request.setServletPath(LendingGate.PATH);
    request.setLocalPort(port);
    TRACE_HEADERS.forEach(request::addHeader);
    for (String secret : secrets) {
      request.addHeader(LendingGate.SECRET_HEADER, secret);
    }
    return request;
  }

  private static Map<String, String> traceHeaders() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    headers.put("tracestate", "vendor=00f067aa0ba902b7");
    headers.put("baggage", "user=eric");
    headers.put("b3", "4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-1");
    headers.put("X-B3-TraceId", "4bf92f3577b34da6a3ce929d0e0e4736");
    headers.put("X-B3-SpanId", "00f067aa0ba902b7");
    headers.put("X-B3-ParentSpanId", "00f067aa0ba902b6");
    headers.put("X-B3-Sampled", "1");
    headers.put("X-B3-Flags", "1");
    return headers;
  }

  private static JsonNode lentFile() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "lending", "lent-file.json").toFile());
  }
}
