package com.reportix.aisolate.airlock.domain.gateway;

/** The connection to the caller, which a gateway answers through. Each is false once it is gone. */
public interface CallerChannel {

  /** One JSON body with its status, sent at once. */
  boolean json(int status, byte[] body);

  /** Opens an event stream, status 200; nothing is sent after it but events. */
  boolean openStream();

  /** One event of the stream: {@code data} as its payload, sent at once. */
  boolean event(String data);
}
