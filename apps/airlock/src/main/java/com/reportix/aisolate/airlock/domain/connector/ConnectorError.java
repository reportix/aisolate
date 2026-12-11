package com.reportix.aisolate.airlock.domain.connector;

import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.airlock.domain.door.DoorCalls;
import java.util.Locale;

/**
 * Why a connector's request failed: the word its line records, and the one of the entry's three
 * fixed sentences its borrower is told (Decision 13). What the identity provider or the server said
 * is never passed on.
 */
public enum ConnectorError {
  EXCHANGE_REFUSED,
  EXCHANGE_UNREACHABLE,
  SERVER_UNREACHABLE,
  SERVER_FAILED,
  SERVER_ERROR,
  UNREADABLE,
  TOO_LARGE;

  /** The line's word: {@code exchange_refused}, {@code server_failed}, … */
  public String json() {
    return name().toLowerCase(Locale.ROOT);
  }

  /**
   * What the borrower is told: the sentences a door's caller hears for the same failures, so a
   * connector's says no more than an airlock's would.
   */
  public String sentence() {
    return switch (this) {
      case EXCHANGE_REFUSED, EXCHANGE_UNREACHABLE, SERVER_UNREACHABLE ->
          ToolCallFailedException.SERVER_UNREACHABLE;
      case SERVER_FAILED, SERVER_ERROR -> ToolCallFailedException.SERVER_REJECTED;
      case UNREADABLE, TOO_LARGE -> DoorCalls.UNREADABLE;
    };
  }
}
