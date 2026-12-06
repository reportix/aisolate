package com.reportix.aisolate.airlock.domain.chat;

import com.reportix.aisolate.config.Borrowed;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * The lending entries a version's airlock borrows from, as one exchange sees them. Authorises every
 * request as the user of the current request, on the calling thread; none of its callers sees,
 * carries or names a credential.
 */
public interface Lenders {

  /** borrowed.json as it is now: read at each call, never kept. */
  Borrowed borrowed();

  /**
   * One tools/list per lending, all sent at once; whatever has not answered when the budget ends is
   * Unreachable.
   *
   * @param lendings the lendings to list, each once
   * @param borrowingVersion the label of the version that borrows, sent to each lending pod
   * @param budget how long the lists may take together
   * @return each lending's listing, by its lending airlock, in the order given
   * @throws IllegalStateException no user on the calling thread: nothing is sent
   */
  Map<String, Listing> list(
      List<Borrowed.Entry> lendings, String borrowingVersion, Duration budget);

  /**
   * One tools/call, never retried: the result's first text.
   *
   * @param tool the tool's name at the lending version
   * @param timeout how long the call may take, its answer read
   * @throws ToolCallFailedException with the error word and the model's sentence of Decision 4
   * @throws IllegalStateException no user on the calling thread: nothing is sent
   */
  String call(
      Borrowed.Entry lending,
      String tool,
      Map<String, Object> arguments,
      String borrowingVersion,
      Duration timeout);

  /** What a lending's tools/list came to. */
  sealed interface Listing {

    /**
     * The tools its list holds, as it gives them; empty for a person the lending airlock does not
     * admit, or a lending that lends nothing, which the borrowing pod cannot tell apart.
     */
    record Listed(List<McpToolClient.ToolSpec> tools) implements Listing {
      public Listed {
        tools = List.copyOf(tools);
      }
    }

    /**
     * 404: the lending pod holds no hash of the secret, so the lending is withdrawn or not made.
     */
    record NotLent() implements Listing {}

    /** No answer within the budget, a refused connection, a name that does not resolve. */
    record Unreachable() implements Listing {}

    /** Any other status, or a body that is no JSON-RPC result holding a tools array. */
    record Failed() implements Listing {}
  }
}
