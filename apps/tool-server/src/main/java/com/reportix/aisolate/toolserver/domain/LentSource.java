package com.reportix.aisolate.toolserver.domain;

import com.reportix.aisolate.config.Lent;

/**
 * Where this server learns what its version lends: the {@code lent.json} the controller writes into
 * the version's lending Secret and mounts into this pod as into its airlock pod. It is read at each
 * call that carries the lending's mark, never cached, so a lending made, changed or withdrawn holds
 * at the next call and no pod restarts for one.
 */
@FunctionalInterface
public interface LentSource {

  /**
   * The file as it is now; {@link Lent#NOTHING} when there is none or it is not the controller's.
   */
  Lent read();
}
