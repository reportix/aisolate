package com.reportix.aisolate.airlock.infrastructure.lending;

import com.reportix.aisolate.config.Lent;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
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
 * attribute, log line, span or exception. A lending's request is a proven one that asks the entry,
 * {@link #PATH}: the secret proves who asks, the path is part of what is lent.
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

  /**
   * Whether the request is a lending's: proven, and asking the entry. What the lending port lets
   * through, and the one request whose trace context is taken.
   */
  public boolean provenAtTheEntry(HttpServletRequest request) {
    return proven(request).isPresent() && atTheEntry(request);
  }

  /**
   * Whether the request asks the entry, by its path as the container decoded it: judged by the raw
   * URI, /lending/%6Dcp would not be the entry, though the handlers' mapping serves it as one. On
   * an error dispatch the path is the error page's; the one the request arrived with is the
   * forward's, which Tomcat keeps when it dispatches the error, and without it no path is the
   * entry.
   */
  static boolean atTheEntry(HttpServletRequest request) {
    if (request.getDispatcherType() == DispatcherType.ERROR) {
      return PATH.equals(
          Objects.toString(request.getAttribute(RequestDispatcher.FORWARD_SERVLET_PATH), "")
              + Objects.toString(request.getAttribute(RequestDispatcher.FORWARD_PATH_INFO), ""));
    }
    return PATH.equals(request.getServletPath() + Objects.toString(request.getPathInfo(), ""));
  }

  /** Whether the request came in on the lending port. */
  public boolean onPort(HttpServletRequest request) {
    return request.getLocalPort() == port.getAsInt();
  }

  /**
   * The lending port's 404, written whole: the one answer for whatever on that port the entry does
   * not serve, and for {@link #PATH} on any other port. Whatever the pod set on the response before
   * is dropped, so every cause answers the same bytes. Written before Spring Security, as the
   * lending port's filter writes it, it holds no header of the pod's; within Spring Security's
   * chain, its header writer would add its own when the response is sent. Written as bytes, so the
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
