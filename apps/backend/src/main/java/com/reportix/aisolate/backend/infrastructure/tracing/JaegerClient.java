package com.reportix.aisolate.backend.infrastructure.tracing;

import com.reportix.aisolate.backend.domain.trace.TraceTree;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The trace store as Jaeger's query API serves a trace, {@code GET /api/traces/{id}}, in-cluster
 * ({@code aisolate.tracing.query-url}); any store that answers that call alike works. The browser
 * never calls it: the backend reads it for the trace page alone.
 */
@Component
@ConditionalOnExpression(
    "T(org.springframework.util.StringUtils).hasText('${aisolate.tracing.query-url:}')")
@Slf4j
public class JaegerClient {

  private static final Duration TIMEOUT = Duration.ofSeconds(5);

  /**
   * The most spans of one trace the backend reads. An exchange leaves a few dozen; any pod can add
   * spans under a trace id it holds, and placing them in their spaces and in a tree takes time in
   * proportion. A trace over the cap is refused whole, never cut short: a cut could drop a tagged
   * span and leave an untagged one to its parent's space, another space's.
   */
  static final int MAX_SPANS = 2000;

  /**
   * The most bytes of the store's answer the backend reads. A recorded span takes about 1.3 KB as
   * Jaeger answers it (the backend's test traces), so {@value #MAX_SPANS} of them about 2.6 MB: 8
   * MiB leaves each three times that. The timeout bounds the wait for the answer's headers alone,
   * so without a limit any pod that adds spans under a trace id it holds could make the read fill
   * the backend's memory. A larger answer is refused as a trace over the span cap is.
   */
  static final int MAX_BYTES = 8 * 1024 * 1024;

  private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  private final JsonMapper json;
  private final String base;

  public JaegerClient(@Value("${aisolate.tracing.query-url}") String url, JsonMapper json) {
    this.json = json;
    this.base = url.replaceAll("/+$", "");
  }

  /** The store did not answer, or not as Jaeger does; the log says how. */
  public static class UnavailableException extends RuntimeException {}

  /**
   * @param traceId 32 hex digits, checked by the caller: it goes into the path
   * @return empty when the store holds no such trace (Jaeger keeps them for a while only), one of
   *     more than {@value #MAX_SPANS} spans, or an answer of more than {@value #MAX_BYTES} bytes
   * @throws UnavailableException the store did not answer, or not with a trace
   */
  public Optional<List<TraceTree.Span>> spans(String traceId) {
    HttpResponse<InputStream> response;
    try {
      response =
          http.send(
              HttpRequest.newBuilder(URI.create(base + "/api/traces/" + traceId))
                  .timeout(TIMEOUT)
                  .header("Accept", "application/json")
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofInputStream());
    } catch (IOException e) {
      log.warn("trace store: the trace query failed: {}", e.toString());
      throw new UnavailableException();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new UnavailableException();
    }
    byte[] body;
    // Closed in every case: an answer read no further leaves the rest of it unread
    try (InputStream in = response.body()) {
      if (response.statusCode() == 404) return Optional.empty();
      if (response.statusCode() != 200) {
        log.warn("trace store: the trace query answered HTTP {}", response.statusCode());
        throw new UnavailableException();
      }
      // One byte past the limit tells an answer over it from one that ends there
      body = in.readNBytes(MAX_BYTES + 1);
    } catch (IOException e) {
      log.warn("trace store: the trace answer could not be read: {}", e.toString());
      throw new UnavailableException();
    }
    if (body.length > MAX_BYTES) {
      log.warn(
          "trace store: trace {} is answered in more than the {} bytes read: shown as gone",
          traceId,
          MAX_BYTES);
      return Optional.empty();
    }
    JsonNode trace;
    try {
      trace = json.readTree(body).path("data").path(0);
    } catch (JacksonException e) {
      log.warn("trace store: the trace query answered no JSON");
      throw new UnavailableException();
    }
    if (!trace.path("spans").isArray() || trace.path("spans").isEmpty()) return Optional.empty();
    if (trace.path("spans").size() > MAX_SPANS) {
      log.warn(
          "trace store: trace {} holds {} spans, more than the {} read: shown as gone",
          traceId,
          trace.path("spans").size(),
          MAX_SPANS);
      return Optional.empty();
    }
    JsonNode processes = trace.path("processes");
    Map<String, String> instances = instances(processes);
    return Optional.of(
        trace.path("spans").valueStream().map(span -> span(span, processes, instances)).toList());
  }

  private static TraceTree.Span span(
      JsonNode span, JsonNode processes, Map<String, String> instances) {
    Map<String, Object> tags = new HashMap<>();
    span.path("tags").forEach(tag -> tags.put(tag.path("key").asString(""), value(tag)));
    JsonNode parent = span.path("references").path(0);
    String process = span.path("processID").asString("");
    return new TraceTree.Span(
        span.path("spanID").asString(""),
        parent.isMissingNode() ? null : parent.path("spanID").asString(null),
        span.path("operationName").asString(""),
        processes.path(process).path("serviceName").asString(null),
        process.isEmpty() ? null : process,
        instances.get(process),
        span.path("startTime").asLong(0),
        span.path("duration").asLong(0),
        tags);
  }

  /**
   * Each process's {@code service.instance.id}, by process id, for those that name one. Read once
   * per trace: a forged process may hold as many tags as the byte limit leaves room for, and every
   * span names its process, so a read per span would cost the spans times the tags.
   */
  private static Map<String, String> instances(JsonNode processes) {
    Map<String, String> instances = new HashMap<>();
    processes
        .properties()
        .forEach(process -> {
          String instance = instance(process.getValue());
          if (instance != null) instances.put(process.getKey(), instance);
        });
    return instances;
  }

  /**
   * The process's {@code service.instance.id}; null unless it is a non-blank string. A forged
   * process may give any value or type, and one that names nothing is as no process to the trace
   * page ({@link TraceTree.Span}). It stays out of the span's tags, so the page never shows it.
   */
  private static String instance(JsonNode process) {
    for (JsonNode tag : process.path("tags")) {
      if (tag.path("key").asString("").equals("service.instance.id")) {
        JsonNode v = tag.path("value");
        return v.isString() && !v.stringValue().isBlank() ? v.stringValue() : null;
      }
    }
    return null;
  }

  /** As Jaeger types it: string, bool, int64 or float64. */
  private static Object value(JsonNode tag) {
    JsonNode v = tag.path("value");
    if (v.isBoolean()) return v.booleanValue();
    if (v.isIntegralNumber()) return v.longValue();
    if (v.isNumber()) return v.doubleValue();
    return v.asString("");
  }
}
