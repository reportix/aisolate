package com.reportix.aisolate.airlock.domain.door;

import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.identity.Principal;
import java.time.Instant;

/**
 * Who a request through the door comes from, as admission let it in: the version, the key its lines
 * are sealed with, the token's person and when the request began. The door hands it to the MCP
 * server's handlers in the request's transport context, under {@link #KEY}; the handlers run on the
 * request's thread, where the person's token is.
 */
public record DoorCaller(Admitted admitted, Principal user, Instant began) {

  /** Where the transport context holds it. */
  public static final String KEY = "aisolate.door.caller";

  /** The line's user: the e-mail as the token sends it, its sub when it sends none. */
  public String asker() {
    return user.email() != null ? user.email() : user.sub();
  }
}
