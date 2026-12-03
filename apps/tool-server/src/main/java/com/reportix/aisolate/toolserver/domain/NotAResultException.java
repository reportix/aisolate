package com.reportix.aisolate.toolserver.domain;

/**
 * A tool's handler returned something other than a {@link com.reportix.aisolate.sdk.Result}: a type
 * of its own, so the pod's log, which names a failure by its types alone, says what happened. The
 * message names the plugin and the tool, never what was returned.
 */
public class NotAResultException extends IllegalStateException {

  public NotAResultException(String plugin, String tool) {
    super("plugin " + plugin + ": tool " + tool + " returned no Result");
  }
}
