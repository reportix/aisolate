package com.reportix.aisolate.airlock.domain.chat.audit;

import java.util.Objects;

/**
 * The lending version of a borrowed call, as {@code borrowed.json} names it: its space, its
 * airlock, its label. An exchange's tool entry names it in {@code lender}, written with its three
 * keys in this order, on a borrowed call's entry alone. Readable on a sealed line as on a clear
 * one: no part's additional authenticated data names it, so the trail's hash chain, not the seal,
 * keeps it as written. The lending entry's own line names the other end of the same call in {@code
 * borrower} ({@link Borrower}).
 *
 * @param space the lending airlock's space
 * @param airlock the lending airlock's id
 * @param version the label of the lending version the call went to
 */
public record Lender(String space, String airlock, String version) {

  /**
   * @throws NullPointerException without one of the three, naming which: the schema has no {@code
   *     null} in a lender, and its airlock labels the borrowing counters
   */
  public Lender {
    Objects.requireNonNull(space, "space");
    Objects.requireNonNull(airlock, "airlock");
    Objects.requireNonNull(version, "version");
  }
}
