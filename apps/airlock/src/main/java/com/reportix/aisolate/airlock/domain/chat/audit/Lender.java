package com.reportix.aisolate.airlock.domain.chat.audit;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.reportix.aisolate.config.Borrowed;
import java.util.Objects;

/**
 * The lending version of a borrowed call, as {@code borrowed.json} names it: its space, its
 * airlock, its label and its kind. An exchange's tool entry names it in {@code lender}, written
 * with its four keys in this order, on a borrowed call's entry alone. Its kind is what {@code
 * borrowed.json} says the lending version is, which the controller writes from that version's
 * document, never what a lender answers: the line says the controller's word on what lent each
 * call. Readable on a sealed line as on a clear one: no part's additional authenticated data names
 * it, so the trail's hash chain, not the seal, keeps it as written. The lending entry's own line
 * names the other end of the same call in {@code borrower} ({@link Borrower}).
 *
 * @param space the lending airlock's space
 * @param airlock the lending airlock's id
 * @param version the label of the lending version the call went to
 * @param kind {@link Borrowed#AIRLOCK} or {@link Borrowed#CONNECTOR}, as {@code borrowed.json}
 *     names the lending version
 */
public record Lender(String space, String airlock, String version, String kind) {

  /**
   * @throws NullPointerException without one of the four, naming which: the schema has no {@code
   *     null} in a lender, and its airlock labels the borrowing counters
   * @throws IllegalArgumentException for a kind other than {@link Borrowed#AIRLOCK} or {@link
   *     Borrowed#CONNECTOR}
   */
  public Lender {
    Objects.requireNonNull(space, "space");
    Objects.requireNonNull(airlock, "airlock");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(kind, "kind");
    // The controller's two words, exactly: the schema has no other, and the asking pod reads a
    // connector's result by it
    if (!Borrowed.AIRLOCK.equals(kind) && !Borrowed.CONNECTOR.equals(kind)) {
      throw new IllegalArgumentException("a lender's kind is airlock or connector");
    }
  }

  /** Lent by a connector: its rows are an outside tool server's, as borrowed.json says. */
  @JsonIgnore
  public boolean connector() {
    return Borrowed.CONNECTOR.equals(kind);
  }
}
