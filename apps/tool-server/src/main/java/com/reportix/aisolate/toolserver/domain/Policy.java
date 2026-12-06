package com.reportix.aisolate.toolserver.domain;

import com.reportix.aisolate.config.AirlockDocument;
import java.util.List;

/**
 * One airlock version at one revision as the release's documents describe it: who may call (its
 * space's roles and its airlock's own, through its airlock's callers, or through its tool callers
 * for a call relayed from its door, or through any client for a call relayed from its lending
 * entry; of those, a draft's testers alone) and which tools it declares. The rules and the data
 * sources are not part of it: the rules ship in the version's code, the data sources are this
 * pod's; nor is what it lends, which its lent file says at each call ({@link LentSource}).
 *
 * @param version the version's label within its airlock, for example {@code v1}
 * @param access its space's roles and its airlock's own, exact, its callers, its machine clients
 *     and its tool callers
 * @param testers a draft's testers by e-mail, none for a draft nobody can ask; null for a version
 *     that is no draft
 */
public record Policy(
    String id,
    String version,
    String revision,
    AirlockDocument.Access access,
    List<String> tools,
    List<String> testers) {

  /**
   * The pin evidence names as what it was produced under: the release revision, which fixes the
   * version's code and so its rules.
   */
  public String ruleVersion() {
    return revision;
  }
}
