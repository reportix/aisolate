package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.gateway.CallerChannel;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;

/** The caller's connection as the servlet response holds it. */
final class ServletCallerChannel implements CallerChannel {

  private final HttpServletResponse response;

  ServletCallerChannel(HttpServletResponse response) {
    this.response = response;
  }

  /**
   * Sent with its length and flushed, so a caller still sending its body has the answer at once; a
   * write that fails is a caller gone.
   */
  @Override
  public boolean json(int status, byte[] body) {
    try {
      response.setStatus(status);
      response.setContentType(MediaType.APPLICATION_JSON_VALUE);
      response.setContentLength(body.length);
      response.getOutputStream().write(body);
      response.flushBuffer();
      return true;
    } catch (IOException gone) {
      return false;
    }
  }

  /**
   * Status 200 and the event stream's headers, committed at once: no cache keeps it, and no proxy
   * holds it back to buffer it, as nginx would without {@code X-Accel-Buffering: no}.
   */
  @Override
  public boolean openStream() {
    try {
      response.setStatus(200);
      response.setContentType("text/event-stream;charset=UTF-8");
      response.setHeader("Cache-Control", "no-cache");
      response.setHeader("X-Accel-Buffering", "no");
      response.flushBuffer();
      return true;
    } catch (IOException gone) {
      return false;
    }
  }

  /**
   * {@code data: <payload>} and a blank line, flushed. A payload of several lines, which a model's
   * server may send as one event, goes as one {@code data:} line each, which the caller joins back.
   */
  @Override
  public boolean event(String data) {
    try {
      String event = "data: " + data.replace("\n", "\ndata: ") + "\n\n";
      response.getOutputStream().write(event.getBytes(StandardCharsets.UTF_8));
      response.flushBuffer();
      return true;
    } catch (IOException gone) {
      return false;
    }
  }
}
