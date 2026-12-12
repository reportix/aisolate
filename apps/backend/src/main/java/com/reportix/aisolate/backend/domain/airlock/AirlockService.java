package com.reportix.aisolate.backend.domain.airlock;

import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.builder.BuiltVersionRecheck;
import com.reportix.aisolate.backend.domain.builder.Effective;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingChecks;
import com.reportix.aisolate.backend.domain.lending.LendingRecord;
import com.reportix.aisolate.backend.domain.lending.LendingState;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterSyncService;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.ConnectorRules;
import com.reportix.aisolate.config.DataSource;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.identity.IdentityProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Airlocks and their versions as the AIsolate UI edits them, always inside one space, and the
 * versions a deploy saves with their code. A save that brings data source credentials, a model's
 * API key or a tool server's client secret stores them in one transaction with the row: the row,
 * the Airlock resource, the Secrets, then their names in the row ({@link DataSourceSecrets}), last
 * of the save, after every refusal. A version holds no credential. Every save marks its transaction
 * for the lending record ({@link LendingRecord#changed}), which compares what is lent, and the
 * models of the versions that borrow, just before it commits.
 *
 * <p>Every version it answers says which of its borrowed tools are lent to its airlock now, and
 * which of those from a connector ({@link AirlockVersion#borrowed}), worked out from the lending
 * side's rows alone ({@link LendingState#lentTo}, {@link LendingState#connectorsLendingTo}): the
 * airlock a borrowed name names is never looked up, so the answer is the same whether it exists or
 * not.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AirlockService {

  /**
   * How far back the errors of a version's borrowed tools are counted at most: the last day, and
   * never before the version was created ({@link #withBorrowedErrors}).
   */
  static final Duration BORROWED_ERRORS = Duration.ofHours(24);

  private final SpaceRepository spaces;
  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final GlobalRepository globals;
  private final JsonMapper json;
  private final IdentityProperties properties;
  private final ClusterSyncService clusterSync;
  private final DataSourceSecrets secrets;
  private final BuiltVersionRecheck builtVersions;
  private final LendingChecks lendingChecks;
  private final LendingRecord record;
  private final LendingState lending;
  private final AuditRepository audit;
  private final TransactionOperations transactions;
  private final Clock clock;

  public List<Airlock> listAirlocks(String spaceId) {
    spaces.require(spaceId);
    return airlocks.list(spaceId);
  }

  public Airlock findAirlock(String spaceId, String id) {
    return airlocks.require(spaceId, id);
  }

  /**
   * The airlock without versions: they are added on its page, or by a deploy. Its space's roles may
   * ask it; it adds the roles the form names, none by default, and admits the callers the form
   * names, else any caller. Airlock ids are global, unique across the install. An id derived from
   * the name steps past a cluster name as past a taken id, since the form has no id field to fix it
   * in. A lending is held to the airlock's versions ({@link LendingChecks#lendingProblems}): a new
   * airlock has none, so it lends once a version is saved.
   *
   * @throws ConflictException the id is taken, or would collide
   */
  public Airlock createAirlock(String spaceId, AirlockFormDTO submitted, Creator actor) {
    return createAirlock(spaceId, submitted, actor, true);
  }

  /**
   * {@link #createAirlock(String, AirlockFormDTO, Creator)}, the lending checked or not.
   *
   * @param checkLending false for a deploy, which saves its version after the airlock and checks
   *     the lending against it at the end of its own transaction
   */
  public Airlock createAirlock(
      String spaceId, AirlockFormDTO submitted, Creator actor, boolean checkLending) {
    spaces.require(spaceId);
    return transactions.execute(status -> {
      spaces.lockNames();
      AirlockFormDTO form =
          submitted
              .withIdFromName(
                  spaceId,
                  id ->
                      airlocks.find(id).isPresent()
                          || clusterNameHolder(spaceId + "-" + id).isPresent())
              .withDefaultCallers();
      DataSourceSecrets.Owner owner = DataSourceSecrets.Owner.ofAirlock(spaceId, form.id());
      List<String> errors = new ArrayList<>(form.validate());
      if (form.id() != null && form.id().length() > Names.maxAirlockId(spaceId)) {
        errors.add(
            "id: at most "
                + Names.maxAirlockId(spaceId)
                + " characters in the space "
                + spaceId
                + ": its versions run as <space>-<airlock>-<version>-mcp-server, and Kubernetes"
                + " allows "
                + Names.MAX_NAME);
      }
      errors.addAll(secrets.problems(owner, form.llms(), List.of()));
      errors.addAll(secrets.problems(owner, form.toolServers(), List.of()));
      secrets.requireValid(owner, errors, form.dataSources(), List.of());
      airlocks
          .find(form.id())
          .ifPresent(taken -> {
            throw ConflictException.airlockTaken(form.id(), spaceId, taken.spaceId());
          });
      clusterNameHolder(spaceId + "-" + form.id())
          .ifPresent(other -> {
            throw ConflictException.collision("id", "id", form.id(), other);
          });
      Airlock inserted = airlocks.insert(spaceId, form, actor);
      record.changed();
      if (checkLending) {
        requireLendingHolds(inserted);
      }
      return storeCredentials(inserted, form, owner);
    });
  }

  /**
   * Cluster objects are named {@code <space>-…}, {@code <space>-<airlock>-…} and {@code
   * <space>-<airlock>-<version>-…}, and every id allows dashes, so {@code ab} with {@code cd-ef}
   * and {@code ab-cd} with {@code ef} would share them, as would {@code ab}/{@code cd-ef}/{@code
   * gh-ij} and {@code ab-cd}/{@code ef-gh}/{@code ij}: whichever comes second is refused. The
   * naming stays; the check runs once, on create.
   *
   * @return the airlock or version already named so, as a message names it: {@code the airlock ef
   *     in space ab-cd}
   */
  public Optional<String> clusterNameOwner(String name) {
    return airlocks
        .findByClusterName(name)
        .map(other -> "the airlock " + other.id() + " in space " + other.spaceId())
        .or(() -> versions.findByClusterName(name).map(AirlockService::describe));
  }

  /** {@link #clusterNameOwner}, or the space whose id is the name. */
  private Optional<String> clusterNameHolder(String name) {
    return clusterNameOwner(name)
        .or(() -> spaces.find(name).map(space -> "the space " + space.id()));
  }

  private static String describe(AirlockVersionRepository.Row version) {
    return "the version " + version.label() + " in space " + version.spaceId();
  }

  /**
   * Saves the airlock in place; its id is its endpoint path and stays; its revision counts the
   * save. Its own roles may be none; unlike a create, a save names its callers: a list left empty
   * is refused, never widened. The stored row is read locked, so a concurrent save cannot keep a
   * Secret this one replaces. A save that would leave a version of it without what it resolves
   * today (its LLM, a data source its code reads) is refused ({@link
   * #requireVersionsStillResolve}), and so is a lending that does not hold over its versions
   * ({@link LendingChecks#lendingProblems}), and one that drops a tool server a connector of it
   * names ({@link #connectorsLosing}). The form's lending replaces the stored one whole: a form
   * without one lends nothing.
   *
   * @param ifMatch the {@code updated_at} the form was read at, or null ({@link
   *     ConflictException#requireUnchanged})
   */
  public Airlock updateAirlock(
      String spaceId, String id, AirlockFormDTO submitted, String ifMatch) {
    return updateAirlock(spaceId, id, submitted, ifMatch, true);
  }

  /**
   * {@link #updateAirlock(String, String, AirlockFormDTO, String)}, the lending checked or not.
   *
   * @param checkLending false for a deploy, which saves its version after the airlock and checks
   *     the lending against it at the end of its own transaction
   */
  public Airlock updateAirlock(
      String spaceId, String id, AirlockFormDTO submitted, String ifMatch, boolean checkLending) {
    DataSourceSecrets.Owner owner = DataSourceSecrets.Owner.ofAirlock(spaceId, id);
    return transactions.execute(status -> {
      Airlock stored = airlocks.lock(spaceId, id);
      if (!id.equals(submitted.id())) {
        throw new InvalidFormException(List.of("id: cannot be changed"));
      }
      ConflictException.requireUnchanged("updated_at", ifMatch, stored.updatedAt());
      AirlockFormDTO form =
          submitted
              .withDataSources(
                  DataSourceSecrets.keepRefs(stored.dataSources(), submitted.dataSources()))
              .withLlms(DataSourceSecrets.keepRefs(stored.llms(), submitted.llms()))
              .withToolServers(
                  DataSourceSecrets.keepRefs(stored.toolServers(), submitted.toolServers()));
      List<String> errors = new ArrayList<>(form.validate());
      errors.addAll(secrets.problems(owner, form.llms(), stored.llms()));
      errors.addAll(secrets.problems(owner, form.toolServers(), stored.toolServers()));
      // With the form's own, before any write: a rename is a new id that asks for its secret and an
      // old one a connector names, and the person is told both at once.
      errors.addAll(connectorsLosing(stored, form));
      secrets.requireValid(owner, errors, form.dataSources(), stored.dataSources());
      Space space = spaces.require(spaceId);
      Airlock updated = airlocks.update(id, form);
      record.changed();
      requireVersionsStillResolve(
          space, space, List.of(stored), airlock -> updated, "on the space", "space or version");
      if (checkLending) {
        requireLendingHolds(updated);
      }
      Airlock saved = storeCredentials(updated, form, owner);
      secrets.publishReplaced(stored.dataSources(), saved.dataSources());
      secrets.publishReplaced(stored.llms(), saved.llms());
      secrets.publishReplaced(stored.toolServers(), saved.toolServers());
      return saved;
    });
  }

  /**
   * Section 4.5's third sentence: one for each connector of the airlock, in the order of the
   * versions' names, that names a tool server the stored airlock defines and the form no longer
   * lists. Under another id, the same address is a removal and an addition. The versions are read
   * under the airlock's lock, which a version's save takes first ({@link #createVersion}, {@link
   * #updateVersion}), so none starts naming the tool server while this save drops it. A connector
   * that names one the stored airlock does not define is not this save's to refuse.
   *
   * @param stored the airlock as stored, read locked
   */
  private List<String> connectorsLosing(Airlock stored, AirlockFormDTO form) {
    Set<String> dropped =
        stored.toolServers().stream().map(ToolServerFormDTO::id).collect(Collectors.toSet());
    form.toolServers().stream().map(ToolServerFormDTO::id).forEach(dropped::remove);
    if (dropped.isEmpty()) {
      return List.of();
    }
    List<String> problems = new ArrayList<>();
    for (AirlockVersionRepository.Row row : versions.list(stored.id())) {
      VersionFormDTO version = VersionFormDTO.from(row, json);
      if (version.isConnector() && dropped.contains(version.connector().toolServer())) {
        problems.add(
            "toolServers "
                + version.connector().toolServer()
                + " is used by the connector "
                + row.version()
                + "; take the version out first");
      }
    }
    return problems;
  }

  /**
   * The airlock's versions, each with its borrowed tools and whether each is lent, worked out once
   * for them all; without the errors of their borrowed tools ({@link AirlockVersion#borrowedErrors}
   * null), which the single version's answer alone reads.
   */
  public List<AirlockVersion> listVersions(String spaceId, String airlockId) {
    Airlock airlock = airlocks.require(spaceId, airlockId);
    Space space = spaces.require(spaceId);
    GlobalDocument global = globals.document();
    List<AirlockVersionRepository.Row> rows = versions.list(airlockId);
    List<VersionFormDTO> forms = rows.stream().map(row -> VersionFormDTO.from(row, json)).toList();
    LentNow lent = lentTo(airlock, forms);
    return IntStream.range(0, rows.size())
        .mapToObj(i -> buildVersion(rows.get(i), forms.get(i), airlock, space, global, lent))
        .toList();
  }

  /**
   * One version, with its borrowed tools, whether each is lent, and their errors since it was
   * created, over the last day at most ({@link #withBorrowedErrors}); a connector with its state as
   * the controller last reported it for its current spec ({@link #withClusterStatus}), which only
   * this answer reads.
   */
  public AirlockVersion findVersion(String spaceId, String airlockId, String version) {
    Airlock airlock = airlocks.require(spaceId, airlockId);
    AirlockVersionRepository.Row row = requireVersion(airlockId, version);
    AirlockVersion found = buildVersion(row, airlock, spaces.require(spaceId), globals.document());
    return withClusterStatus(withBorrowedErrors(spaceId, found));
  }

  /**
   * A version saved in the AIsolate UI: no code until a deploy brings it. Answered as {@link
   * #findVersion} answers it, once saved, but for a connector's state: the cluster holds no version
   * before the sync of its create, which comes after this answer, so there is none to read.
   */
  public AirlockVersion createVersion(
      String spaceId, String airlockId, VersionFormDTO form, Creator actor) {
    return withBorrowedErrors(spaceId, createVersion(spaceId, airlockId, form, null, actor));
  }

  /**
   * A new version at revision 1, on its own endpoint, under a name no version of the install has. A
   * name and its LLM are enough for a chat version: no prompt is the default one ({@link
   * VersionFormDTO#DEFAULT_PROMPT}). A gateway needs a name and its models. A connector needs a
   * name, one of its airlock's tool servers and its tools, and has no endpoint. A chat version's
   * borrowed tools are held to what is lent to the airlock ({@link LendingChecks#borrowing}). The
   * version is checked against its airlock read under the airlock's lock, as a version's save reads
   * it, after the names lock ({@code PublicationService}'s one order): the airlock's own save,
   * which holds that lock, refuses to drop a tool server a connector names ({@link
   * #connectorsLosing}), so a connector is never created naming one a save is taking away.
   *
   * @param code what a deploy brings; null for none
   * @return without the errors of its borrowed tools, which a deploy, saving it inside its own
   *     transaction, has no use for
   * @throws ConflictException the name is taken on the airlock, or would collide
   */
  public AirlockVersion createVersion(
      String spaceId,
      String airlockId,
      VersionFormDTO submitted,
      AirlockVersionRepository.Code code,
      Creator actor) {
    VersionFormDTO form = submitted.withDefaultPrompt();
    // Another space's airlock is a 404 before any lock, which would hold its row until then.
    airlocks.require(spaceId, airlockId);
    Space space = spaces.require(spaceId);
    GlobalDocument global = globals.document();
    return transactions.execute(status -> {
      spaces.lockNames();
      Airlock airlock = airlocks.lock(spaceId, airlockId);
      List<String> errors =
          new ArrayList<>(
              validateVersion(global, space, airlock, form, code == null ? null : code.contents()));
      errors.addAll(borrowingProblems(airlock, form));
      if (!errors.isEmpty()) {
        throw new InvalidFormException(errors);
      }
      requireNameFree(spaceId, airlockId, form.version());
      AirlockVersionRepository.Row inserted = versions.insert(airlockId, form, code, actor);
      record.changed();
      return buildVersion(inserted, airlock, space, global);
    });
  }

  /**
   * A version edited in the AIsolate UI: its code stays. Answered as {@link #findVersion} answers
   * it, once saved, but for a connector's state: the sync that applies the save comes after this
   * answer, so the cluster still holds the spec before it, whose state would read as the saved
   * one's. The version's own read gives it once the controller has reported on the saved spec.
   *
   * @param ifMatch the {@code updated_at} the form was read at, or null ({@link
   *     ConflictException#requireUnchanged})
   */
  public AirlockVersion updateVersion(
      String spaceId, String airlockId, String version, VersionFormDTO form, String ifMatch) {
    return withBorrowedErrors(
        spaceId, updateVersion(spaceId, airlockId, version, form, null, ifMatch));
  }

  /**
   * Saves the version in place; its revision counts the save. Its name is fixed once created. The
   * stored row is read locked, as for an airlock. A version built in the AIsolate UI is not saved
   * here, by a developer's form or by a deploy: only its builder changes it, on the Build page, and
   * it takes no code of its own.
   *
   * <p>The versions built from it follow it: in the same transaction each is checked against it as
   * just saved ({@link BuiltVersionRecheck}), by a form's save and a deploy alike, so the space's
   * sync that follows the save renders what still fits with the new code and takes what does not
   * out of the cluster.
   *
   * <p>A save of the airlock's lending version that leaves out a tool its lending lends is refused
   * ({@link LendingChecks#droppedLentTools}): a tool leaves a borrower by the lending alone. So is
   * a chat version's borrowed tool that is not lent to the airlock ({@link
   * LendingChecks#borrowing}).
   *
   * @param code what a deploy brings in place of the stored code; null keeps it
   * @return without the errors of its borrowed tools, which a deploy, saving it inside its own
   *     transaction, has no use for
   */
  public AirlockVersion updateVersion(
      String spaceId,
      String airlockId,
      String version,
      VersionFormDTO submitted,
      AirlockVersionRepository.Code code,
      String ifMatch) {
    // Another space's airlock is a 404 before any lock, which would hold its row until then.
    airlocks.require(spaceId, airlockId);
    return transactions.execute(status -> {
      // Locked first, as the airlock's own save locks it before it reads the versions: a save of
      // the lending and a save of its version run one after the other, so neither is checked
      // against what the other is replacing. The airlock before the version, as every path that
      // takes both locks.
      Airlock airlock = airlocks.lock(spaceId, airlockId);
      AirlockVersionRepository.Row stored =
          versions
              .lock(airlockId, version)
              .orElseThrow(
                  () -> new AirlockNotFoundException(airlockId + "/" + version, "unknown version"));
      if (stored.built() != null) {
        throw new InvalidFormException(
            List.of("version: a built version is changed on the Build page"));
      }
      if (!version.equals(submitted.version())) {
        throw new InvalidFormException(List.of("version: cannot change; create a version"));
      }
      ConflictException.requireUnchanged("updated_at", ifMatch, stored.updatedAt());
      VersionFormDTO form = submitted.withDefaultPrompt();
      Space space = spaces.require(spaceId);
      GlobalDocument global = globals.document();
      List<String> errors =
          new ArrayList<>(
              validateVersion(
                  global, space, airlock, form, code == null ? stored.jar() : code.contents()));
      errors.addAll(lendingChecks.droppedLentTools(airlock, version, form.tools()));
      errors.addAll(borrowingProblems(airlock, form));
      if (!errors.isEmpty()) {
        throw new InvalidFormException(errors);
      }
      AirlockVersionRepository.Row saved = versions.update(airlockId, form, code);
      record.changed();
      builtVersions.recheck(spaceId, airlockId, version);
      return buildVersion(saved, airlock, space, global);
    });
  }

  /**
   * What section 4.3 of the lending design refuses of a chat version's borrowed tools ({@link
   * LendingChecks#borrowing}), in the form's words: {@code tools: } where the deploy says {@code
   * spec.tools }, and nothing else changed. A gateway runs no tool, so it borrows none, and its own
   * rules refuse every tool it lists; a connector borrows nothing, and its own rules refuse every
   * name with a {@code /}. A deploy reaches here having already refused, in the file's words
   * ({@code DeployService}), what is not lent; a lending withdrawn by another transaction between
   * the two reads makes this check answer in the form's words instead. Those words are the same
   * whatever the reason, so the one sentence still holds.
   */
  private List<String> borrowingProblems(Airlock airlock, VersionFormDTO form) {
    if (!form.isChat()) {
      return List.of();
    }
    return lendingChecks.borrowing(airlock, form.tools()).stream()
        .map(problem -> problem.replaceFirst("^spec\\.tools ", "tools: "))
        .toList();
  }

  /**
   * The form's own checks; its pods' names fit Kubernetes; its own tools and its handlers are its
   * code's, a borrowed tool ({@link BorrowedTool}) none of its code's, so a version without code
   * may list one; and what it resolves over its airlock, its space and the global level resolves
   * ({@link #unresolved}). A connector's are the loader's ({@link
   * ConnectorRules#connectorProblems}), over the document its form would write ({@link
   * Documents#asWritten}) and its airlock's tool servers: it runs no code and no model, so neither
   * is looked up.
   *
   * @param jar the version's code, the stored one or the one a deploy brings; null for none
   */
  static List<String> validateVersion(
      GlobalDocument global,
      Space space,
      Airlock airlock,
      VersionFormDTO form,
      JarInspector.Contents jar) {
    List<String> errors = new ArrayList<>(form.validate());
    String tooLong =
        form.version().isBlank()
            ? null
            : Names.clusterNameProblem(space.id(), airlock.id(), form.version());
    if (tooLong != null) {
      errors.add("version: " + tooLong);
    }
    if (form.isConnector()) {
      List<AirlockDocument.ToolServer> toolServers =
          airlock.toolServers().stream().map(ToolServerFormDTO::toToolServer).toList();
      errors.addAll(
          ConnectorRules.connectorProblems(
              Documents.asWritten(airlock.id(), form, jar), toolServers));
      return errors;
    }
    if (form.isGateway()) {
      // Its tools and handlers are the form's to refuse, once each; code it would never run, here.
      // Only a deploy brings code, and it brings none to a gateway: this is a version with code
      // made a gateway by its form.
      if (jar != null) {
        errors.add(
            "gateway: this version has code, and a gateway takes none; create the gateway as a"
                + " version of its own");
      }
    } else {
      checkCode(
          "tools",
          "a tool",
          // A name with a / is never the code's: a borrowed tool is the lending airlock's, and the
          // controller tells whether it is lent; the form refuses any other such name.
          form.tools().stream().filter(name -> !BorrowedTool.isBorrowed(name)).toList(),
          jar == null ? List.of() : jar.toolNames(),
          errors);
      checkCode(
          "context_preparators",
          "a context preparator",
          form.contextPreparators(),
          handlerNames(jar, "context_prep"),
          errors);
      checkCode(
          "memory_handlers",
          "a conversation memory",
          form.memoryHandlers(),
          handlerNames(jar, "memory"),
          errors);
      checkCode("verifiers", "a verifier", form.verifiers(), handlerNames(jar, "verifier"), errors);
    }
    unresolved(global, space, airlock, form, jar)
        .forEach(problem -> errors.add(problem.ownError()));
    return errors;
  }

  /**
   * Something a version resolves over itself, its airlock, its space and the global level, and
   * finds nowhere: the controller holds such a version back and it serves no one.
   *
   * @param field the field of a space or airlock save that would have taken it: {@code llms} or
   *     {@code data_sources}
   * @param lack what the version is left with, as a parent's refusal says it
   * @param ownError the version's own refusal
   */
  public record Unresolved(String field, String lack, String ownError) {}

  /** A version's LLMs by level, nearest first, as {@link AirlockVersion.MainLlm#of} reads them. */
  public static Map<String, List<Llm>> llmLevels(
      GlobalDocument global, Space space, Airlock airlock, VersionFormDTO form) {
    Map<String, List<Llm>> levels = new LinkedHashMap<>();
    levels.put("version", LlmFormDTO.toLlms(form.llms()));
    levels.putAll(airlockLlmLevels(global, space, airlock));
    return levels;
  }

  /**
   * The LLMs every version of the airlock sees, by level, nearest first: the airlock's, its space's
   * and the global ones. A version's own come before them ({@link #llmLevels}) and are seen by that
   * version alone.
   */
  public static Map<String, List<Llm>> airlockLlmLevels(
      GlobalDocument global, Space space, Airlock airlock) {
    Map<String, List<Llm>> levels = new LinkedHashMap<>();
    levels.put("airlock", LlmFormDTO.toLlms(airlock.llms()));
    levels.put("space", LlmFormDTO.toLlms(space.llms()));
    levels.put("global", global.spec().llms());
    return levels;
  }

  /**
   * The LLM that answers, or each model a gateway offers, is defined on the version, its airlock,
   * its space or globally; and every plugin of the code that names a data source, as each one with
   * entities must, names one the airlock, the space or the global level define: the tool server
   * refuses to start otherwise, whichever tools the model may call. Ids that code names at run time
   * ({@code aisolate.llm("nomic")}) are not checked. A connector resolves nothing: it runs no model
   * and no code.
   */
  static List<Unresolved> unresolved(
      GlobalDocument global,
      Space space,
      Airlock airlock,
      VersionFormDTO form,
      JarInspector.Contents jar) {
    if (form.isConnector()) {
      return List.of();
    }
    List<Unresolved> found = new ArrayList<>();
    Map<String, List<Llm>> levels = llmLevels(global, space, airlock, form);
    if (form.isGateway()) {
      // Each as the main model of a chat version, so a save that would take one away is refused in
      // the same words. A blank id is the form's to refuse, and a repeated one is told once.
      form.gateway().models().stream()
          .filter(id -> !id.isBlank())
          .distinct()
          .filter(id -> AirlockVersion.MainLlm.of(id, levels) == null)
          .map(id ->
              new Unresolved(
                  "llms",
                  "no model " + id,
                  "gateway.models: no model named " + id + " in this airlock's space or globally"))
          .forEach(found::add);
    } else if (!form.llm().isEmpty() && AirlockVersion.MainLlm.of(form.llm(), levels) == null) {
      found.add(
          new Unresolved(
              "llms",
              "no model " + form.llm(),
              "llm: no model named " + form.llm() + " in this airlock's space or globally"));
    }
    if (jar != null) {
      Set<String> defined =
          Stream.concat(
                  global.spec().dataSources().stream().map(DataSource::id),
                  Stream.of(space.dataSources(), airlock.dataSources())
                      .flatMap(List::stream)
                      .map(DataSourceFormDTO::id))
              .collect(Collectors.toSet());
      jar.tools().stream()
          .filter(tool -> tool.dataSource() != null && !defined.contains(tool.dataSource()))
          .map(tool ->
              new Unresolved(
                  "data_sources",
                  "no data source "
                      + tool.dataSource()
                      + ", which its plugin "
                      + tool.plugin()
                      + " reads",
                  "tools: plugin "
                      + tool.plugin()
                      + " reads data source "
                      + tool.dataSource()
                      + ", which this airlock does not define"))
          .distinct()
          .forEach(found::add);
    }
    return found;
  }

  /**
   * What a save leaves the versions beneath it without that they resolve today, each with the
   * versions it hits, by label ({@code space/airlock/version}). Problems a version already had are
   * not this save's. Each version counts for what it runs ({@link Effective}): a version built in
   * the AIsolate UI for the model its builder chose and the data sources the code it follows reads,
   * like any version; one that runs nothing (stopped, withdrawn or Invalid) for nothing, so it
   * keeps no model and no data source from being taken away.
   *
   * @param stored the airlocks beneath the save, as stored
   * @param edit each stored airlock as the save leaves it
   */
  public Map<Unresolved, Set<String>> lostBy(
      GlobalDocument globalBefore,
      GlobalDocument globalAfter,
      Space before,
      Space after,
      List<Airlock> stored,
      UnaryOperator<Airlock> edit) {
    Map<Unresolved, Set<String>> lost = new LinkedHashMap<>();
    for (Airlock airlock : stored) {
      Airlock edited = edit.apply(airlock);
      List<AirlockVersionRepository.Row> rows = versions.list(airlock.id());
      Map<String, AirlockVersionRepository.Row> byName =
          rows.stream()
              .collect(
                  Collectors.toMap(AirlockVersionRepository.Row::version, Function.identity()));
      for (AirlockVersionRepository.Row row : rows) {
        Optional<Effective> runs = Effective.of(row, byName::get);
        if (runs.isEmpty()) {
          continue;
        }
        VersionFormDTO form = runs.get().form();
        JarInspector.Contents jar = runs.get().jar();
        List<Unresolved> now = unresolved(globalBefore, before, airlock, form, jar);
        unresolved(globalAfter, after, edited, form, jar).stream()
            .filter(problem -> !now.contains(problem))
            .forEach(problem ->
                lost.computeIfAbsent(problem, p -> new TreeSet<>())
                    .add(airlock.label() + "/" + row.version()));
      }
    }
    return lost;
  }

  /**
   * Refuses a save of the space, or of one airlock, that would leave a version beneath it without
   * what it resolves today (its LLM, a data source its code reads): the controller would hold that
   * version back and it would serve no one, while the save itself looked applied.
   *
   * @param elsewhere where else a data source may be defined: {@code on the airlock}
   * @param theirs where else an LLM may be: {@code airlock or version}
   * @throws InvalidFormException one message per field, naming the versions
   */
  public void requireVersionsStillResolve(
      Space before,
      Space after,
      List<Airlock> stored,
      UnaryOperator<Airlock> edit,
      String elsewhere,
      String theirs) {
    GlobalDocument global = globals.document();
    Map<Unresolved, Set<String>> lost = lostBy(global, global, before, after, stored, edit);
    if (!lost.isEmpty()) {
      throw new InvalidFormException(
          lost.entrySet().stream()
              .map(entry ->
                  entry.getKey().field().equals("llms")
                      ? "llms: "
                          + joinNames(entry.getValue())
                          + " would have "
                          + entry.getKey().lack()
                          + "; define it on their "
                          + theirs
                          + " first"
                      : entry.getKey().field()
                          + ": "
                          + joinNames(entry.getValue())
                          + (entry.getValue().size() == 1 ? " would have " : " would each have ")
                          + entry.getKey().lack()
                          + "; keep it, or define it "
                          + elsewhere
                          + " first")
              .toList());
    }
  }

  /** {@code s/a/v1}, {@code s/a/v1 and s/b/v1}, {@code s/a/v1, s/b/v1 and s/c/v1}. */
  public static String joinNames(Collection<String> names) {
    List<String> all = List.copyOf(names);
    return all.size() == 1
        ? all.getFirst()
        : String.join(", ", all.subList(0, all.size() - 1)) + " and " + all.getLast();
  }

  /** Each listed name is one the code carries; blank names are the form's own error. */
  private static void checkCode(
      String field, String what, List<String> listed, List<String> inCode, List<String> errors) {
    Names.notInCode(what, listed, inCode).forEach(problem -> errors.add(field + ": " + problem));
  }

  private static List<String> handlerNames(JarInspector.Contents jar, String stage) {
    return jar == null ? List.of() : jar.handlerNames(stage);
  }

  /**
   * The name is free on the airlock, in full across the install (the full name is the version's
   * resource name) and as a cluster name. Whoever creates a version asks under {@link
   * SpaceRepository#lockNames}, so no two creates both pass.
   *
   * @throws ConflictException it is not
   */
  public void requireNameFree(String spaceId, String airlockId, String version) {
    if (versions.find(airlockId, version).isPresent()) {
      throw new ConflictException(
          "version", "A version named " + version + " already exists in this airlock.");
    }
    versions
        .findByFullName(airlockId + "-" + version, airlockId)
        .map(AirlockService::describe)
        .or(() -> clusterNameHolder(spaceId + "-" + airlockId + "-" + version))
        .ifPresent(other -> {
          throw ConflictException.collision("version", "name", version, other);
        });
  }

  /**
   * Refuses the airlock's lending when it does not hold over its versions. Called after the row is
   * written and before its credentials are: the last check of the save, ahead of the cluster's
   * Secrets, so a refusal leaves none behind.
   *
   * @throws InvalidFormException each sentence of {@link LendingChecks#lendingProblems}
   */
  private void requireLendingHolds(Airlock saved) {
    List<String> problems = lendingChecks.lendingProblems(saved);
    if (!problems.isEmpty()) {
      throw new InvalidFormException(problems);
    }
  }

  /**
   * The Secrets of the logins, then of the models' keys, then of the tool servers' client secrets,
   * each kind's names written to the row before the next kind's Secrets are made.
   */
  private Airlock storeCredentials(
      Airlock airlock, AirlockFormDTO form, DataSourceSecrets.Owner owner) {
    Airlock withLogins =
        secrets.storeIfAny(
            owner,
            form.dataSources(),
            airlock,
            () -> clusterSync.findOrCreate(Documents.toAirlock(airlock)),
            refs -> airlocks.updateDataSources(airlock.id(), refs));
    Airlock withKeys =
        secrets.storeIfAny(
            owner,
            form.llms(),
            withLogins,
            () -> clusterSync.findOrCreate(Documents.toAirlock(withLogins)),
            refs -> airlocks.updateLlms(airlock.id(), refs));
    return secrets.storeIfAny(
        owner,
        form.toolServers(),
        withKeys,
        () -> clusterSync.findOrCreate(Documents.toAirlock(withKeys)),
        refs -> airlocks.updateToolServers(airlock.id(), refs));
  }

  private AirlockVersionRepository.Row requireVersion(String airlockId, String version) {
    return versions
        .find(airlockId, version)
        .orElseThrow(
            () -> new AirlockNotFoundException(airlockId + "/" + version, "unknown version"));
  }

  /**
   * What is lent to an airlock now, by lending airlock, and which of those airlocks lend it from a
   * connector: one read of the lending side's rows ({@link LendingState#lent}).
   *
   * @param tools what is lent, by lending airlock ({@link LendingState#lentTo})
   * @param connectors the lending airlocks whose lending version is a connector ({@link
   *     LendingState#connectorsLendingTo})
   */
  private record LentNow(Map<String, List<String>> tools, Set<String> connectors) {

    static final LentNow NOTHING = new LentNow(Map.of(), Set.of());

    /** The airlock the borrowed tool names lends that tool now. */
    boolean lends(BorrowedTool tool) {
      return tools.getOrDefault(tool.airlock(), List.of()).contains(tool.tool());
    }

    /** It lends that tool now from a connector: the tool is an outside tool server's. */
    boolean outside(BorrowedTool tool) {
      return lends(tool) && connectors.contains(tool.airlock());
    }
  }

  /**
   * What is lent to the airlock now, and from which connectors ({@link LentNow}), when one of the
   * versions lists a borrowed tool ({@link BorrowedTool#parse}); nothing when none does. Called
   * once per answer, a list's included: one read of every lending of the install, which gives both
   * and never reads the airlock a borrowed name names.
   *
   * @param forms the versions' forms, as the answer's {@link #buildVersion} takes them
   */
  private LentNow lentTo(Airlock airlock, List<VersionFormDTO> forms) {
    boolean borrows =
        forms.stream()
            .flatMap(form -> form.tools().stream())
            .anyMatch(name -> BorrowedTool.parse(name) != null);
    if (!borrows) {
      return LentNow.NOTHING;
    }
    List<LendingState.Lent> now = lending.lent();
    return new LentNow(
        LendingState.lentTo(now, airlock.spaceId(), airlock.id()),
        LendingState.connectorsLendingTo(now, airlock.spaceId(), airlock.id()));
  }

  /**
   * Each borrowed tool the form lists, in its order, lent when the airlock its name names lends
   * that tool to this one now, and outside when it lends it from a connector. A name with a {@code
   * /} that is no borrowed tool names nothing; the form refuses it on a save.
   *
   * @param lent what is lent to the version's airlock ({@link #lentTo})
   */
  private static List<AirlockVersion.Borrowed> borrowed(VersionFormDTO form, LentNow lent) {
    List<AirlockVersion.Borrowed> borrowed = new ArrayList<>();
    for (String name : form.tools()) {
      BorrowedTool tool = BorrowedTool.parse(name);
      if (tool != null) {
        borrowed.add(
            new AirlockVersion.Borrowed(
                name, tool.airlock(), lent.lends(tool), lent.outside(tool)));
      }
    }
    return List.copyOf(borrowed);
  }

  /**
   * The version as its single answer gives it: with the errors of its borrowed tools ({@link
   * AuditRepository#borrowedErrors}), read as the audit's writer, as every count of the audit is,
   * in a transaction of its own. They are counted since the later of a day ago and the version's
   * creation: a version created again under a name answers none of the former one's errors, which
   * its lines, keyed by the name, would otherwise give it.
   *
   * <p>A read that fails answers the errors as null, never an error: a save calls it once its own
   * transaction has committed, so the save took effect, and a create sent again would meet 409.
   *
   * @throws IllegalStateException inside a transaction, which would hold the audit's role to its
   *     end
   */
  private AirlockVersion withBorrowedErrors(String spaceId, AirlockVersion version) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException(
          "the errors of a version's borrowed tools are not read inside a transaction: it would"
              + " hold the audit's role to its end");
    }
    Instant dayAgo = clock.instant().minus(BORROWED_ERRORS);
    Instant created = version.createdAt().toInstant();
    Instant since = created.isAfter(dayAgo) ? created : dayAgo;
    List<AirlockVersion.BorrowedErrors> errors;
    try {
      errors =
          transactions.execute(status -> {
            audit.becomeWriter();
            return audit.borrowedErrors(spaceId, version.airlockId(), version.version(), since);
          });
    } catch (RuntimeException e) {
      log.warn(
          "the errors of version {}/{}/{}'s borrowed tools could not be read: answered as null",
          spaceId,
          version.airlockId(),
          version.version(),
          e);
      errors = null;
    }
    return version.withBorrowedErrors(errors);
  }

  /**
   * A connector with its state as the controller last reported it for the spec its AirlockVersion
   * holds ({@link ClusterSyncService#statusOf}), which its page shows; any other version as it is,
   * without asking the cluster. Read by {@link #findVersion} alone, outside any transaction, as
   * {@link #withBorrowedErrors}: no row stays locked while the API server answers. A save's answer
   * comes before its sync, so the cluster holds no state of what it saved. Without a state, the
   * answer says none.
   */
  private AirlockVersion withClusterStatus(AirlockVersion version) {
    if (!version.form().isConnector()) {
      return version;
    }
    // Its resource's name, as AirlockVersionRepository.Row#name gives it
    return clusterSync
        .statusOf(version.airlockId() + "-" + version.version())
        .map(version::withClusterStatus)
        .orElse(version);
  }

  /**
   * {@link #buildVersion(AirlockVersionRepository.Row, VersionFormDTO, Airlock, Space,
   * GlobalDocument, LentNow)} for one version: its form read once, for what is lent and for the
   * answer.
   */
  private AirlockVersion buildVersion(
      AirlockVersionRepository.Row row, Airlock airlock, Space space, GlobalDocument global) {
    VersionFormDTO form = VersionFormDTO.from(row, json);
    return buildVersion(row, form, airlock, space, global, lentTo(airlock, List.of(form)));
  }

  /**
   * The stored version with the LLM its {@code llm} names, or the models a gateway offers, as the
   * controller resolves them, and its borrowed tools; without the errors of its borrowed tools,
   * which {@link #withBorrowedErrors} adds to a single version's answer, nor a connector's state,
   * which {@link #withClusterStatus} adds to {@link #findVersion}'s alone. A connector is never
   * asked, so it has no endpoint, and runs no model.
   *
   * @param form the row's form ({@link VersionFormDTO#from}), read once per answer
   * @param lent what is lent to the version's airlock, and from which connectors ({@link #lentTo})
   */
  private AirlockVersion buildVersion(
      AirlockVersionRepository.Row row,
      VersionFormDTO form,
      Airlock airlock,
      Space space,
      GlobalDocument global,
      LentNow lent) {
    AirlockVersionRepository.Built built = row.built();
    Map<String, List<Llm>> levels = llmLevels(global, space, airlock, form);
    boolean gateway = form.isGateway();
    boolean chat = form.isChat();
    return new AirlockVersion(
        row.airlockId(),
        row.version(),
        row.description(),
        row.revision(),
        chat
            ? properties.chatEndpoint(row.spaceId(), row.airlockId(), row.version())
            : gateway
                ? properties.gatewayEndpoint(row.spaceId(), row.airlockId(), row.version())
                : null,
        row.createdBy(),
        row.createdByName(),
        row.createdAt(),
        row.updatedAt(),
        form,
        chat ? AirlockVersion.MainLlm.of(form.llm(), levels) : null,
        gateway
            ? form.gateway().models().stream()
                .map(id ->
                    Optional.ofNullable(AirlockVersion.MainLlm.of(id, levels))
                        .orElseGet(() -> new AirlockVersion.MainLlm(id, null, null, null, null)))
                .toList()
            : null,
        row.jar(),
        row.opened(),
        built == null ? null : built.from(),
        built == null ? null : built.by(),
        built == null ? null : built.state(),
        built == null ? null : built.invalidReason(),
        borrowed(form, lent),
        null,
        null);
  }
}
