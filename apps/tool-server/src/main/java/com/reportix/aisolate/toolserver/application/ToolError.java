package com.reportix.aisolate.toolserver.application;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Why a tool call could not read its data, in the words the model gets and the code the airlock
 * passes on to the chat ({@code _meta.error}); conformance/cases/errors/data-source.json.
 */
public enum ToolError {
  LOGIN_REFUSED("login_refused", "The data source refused the login"),
  UNREACHABLE("unreachable", "The data source could not be reached"),
  FAILED("failed", "The tool could not complete the request");

  /** Five digits or capital letters, as SQL and the databases write a state. */
  private static final Pattern SQLSTATE = Pattern.compile("[0-9A-Z]{5}");

  private final String code;
  private final String text;

  ToolError(String code, String text) {
    this.code = code;
    this.text = text;
  }

  public String code() {
    return code;
  }

  public String text() {
    return text;
  }

  /**
   * A SQLSTATE of class 28 anywhere in the failure is a refused login; else one of class 08 or a
   * network failure makes the database unreachable. The driver nests its causes in both {@code
   * getCause} and {@code getNextException}, and a pool's timeout wraps the login it last tried.
   */
  public static ToolError of(Throwable failure) {
    ToolError found = FAILED;
    for (Throwable cause : causes(failure)) {
      String state = cause instanceof SQLException sql ? sql.getSQLState() : null;
      if (state != null && state.startsWith("28")) {
        return LOGIN_REFUSED;
      }
      if (state != null && state.startsWith("08")
          || cause instanceof SQLTransientConnectionException
          || cause instanceof ConnectException
          || cause instanceof UnknownHostException
          || cause instanceof NoRouteToHostException
          || cause instanceof SocketTimeoutException) {
        found = UNREACHABLE;
      }
    }
    return found;
  }

  /**
   * The SQLSTATE of each database error in the failure, once each, in the order found: what the
   * pod's log keeps of a failed statement, since a state is a code and holds no value. A state that
   * is no code is left out: a driver or a plugin's code could put anything in that field.
   */
  public static List<String> sqlStates(Throwable failure) {
    return causes(failure).stream()
        .map(cause -> cause instanceof SQLException sql ? sql.getSQLState() : null)
        .filter(Objects::nonNull)
        .filter(state -> SQLSTATE.matcher(state).matches())
        .distinct()
        .toList();
  }

  /** The failure and everything it wraps, each once, the failure first. */
  private static List<Throwable> causes(Throwable failure) {
    List<Throwable> found = new ArrayList<>();
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    Deque<Throwable> todo = new ArrayDeque<>(List.of(failure));
    while (!todo.isEmpty()) {
      Throwable cause = todo.removeFirst();
      if (!seen.add(cause)) {
        continue;
      }
      found.add(cause);
      if (cause.getCause() != null) {
        todo.addLast(cause.getCause());
      }
      if (cause instanceof SQLException sql && sql.getNextException() != null) {
        todo.addLast(sql.getNextException());
      }
    }
    return found;
  }
}
