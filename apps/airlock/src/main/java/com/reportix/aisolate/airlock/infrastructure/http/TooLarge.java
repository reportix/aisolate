package com.reportix.aisolate.airlock.infrastructure.http;

import java.io.IOException;

/** What is read of an answer went past its bound: {@link ServerSentEvents}' of one event. */
public final class TooLarge extends IOException {

  public TooLarge() {
    super("an event past what is read of one");
  }
}
