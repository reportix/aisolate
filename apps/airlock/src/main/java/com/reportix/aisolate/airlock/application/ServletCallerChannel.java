package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.gateway.CallerChannel;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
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

  @Override
  public boolean openStream() {
    throw new UnsupportedOperationException("a streamed answer is not relayed yet");
  }

  @Override
  public boolean event(String data) {
    throw new UnsupportedOperationException("a streamed answer is not relayed yet");
  }
}
