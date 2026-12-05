package com.reportix.aisolate.airlock.infrastructure.lending;

import com.reportix.aisolate.config.Lent;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.IntSupplier;

/**
 * Check 1 of the lending entry: which borrowing airlock a request on the lending port is proven to
 * come from.
 *
 * <p>A request is proven when it came in on the lending port, holds {@link #SECRET_HEADER} exactly
 * once, and the version's lent.json, read for that request, holds the hash of its value in exactly
 * one entry. What the request keeps is that entry, or the fact that there is none, never the value:
 * the trace filter and the port's filter judge one reading of the file, and the secret reaches no
 * attribute, log line, span or exception.
 */
public final class LendingGate {

  public static final String PATH = "/lending/mcp";
  public static final String SECRET_HEADER = "AIsolate-Lending";
  public static final String VERSION_HEADER = "AIsolate-Borrowing-Version";

  /** Where a request keeps its answer: a type of this class's own, which nothing else can set. */
  private static final String PROVEN = LendingGate.class.getName() + ".proven";

  private static final byte[] NOT_FOUND =
      "{\"status\":404,\"title\":\"Not Found\"}".getBytes(StandardCharsets.US_ASCII);

  private final String dir;
  private final IntSupplier port;

  /**
   * @param dir the version's lending directory, where the controller mounts lent.json
   * @param port the lending port as its connector is bound
   */
  public LendingGate(String dir, IntSupplier port) {
    this.dir = dir;
    this.port = port;
  }

  /**
   * The entry the request's secret proves, decided once per request and kept on it; empty off the
   * lending port.
   */
  public Optional<Lent.Entry> proven(HttpServletRequest request) {
    if (!onPort(request)) {
      return Optional.empty();
    }
    if (request.getAttribute(PROVEN) instanceof Proof kept) {
      return Optional.ofNullable(kept.entry());
    }
    // Fields, not values: two fields are no proof whatever each holds, and one field holding a list
    // is one value, which is no secret.
    List<String> fields = Collections.list(request.getHeaders(SECRET_HEADER));
    Optional<Lent.Entry> entry =
        fields.size() == 1 ? Lent.read(dir).holderOf(fields.getFirst()) : Optional.empty();
    request.setAttribute(PROVEN, new Proof(entry.orElse(null)));
    return entry;
  }

  /** Whether the request came in on the lending port. */
  public boolean onPort(HttpServletRequest request) {
    return request.getLocalPort() == port.getAsInt();
  }

  /**
   * The 404 of Decision 2, written whole: whatever the pod set on the response before is dropped,
   * so every cause answers the same bytes, with no header of the pod's. Written as bytes, so the
   * container adds no charset to its type.
   */
  public static void notFound(HttpServletResponse response) throws IOException {
    response.reset();
    response.setStatus(HttpServletResponse.SC_NOT_FOUND);
    response.setContentType("application/problem+json");
    response.setContentLength(NOT_FOUND.length);
    response.getOutputStream().write(NOT_FOUND);
  }

  /** A request's answer: the entry its secret proves, null for none. */
  private record Proof(Lent.Entry entry) {}
}
