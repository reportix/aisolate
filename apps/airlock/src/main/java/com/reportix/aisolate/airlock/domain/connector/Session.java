package com.reportix.aisolate.airlock.domain.connector;

/**
 * The handshake's outcome with the tool server (Decision 9): the {@code Mcp-Session-Id} it gave, or
 * {@link #NONE} when it gave none.
 *
 * @param id the server's session id; null for {@link #NONE}
 */
public record Session(String id) {

  public static final Session NONE = new Session(null);
}
