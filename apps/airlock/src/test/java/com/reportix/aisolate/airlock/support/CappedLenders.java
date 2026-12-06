package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.airlock.domain.chat.Lenders;
import com.reportix.aisolate.config.Borrowed;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A pod's lending client as a conformance runner gives it: the pod's own, each call's timeout held
 * to at most a figure of the runner's, and every read of borrowed.json counted. The cap is the
 * runner's and never a setting of the pod: the exchange still asks for the smaller of 20 s and its
 * time left, and the client is given the smaller of that and the cap, so a case of a lending entry
 * that never answers ends in a second rather than in twenty.
 */
public final class CappedLenders implements Lenders {

  private final Lenders lenders;
  private final Duration mostPerCall;
  private final AtomicInteger reads = new AtomicInteger();

  /**
   * @param lenders the pod's client, which every list and call goes through
   * @param mostPerCall the longest a call may take; null: as long as the exchange gives it
   */
  public CappedLenders(Lenders lenders, Duration mostPerCall) {
    this.lenders = lenders;
    this.mostPerCall = mostPerCall;
  }

  /** How many times the pod read borrowed.json. */
  public int reads() {
    return reads.get();
  }

  @Override
  public Borrowed borrowed() {
    reads.incrementAndGet();
    return lenders.borrowed();
  }

  @Override
  public Map<String, Listing> list(
      List<Borrowed.Entry> lendings, String borrowingVersion, Duration budget) {
    return lenders.list(lendings, borrowingVersion, budget);
  }

  @Override
  public String call(
      Borrowed.Entry lending,
      String tool,
      Map<String, Object> arguments,
      String borrowingVersion,
      Duration timeout) {
    Duration capped =
        mostPerCall != null && timeout.compareTo(mostPerCall) > 0 ? mostPerCall : timeout;
    return lenders.call(lending, tool, arguments, borrowingVersion, capped);
  }
}
