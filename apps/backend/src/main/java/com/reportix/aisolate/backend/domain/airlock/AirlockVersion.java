package com.reportix.aisolate.backend.domain.airlock;

import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.config.Llm;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * One airlock version as the AIsolate UI shows it: the endpoint it serves on, the editable form,
 * the LLM that answers, or a gateway's models, or neither for a connector, and, read-only, the code
 * {@code aisolate deploy} brought, null before the first deploy. {@code revision} counts the saves
 * of this version.
 *
 * @param endpoint a chat version's chat URL; a gateway's OpenAI base URL, to which an OpenAI client
 *     appends {@code /chat/completions} and {@code /models}; null on a connector, which is never
 *     asked
 * @param mainLlm the LLM its {@code llm} names, null when that resolves to nothing, and on a
 *     gateway and a connector, which name none
 * @param gatewayModels each model a gateway offers, in its order, as the controller resolves it;
 *     one no level defines has its id alone. Null on a chat version and a connector.
 * @param opened a developer opened it for building; a switch beside the version, not a save of it
 * @param builtFrom the opened version it follows, when it was built in the AIsolate UI; null, as
 *     the three below, on a developer's version
 * @param builtBy its builder's e-mail
 * @param state where it stands between draft and withdrawn
 * @param invalidReason why it no longer fits the version it follows; null while it fits
 * @param borrowed each borrowed tool its tools list, in their order, with whether it is lent to its
 *     airlock now, and whether from a connector; empty when it borrows none
 * @param borrowedErrors the errors of its borrowed tools since it was created, over the last day at
 *     most, by lending airlock; empty when there were none. Null in a list of versions: the single
 *     version's answer alone reads the audit for them; null on it too when that read failed.
 * @param clusterStatus a connector's state on its AirlockVersion, as the controller last reported
 *     it for the version's current spec; null until it has. Its page shows it, since a connector
 *     can be held back for what no save checks, a host the admin has not mapped. Null on any other
 *     version, in a list of versions, on the answer of a save (its create or an update, which come
 *     before the save reaches the cluster), without a cluster, and when the read failed.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AirlockVersion(
    String airlockId,
    String version,
    String description,
    int revision,
    String endpoint,
    String createdBy,
    String createdByName,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt,
    VersionFormDTO form,
    MainLlm mainLlm,
    List<MainLlm> gatewayModels,
    JarInspector.Contents jar,
    boolean opened,
    String builtFrom,
    String builtBy,
    AirlockVersionRepository.Built.State state,
    String invalidReason,
    List<Borrowed> borrowed,
    List<BorrowedErrors> borrowedErrors,
    ClusterStatus clusterStatus) {

  /**
   * A borrowed tool the version lists ({@code BorrowedTool}), whether the airlock it names lends it
   * to this version's airlock now, and whether it lends it from a connector. Both are worked out
   * from the lending side's rows alone ({@code LendingState#lentTo}, {@code
   * LendingState#connectorsLendingTo}), so they are false alike whether that airlock does not
   * exist, has no such tool, lends it to someone else or names a lending version that cannot lend:
   * the version's page tells a developer nothing more of another team's airlock than whether it
   * lends, and from what.
   *
   * @param name as the version lists it, {@code <airlock>/<tool>}
   * @param airlock the lending airlock's id, as the name gives it
   * @param outside lent now from a connector, so the tool is an outside tool server's; false for a
   *     tool that is not lent
   */
  public record Borrowed(String name, String airlock, boolean lent, boolean outside) {}

  /**
   * The errors of the version's borrowed tools since it was created, over the last day at most, of
   * one lending airlock: its borrowed calls that failed and the tools it could not offer, as its
   * own exchange lines record them ({@code AuditRepository#borrowedErrors}). The borrowing team's
   * own lines, which say no more of the lending side than its own pod logged.
   *
   * @param airlock the lending airlock's id
   * @param errors the count of each error word, such as {@code not_lent} or {@code failed}, by word
   */
  public record BorrowedErrors(String airlock, Map<String, Long> errors) {}

  /**
   * What the controller wrote on the version's AirlockVersion after its last pass, as it wrote it.
   *
   * @param phase {@code Pending}, {@code Ready} or {@code Invalid}
   * @param problems its sentences, each naming the resource and the field: why it is held back,
   *     when Invalid, or what it serves without; empty when none
   */
  public record ClusterStatus(String phase, List<String> problems) {
    public ClusterStatus {
      problems = problems == null ? List.of() : List.copyOf(problems);
    }
  }

  /** The same version with these errors of its borrowed tools ({@link #borrowedErrors}). */
  public AirlockVersion withBorrowedErrors(List<BorrowedErrors> errors) {
    return new AirlockVersion(
        airlockId,
        version,
        description,
        revision,
        endpoint,
        createdBy,
        createdByName,
        createdAt,
        updatedAt,
        form,
        mainLlm,
        gatewayModels,
        jar,
        opened,
        builtFrom,
        builtBy,
        state,
        invalidReason,
        borrowed,
        errors,
        clusterStatus);
  }

  /** The same version with this state from the cluster ({@link #clusterStatus}). */
  public AirlockVersion withClusterStatus(ClusterStatus status) {
    return new AirlockVersion(
        airlockId,
        version,
        description,
        revision,
        endpoint,
        createdBy,
        createdByName,
        createdAt,
        updatedAt,
        form,
        mainLlm,
        gatewayModels,
        jar,
        opened,
        builtFrom,
        builtBy,
        state,
        invalidReason,
        borrowed,
        borrowedErrors,
        status);
  }

  /**
   * @param from where it is defined: {@code version}, {@code airlock}, {@code space} or {@code
   *     global}
   */
  public record MainLlm(String id, String provider, String url, String model, String from) {

    /** The nearest level's LLM of that id, as the controller resolves it; null for none. */
    public static MainLlm of(String id, Map<String, List<Llm>> nearestFirst) {
      return nearestFirst.entrySet().stream()
          .flatMap(level ->
              level.getValue().stream()
                  .filter(llm -> llm.id().equals(id))
                  .map(llm ->
                      new MainLlm(id, llm.provider(), llm.url(), llm.model(), level.getKey())))
          .findFirst()
          .orElse(null);
    }
  }
}
