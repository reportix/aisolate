package com.reportix.aisolate.airlock.domain.chat.audit;

import java.util.Objects;

/**
 * The airlock a lent call came from, as the lending entry's {@code tool_call} and {@code refusal}
 * lines name it in {@code borrower}, written with its three keys in this order. Readable on a
 * sealed line as on a clear one: no part's additional authenticated data names it, so the trail's
 * hash chain, not the seal, keeps it as written. It is the line's field; {@code
 * AirlockDocument.Borrower}, an entry of an Airlock document's lending, is another thing.
 *
 * @param space the borrowing airlock's space, as the lending's entry names it
 * @param airlock the borrowing airlock's id, as the lending's entry names it
 * @param version the version label the borrowing pod stated: the lending secret proves the airlock,
 *     never its version
 */
public record Borrower(String space, String airlock, String version) {

  /**
   * @throws NullPointerException without one of the three, naming which: the schema has no {@code
   *     null} in a borrower, and its airlock labels the lending counters
   */
  public Borrower {
    Objects.requireNonNull(space, "space");
    Objects.requireNonNull(airlock, "airlock");
    Objects.requireNonNull(version, "version");
  }
}
