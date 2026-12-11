package com.reportix.aisolate.airlock.domain.connector;

import java.time.Instant;

/**
 * A person's exchanged token for the tool server, with the handshake made with it: the session goes
 * with the token (Decision 9), so a new token makes a new handshake. Two requests of one person may
 * hold the same grant at once, hence the session is read and set across threads.
 */
public final class Grant {

  private final String token;
  private final Instant until;
  private volatile Session session;

  /**
   * @param token the exchanged token
   * @param until when the store stops handing it out
   */
  public Grant(String token, Instant until) {
    this.token = token;
    this.until = until;
  }

  public String token() {
    return token;
  }

  public Instant until() {
    return until;
  }

  /** The handshake made with this token; null: none made with it yet. */
  public Session session() {
    return session;
  }

  /** Keeps the handshake made with this token, for every later request that holds it. */
  public void session(Session made) {
    session = made;
  }

  /** Drops the handshake, as a server that forgot it says: the next request makes a new one. */
  public void forgetSession() {
    session = null;
  }

  /** {@code until} alone: never the token, nor the server's session id. */
  @Override
  public String toString() {
    return "Grant[until=" + until + "]";
  }
}
