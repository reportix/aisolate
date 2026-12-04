package com.reportix.aisolate.airlock.domain.gateway;

/**
 * Who a gateway's line names: the token's own identity, or the person a client named for it.
 *
 * @param user what the line's {@code user} says: the e-mail, else the token's {@code sub}, else the
 *     subject a client named
 * @param subject the one whose key seals the line: the token's {@code sub}, or the subject a client
 *     named
 * @param client the calling client, the token's {@code azp}
 * @param assertedBy the client that named the person; null when the token's own identity asks
 */
public record Asker(String user, String subject, String client, String assertedBy) {

  /** The token's own identity: a person by their e-mail, a machine client by its subject. */
  public static Asker ofToken(String subject, String email, String client) {
    return new Asker(email != null ? email : subject, subject, client, null);
  }

  /**
   * A person a client named by the subject the identity provider issues them: the gateway knows no
   * e-mail of theirs, and the client is what vouches for them.
   */
  public static Asker namedBy(String client, String subject) {
    return new Asker(subject, subject, client, client);
  }
}
