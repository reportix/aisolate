package com.reportix.aisolate.sdk;

import java.util.regex.Pattern;

/**
 * One evidence of the exchange: passages a handler added or the JSON a tool returned, verbatim.
 *
 * @param source the handler that added the passages, or the tool's name; a borrowed tool's is
 *     {@code <airlock>/<tool>}
 * @param lendingAirlock the airlock that lent the tool; "" for an own tool's result and for
 *     passages
 */
public record Evidence(String id, String source, String contentJson, String lendingAirlock) {

  // The SDK depends on nothing, so the airlock id's form is written here, not shared.
  private static final Pattern AIRLOCK_ID = Pattern.compile("[a-z]([a-z0-9-]{0,39}[a-z0-9])");
  private static final Pattern BORROWED_TOOL = Pattern.compile("([^/]+)/([^/]+)");

  public Evidence {
    lendingAirlock = lendingAirlock == null ? "" : lendingAirlock;
  }

  /** An own tool's result or passages: no lending airlock. */
  public Evidence(String id, String source, String contentJson) {
    this(id, source, contentJson, "");
  }

  /**
   * A borrowed tool's result, as the airlock pod hands it a verifier.
   *
   * @param tool {@code <airlock>/<tool>}
   * @throws IllegalArgumentException when {@code tool} is not of that form
   */
  public static Evidence borrowed(String id, String tool, String contentJson) {
    var parts = tool == null ? null : BORROWED_TOOL.matcher(tool);
    if (parts == null || !parts.matches() || !AIRLOCK_ID.matcher(parts.group(1)).matches()) {
      throw new IllegalArgumentException(
          "a borrowed tool is written <airlock>/<tool>, with the airlock's id in lower case: "
              + tool);
    }
    return new Evidence(id, tool, contentJson, parts.group(1));
  }
}
