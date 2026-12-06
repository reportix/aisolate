package com.reportix.aisolate.airlock.domain.airlock;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.DataSource;
import com.reportix.aisolate.config.SpaceDocument;
import java.util.List;
import java.util.Objects;

/**
 * One airlock version as the runtime needs it: who may use it, its model and prompt, the tools of
 * its own code its model may call, the tools other airlocks lend it, the data sources its code
 * reads and the handlers it lists. A tool another airlock lends it is never among its own tools.
 * {@code revision} names the release it came from. Built by {@link #from}, whichever catalog serves
 * it. Rules are not part of it: they ship in the version's jar and only the tool server applies
 * them. A draft also carries its testers, who alone, of those its airlock admits, may ask it. A
 * gateway carries its models instead, and runs no model, prompt, tool, handler, data source or
 * conversation of its own: who may call it is its airlock's, as for any version.
 *
 * @param version the version's label within its airlock, for example {@code v1}
 * @param description empty when the version has none
 * @param access who may ask, its airlock's: its space's roles and the airlock's own, exact, its
 *     callers by {@code azp}, {@code *} for any, and its machine clients by {@code azp}, exact
 * @param model the provider id its model runs on: its own, its airlock's, its space's or a global
 *     one; null for a gateway, which has no model that answers
 * @param tools the tools of its own code, as {@code spec.tools} orders them: what its pod serves,
 *     at its door among others
 * @param borrowed the tools other airlocks lend it, as {@code spec.tools} orders them: its model
 *     may be offered them in an exchange, and nothing else of the pod serves them; none for a
 *     gateway
 * @param dataSources the ids of the data sources its code reads: its space's and its airlock's;
 *     none for a gateway, which has no code
 * @param keepsConversations whether its airlock keeps each person's conversations: false unless its
 *     document says so, and false for a gateway, which keeps none
 * @param testers a draft's testers by e-mail, none for a draft nobody can ask; null for a version
 *     that is no draft, a gateway among them
 * @param gateway the models a gateway serves and the clients that may name the person; null for a
 *     chat version
 */
public record AirlockDefinition(
    String id,
    String version,
    String description,
    String revision,
    String spaceId,
    String name,
    AirlockDocument.Access access,
    String model,
    List<String> tools,
    List<BorrowedTool> borrowed,
    List<String> dataSources,
    String systemPrompt,
    HandlerSelection handlers,
    boolean keepsConversations,
    List<String> testers,
    AirlockVersionDocument.Gateway gateway) {

  /**
   * The handlers the version lists per stage, by class simple name, and the digest of the jar they
   * come from, null for a version without code. A missing list is empty.
   */
  public record HandlerSelection(
      String jarDigest,
      List<String> contextPreparators,
      List<String> memories,
      List<String> verifiers) {

    public HandlerSelection {
      contextPreparators = contextPreparators == null ? List.of() : List.copyOf(contextPreparators);
      memories = memories == null ? List.of() : List.copyOf(memories);
      verifiers = verifiers == null ? List.of() : List.copyOf(verifiers);
    }
  }

  /** The one mapping of a version from its document, its airlock's and its space's. */
  public static AirlockDefinition from(
      Configuration configuration, AirlockVersionDocument version) {
    AirlockDocument airlock = configuration.airlockOf(version.name());
    SpaceDocument space = configuration.spaceOf(airlock.name());
    AirlockVersionDocument.Spec spec = version.spec();
    boolean gateway = version.isGateway();
    return new AirlockDefinition(
        airlock.name(),
        spec.version(),
        Objects.requireNonNullElse(spec.description(), ""),
        configuration.revision(),
        space.name(),
        airlock.displayName(),
        configuration.accessOf(airlock.name()),
        gateway ? null : configuration.mainLlmOf(version.name()).provider(),
        // Its own alone: a borrowed name is the lending airlock's tool, never one this pod serves
        version.ownTools(),
        gateway ? List.of() : version.borrowedTools(),
        gateway
            ? List.of()
            : configuration.dataSourcesOf(version.name()).stream().map(DataSource::id).toList(),
        spec.prompt(),
        new HandlerSelection(
            spec.jar() == null ? null : spec.jar().digest(),
            version.contextPreparatorHandlers(),
            version.memoryHandlers(),
            version.verifierHandlers()),
        !gateway && airlock.keepsConversations(),
        spec.draftTesters(),
        spec.gateway());
  }
}
