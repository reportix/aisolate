package com.reportix.aisolate.airlock.domain.door;

import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.identity.Principal;
import java.time.Instant;
import java.util.Map;

/**
 * Who a request through the door comes from, as admission let it in: the version, the key its lines
 * are sealed with, the token's person, when the request began, and a call's arguments as the door
 * read them. The door hands it to the MCP server's handlers in the request's transport context,
 * under {@link #KEY}; the handlers run on the request's thread, where the person's token is.
 *
 * @param arguments a call's arguments as {@link DoorRequest} read them, decimals exact, {@code {}}
 *     when it sent none; null for any other method. The SDK's request names the tool alone, so what
 *     is relayed and recorded is this reading, never the SDK's
 */
public record DoorCaller(
    Admitted admitted, Principal user, Instant began, Map<String, Object> arguments) {

  /** Where the transport context holds it. */
  public static final String KEY = "aisolate.door.caller";

  /** The line's user: the e-mail as the token sends it, its sub when it sends none. */
  public String asker() {
    return user.email() != null ? user.email() : user.sub();
  }
}
