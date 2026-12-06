package com.reportix.aisolate.airlock.domain.chat.audit;

import com.reportix.aisolate.config.BorrowedTool;
import java.util.Set;

/**
 * A borrowed tool the exchange did not offer: its documents' name and why ({@code not_lent}, {@code
 * lender_unreachable}, {@code failed}). An exchange's line lists them in {@code unavailable}, in
 * the order of the version's {@code spec.tools}. None is a call: none is in {@code tools}, none
 * counts among an exchange's calls. Readable on a sealed line as on a clear one, in no part's
 * additional authenticated data.
 *
 * @param name the tool as the documents name it, {@code <airlock>/<tool>}
 * @param error {@code not_lent}, its lending airlock does not lend it; {@code lender_unreachable},
 *     its lending airlock's list did not answer in time, refused the connection or did not resolve;
 *     {@code failed}, the list answered anything else
 */
public record Unavailable(String name, String error) {

  /** Why a borrowed tool is not offered: a list's outcomes, never a call's. */
  private static final Set<String> ERRORS = Set.of("not_lent", "lender_unreachable", "failed");

  /**
   * @throws IllegalArgumentException a name that is no borrowed one, or a reason outside that set,
   *     null included, ending with what it was: the schema has no such entry, and both label
   *     {@value AuditLog#BORROWING_UNAVAILABLE}, whose labels are of a closed set
   */
  public Unavailable {
    if (BorrowedTool.parse(name) == null) {
      throw new IllegalArgumentException(
          "a tool unavailable to borrow is named <airlock>/<tool>, not " + name);
    }
    if (error == null || !ERRORS.contains(error)) {
      throw new IllegalArgumentException(
          "a borrowed tool is unavailable for not_lent, lender_unreachable or failed, not "
              + error);
    }
  }

  /** The id of the airlock the name says lends the tool: before its one {@code /}. */
  String lendingAirlock() {
    return BorrowedTool.parse(name).airlock();
  }
}
