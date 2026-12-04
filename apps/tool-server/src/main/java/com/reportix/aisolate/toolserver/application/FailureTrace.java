package com.reportix.aisolate.toolserver.application;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * A failed tool call's exception as the pod's log shows it, in the form the airlock pod logs an
 * exchange that fails unexpectedly ({@code AgentLoopService.withoutMessages}): the type of the
 * exception and of each cause, each with its frames, laid out as a stack trace is, and no message.
 * The database's error text can quote a value it refused, the JDBC layer's the statement, a
 * plugin's exception whatever its code wrote; the pod's stdout is a SIEM's.
 *
 * <p>A copy of the airlock's: of the libraries both pods use, the one this would belong to, {@code
 * libs/identity}, is one the airlock's chat package must not depend on (its {@code
 * ArchitectureTest}), the SDK is the plugins' API, vendored by every project, and {@code
 * libs/config} (the documents' schema and loader) and {@code libs/plugins} (reading a project's
 * jar, the backend's too) are about neither pod's log.
 */
final class FailureTrace {

  static String withoutMessages(Throwable failure) {
    String newLine = System.lineSeparator();
    StringBuilder trace = new StringBuilder();
    StackTraceElement[] enclosing = new StackTraceElement[0];
    // A chain that loops back on itself is printed once round
    Set<Throwable> printed = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable cause = failure; cause != null && printed.add(cause); cause = cause.getCause()) {
      if (cause != failure) trace.append(newLine).append("Caused by: ");
      trace.append(cause.getClass().getName());
      StackTraceElement[] frames = cause.getStackTrace();
      int inCommon = framesInCommon(frames, enclosing);
      for (int i = 0; i < frames.length - inCommon; i++) {
        trace.append(newLine).append("\tat ").append(frames[i]);
      }
      if (inCommon > 0) trace.append(newLine).append("\t... ").append(inCommon).append(" more");
      enclosing = frames;
    }
    return trace.toString();
  }

  /** The frames a cause shares with the exception it caused, counted from the bottom. */
  private static int framesInCommon(StackTraceElement[] frames, StackTraceElement[] enclosing) {
    int inCommon = 0;
    for (int m = frames.length - 1, n = enclosing.length - 1;
        m >= 0 && n >= 0 && frames[m].equals(enclosing[n]);
        m--, n--) {
      inCommon++;
    }
    return inCommon;
  }

  private FailureTrace() {}
}
