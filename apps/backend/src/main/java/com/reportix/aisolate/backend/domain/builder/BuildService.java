package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.ConflictException;
import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingRecord;
import com.reportix.aisolate.backend.domain.lending.LendingState;
import com.reportix.aisolate.backend.domain.lending.LendingState.Lent;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.builder.BuilderProperties;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.identity.Emails;
import com.reportix.aisolate.identity.IdentityProperties;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * Building versions from those a developer opened: the switch that opens a version for building,
 * what an opened version offers the builders of its space, and the versions built from it, which
 * their builders save and those who build in the space read as far as they are theirs to read.
 * Every step is recorded in {@link VersionEvents} in the transaction that takes it, and a build or
 * a save marks it for the lending record ({@link LendingRecord#changed}): a built version may
 * borrow.
 *
 * <p>Whose a built version is is told by its builder's e-mail alone. A builder who is no developer
 * of the space reaches only their own, and what is not theirs is answered as what does not exist
 * ({@link #requireOwn}); a developer and the admin read every built version of the space and change
 * none they did not build.
 */
@Service
@RequiredArgsConstructor
public class BuildService {

  private static final String OPENED_FOR_BUILDING = " opened for building";

  private final SpaceRepository spaces;
  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final GlobalRepository globals;
  private final AirlockService airlockService;
  private final VersionEvents events;
  private final LendingRecord record;
  private final LendingState lending;
  private final Access access;
  private final BuilderProperties properties;
  private final IdentityProperties identity;
  private final TransactionOperations transactions;
  private final JsonMapper json;

  /**
   * Opens the version for building, or closes it, with its record in one transaction. A version
   * already as asked stays as it is and nothing is recorded. Closing stops new builds from it;
   * versions built from it keep running. The switch is no save and no part of any document: the
   * version keeps its revision and {@code updated_at}, and nothing is applied to the cluster.
   *
   * @throws AirlockNotFoundException the airlock is not in the space, or has no such version
   * @throws InvalidFormException it cannot be opened ({@link BuildRules#openProblems})
   */
  public AirlockVersion setOpened(
      String spaceId, String airlockId, String version, boolean opened) {
    airlocks.require(spaceId, airlockId);
    transactions.executeWithoutResult(status -> {
      Row row =
          versions
              .lock(airlockId, version)
              .orElseThrow(
                  () -> new AirlockNotFoundException(airlockId + "/" + version, "unknown version"));
      if (row.opened() == opened) {
        return;
      }
      if (opened) {
        List<String> problems = BuildRules.openProblems(row);
        if (!problems.isEmpty()) {
          throw new InvalidFormException(problems);
        }
      }
      versions.setOpened(airlockId, version, opened);
      events.record(
          access.actor(),
          opened ? Action.OPENED : Action.CLOSED,
          spaceId,
          airlockId,
          version,
          null,
          null);
    });
    return airlockService.findVersion(spaceId, airlockId, version);
  }

  /**
   * Builds a draft from an opened version, with its record, in one transaction. The draft is its
   * caller's: its builder is the caller's e-mail, who is its first tester. It holds what the form
   * sent and no code: it follows the opened version.
   *
   * <p>The names lock first, as every create of the install takes it, before any row ({@code
   * PublicationService}): a build creates a version. Then the space's row, so two builds in one
   * space count the builder's running drafts one after the other and the limit holds when both come
   * at once; then the version followed.
   *
   * @throws InvalidFormException the caller's token carries no e-mail; the form breaks a rule; or
   *     {@code from} names nothing the caller may build from ({@link #followed})
   * @throws ConflictException the builder runs as many drafts in the space as a builder may; the
   *     name is taken, or would collide
   */
  public BuiltVersionDTO build(String spaceId, BuildFormDTO form) {
    String builder = access.callerEmail();
    if (builder == null) {
      // A version is its builder's by e-mail alone: built without one it would be nobody's.
      throw new InvalidFormException(List.of("your token carries no e-mail"));
    }
    return transactions.execute(status -> {
      // Before any row: taken after the space's, it closed a ring with the reset, which holds the
      // spaces, and a create, which holds the names lock and waits for one of them.
      spaces.lockNames();
      Space space = spaces.lock(spaceId);
      List<String> testers = form.testersWith(builder);
      List<String> errors = new ArrayList<>(form.validate(properties.maxPromptChars()));
      errors.addAll(BuildFormDTO.testerProblems(testers));
      // What the form itself gets wrong about from is said once, by the form.
      boolean named =
          !form.airlockId().isEmpty()
              && !form.from().isEmpty()
              && !form.from().equals(form.version());
      Airlock airlock = named ? airlocks.find(form.airlockId()).orElse(null) : null;
      Row followed = named ? followed(spaceId, airlock, form, builder, errors) : null;
      GlobalDocument global = globals.document();
      if (followed != null) {
        errors.addAll(
            BuildRules.fitProblems(followed, global, space, airlock, form.llm(), form.tools()));
        String tooLong =
            form.version().isEmpty()
                ? null
                : Names.clusterNameProblem(spaceId, airlock.id(), form.version());
        if (tooLong != null) {
          errors.add("version: " + tooLong);
        }
      }
      if (!errors.isEmpty()) {
        throw new InvalidFormException(errors);
      }
      BuildRules.requireRoomForADraft(
          versions.countRunningDrafts(spaceId, builder), properties.maxDrafts());
      requireNameFree(space, airlock.id(), form.version());
      Row built =
          versions.insertBuilt(
              airlock.id(),
              form.toDefinition(),
              followed.version(),
              builder,
              testers,
              access.creator());
      record.changed();
      events.record(
          access.actor(),
          Action.BUILT,
          spaceId,
          built.airlockId(),
          built.version(),
          builder,
          "from " + form.from());
      return describe(space, airlock, built, followed, global, lending.lent());
    });
  }

  /**
   * {@link AirlockService#requireNameFree}, whose refusal names what took the name: a version, an
   * airlock or a space anywhere in the install. A caller who is neither a developer of the space
   * nor the admin is told the name is taken and no more, whatever took it.
   *
   * @throws ConflictException the name is taken, or would collide
   */
  private void requireNameFree(Space space, String airlockId, String version) {
    try {
      airlockService.requireNameFree(space.id(), airlockId, version);
    } catch (ConflictException taken) {
      if (access.developsOrAdmin(space)) {
        throw taken;
      }
      throw new ConflictException("version", "the name " + version + " is taken");
    }
  }

  /**
   * The opened version a build from the form's {@code from} follows, its row locked until the build
   * ends, so that it is opened when the draft is stored: a closing that comes at the same moment
   * either refuses the build or finds the draft already built. {@code from} names a developer's
   * version of the airlock that is opened now, or a published version the caller built, which
   * stands for the opened version it follows while that one is still opened. Everything else is
   * refused in the same words, whether it exists or not: an airlock that is not this space's, a
   * version that is closed, a draft, someone else's version.
   *
   * @param airlock the airlock the form names, wherever it lives; null for none
   * @param errors takes the refusal, naming {@code from}
   * @return null when refused
   */
  private Row followed(
      String spaceId, Airlock airlock, BuildFormDTO form, String builder, List<String> errors) {
    String refusal =
        "from: " + form.from() + " is not a version of " + form.airlockId() + OPENED_FOR_BUILDING;
    Row from =
        airlock == null || !airlock.spaceId().equals(spaceId)
            ? null
            : versions.find(airlock.id(), form.from()).orElse(null);
    String follows = null;
    if (from != null && from.built() == null) {
      follows = from.version();
    } else if (from != null
        && from.built().state() == Built.State.PUBLISHED
        && builder.equals(Emails.lower(from.built().by()))) {
      follows = from.built().from();
      refusal =
          "from: "
              + follows
              + ", which "
              + from.version()
              + " follows, is not"
              + OPENED_FOR_BUILDING
              + " any more";
    }
    Row opened = follows == null ? null : versions.lock(airlock.id(), follows).orElse(null);
    // A built version is never opened, so what is opened here is a developer's version.
    if (opened == null || !opened.opened()) {
      errors.add(refusal);
      return null;
    }
    return opened;
  }

  /**
   * Saves a draft in place, by its builder and nobody else: a developer and the admin review and
   * withdraw a version they did not build, and never edit it. Its name, its airlock and the version
   * it follows stay. What is saved fits the version it follows as that one is now, opened still or
   * closed since; a save that fits a draft that was Invalid repairs it, which is recorded.
   *
   * @param ifMatch the {@code updated_at} the form was read at, or null ({@link
   *     ConflictException#requireUnchanged})
   * @throws AirlockNotFoundException no such built version in the space, or not the caller's
   * @throws InvalidFormException the form names another version, airlock or {@code from}, or breaks
   *     a rule
   * @throws ConflictException it is no draft any more; or it was saved since it was read
   */
  public BuiltVersionDTO save(
      String spaceId, String airlockId, String version, BuildFormDTO form, String ifMatch) {
    return transactions.execute(status -> {
      Airlock airlock = airlockOf(spaceId, airlockId, version);
      Row read = requireBuilt(airlockId, version);
      requireOwn(read);
      // The version it follows first, then the draft: the order a save of that version reaches
      // them in, so neither waits for a row the other holds. Under the lock no deploy changes what
      // this save is checked against.
      Row followed = versions.lock(airlockId, read.built().from()).orElseThrow(() -> unknown(read));
      Row stored = versions.lock(airlockId, version).orElseThrow(() -> unknown(read));
      Built built = stored.built();
      List<String> fixed = new ArrayList<>();
      if (!airlockId.equals(form.airlockId())) {
        fixed.add("airlock_id: cannot be changed");
      }
      if (!version.equals(form.version())) {
        fixed.add("version: cannot be changed");
      }
      if (!built.from().equals(form.from())) {
        fixed.add("from: cannot be changed");
      }
      if (!fixed.isEmpty()) {
        throw new InvalidFormException(fixed);
      }
      BuildRules.requireState(built, "saved", Built.State.DRAFT);
      ConflictException.requireUnchanged("updated_at", ifMatch, stored.updatedAt());
      Space space = spaces.require(spaceId);
      GlobalDocument global = globals.document();
      List<String> testers = form.testersWith(built.by());
      List<String> errors = new ArrayList<>(form.validate(properties.maxPromptChars()));
      errors.addAll(BuildFormDTO.testerProblems(testers));
      errors.addAll(
          BuildRules.fitProblems(followed, global, space, airlock, form.llm(), form.tools()));
      if (!errors.isEmpty()) {
        throw new InvalidFormException(errors);
      }
      Row saved = versions.updateBuilt(airlockId, form.toDefinition(), testers);
      record.changed();
      if (built.invalidReason() != null) {
        events.record(
            access.actor(), Action.REPAIRED, spaceId, airlockId, version, built.by(), null);
      }
      return describe(space, airlock, saved, followed, global, lending.lent());
    });
  }

  /**
   * One built version of the space: any of them for a developer of the space and the admin, their
   * own for a builder who is neither.
   *
   * @throws AirlockNotFoundException no such built version in the space, or not the caller's to
   *     read; a developer's version is none
   */
  public BuiltVersionDTO get(String spaceId, String airlockId, String version) {
    Space space = spaces.require(spaceId);
    Airlock airlock = airlockOf(spaceId, airlockId, version);
    Row row = requireBuilt(airlockId, version);
    if (!access.developsOrAdmin(space)) {
      requireOwn(row);
    }
    return describe(space, airlock, row);
  }

  /**
   * The built versions of the space, by airlock, then by version name: all of them for a developer
   * of the space and the admin, their own alone for a builder who is neither.
   *
   * @param airlockId those of this airlock alone; null or blank for every airlock of the space
   * @param state those in this state alone, by the design's word; null or blank for any
   * @throws InvalidFormException {@code state} is no state of the design
   */
  public List<BuiltVersionDTO> list(String spaceId, String airlockId, String state) {
    Space space = spaces.require(spaceId);
    Built.State wanted = null;
    if (state != null && !state.isBlank()) {
      wanted =
          Built.State.of(state)
              .orElseThrow(() ->
                  new InvalidFormException(
                      List.of(
                          "state: draft, awaiting_approval, published, stopped or withdrawn, not "
                              + state)));
    }
    String builtBy = null;
    if (!access.developsOrAdmin(space)) {
      builtBy = access.callerEmail();
      if (builtBy == null) {
        // Not left null, which would list everyone's: without an e-mail nothing is theirs.
        return List.of();
      }
    }
    List<Row> built =
        versions.listBuilt(
            spaceId, airlockId == null || airlockId.isBlank() ? null : airlockId, wanted, builtBy);
    if (built.isEmpty()) {
      return List.of();
    }
    Map<String, Airlock> airlocksById =
        airlocks.list(spaceId).stream().collect(Collectors.toMap(Airlock::id, Function.identity()));
    Map<String, Row> versionsByLabel =
        versions.listInSpace(spaceId).stream()
            .collect(Collectors.toMap(Row::label, Function.identity()));
    GlobalDocument global = globals.document();
    // Once for the list, as the global models are: it reads every airlock with a lending block.
    List<Lent> lent = lending.lent();
    return built.stream()
        .map(row ->
            describe(
                space,
                airlocksById.get(row.airlockId()),
                row,
                versionsByLabel.get(row.airlockId() + "/" + row.built().from()),
                global,
                lent))
        .toList();
  }

  /**
   * Requires that the caller is the version's builder: the caller's e-mail and the row's {@code
   * built_by} are one once the letters {@code A} to {@code Z} of both are lower-cased. Refused as a
   * version that does not exist, so the answer tells nobody which names others have taken.
   *
   * @throws AirlockNotFoundException a developer's version, another builder's, or a caller whose
   *     token carries no e-mail
   */
  public void requireOwn(Row row) {
    String caller = access.callerEmail();
    if (row.built() == null || caller == null || !caller.equals(Emails.lower(row.built().by()))) {
      throw unknown(row);
    }
  }

  /**
   * The airlock when it is the space's. Refused as a version that does not exist: a builder is told
   * no more of an airlock than its opened versions show.
   */
  Airlock airlockOf(String spaceId, String airlockId, String version) {
    return airlocks
        .find(airlockId)
        .filter(airlock -> airlock.spaceId().equals(spaceId))
        .orElseThrow(() -> unknown(airlockId, version));
  }

  /** The built version of that name; a developer's version is none on the building routes. */
  Row requireBuilt(String airlockId, String version) {
    return versions
        .find(airlockId, version)
        .filter(row -> row.built() != null)
        .orElseThrow(() -> unknown(airlockId, version));
  }

  static AirlockNotFoundException unknown(Row row) {
    return unknown(row.airlockId(), row.version());
  }

  /** The one 404 of the building routes, whatever is missing or not the caller's. */
  static AirlockNotFoundException unknown(String airlockId, String version) {
    return new AirlockNotFoundException(airlockId + "/" + version, "unknown version");
  }

  /**
   * A built version as the building pages show it, with the version it follows as that one is now.
   */
  BuiltVersionDTO describe(Space space, Airlock airlock, Row built) {
    Row followed =
        versions.find(built.airlockId(), built.built().from()).orElseThrow(() -> unknown(built));
    return describe(space, airlock, built, followed, globals.document(), lending.lent());
  }

  /**
   * @param followed the version the built one follows, as it is now
   * @param lent what is lent now ({@link LendingState#lent}), read once for the answer
   */
  private BuiltVersionDTO describe(
      Space space,
      Airlock airlock,
      Row built,
      Row followed,
      GlobalDocument global,
      List<Lent> lent) {
    return BuiltVersionDTO.of(
        built,
        VersionFormDTO.from(built, json),
        identity.chatEndpoint(built.spaceId(), built.airlockId(), built.version()),
        describeOpened(space, airlock, followed, global, lent));
  }

  /** The versions opened for building in the space, by airlock, then by version name. */
  public List<OpenedVersionDTO> listOpened(String spaceId) {
    Space space = spaces.require(spaceId);
    // The versions first: an airlock outlives its versions, so each one read has its airlock.
    List<Row> opened = versions.listInSpace(spaceId).stream().filter(Row::opened).toList();
    Map<String, Airlock> byId =
        airlocks.list(spaceId).stream().collect(Collectors.toMap(Airlock::id, Function.identity()));
    GlobalDocument global = globals.document();
    // Once for the list, as the global models are: it reads every airlock with a lending block.
    List<Lent> lent = lending.lent();
    return opened.stream()
        .sorted(
            Comparator.comparing(Row::airlockId)
                .thenComparing(Row::version, AirlockVersionDocument.VERSION_ORDER))
        .map(row -> describeOpened(space, byId.get(row.airlockId()), row, global, lent))
        .toList();
  }

  /**
   * What the opened version offers a version built from it: its prompt and model to start from, the
   * tools it lists to tick among, the models to pick among ({@link BuildRules#modelsOffered}). The
   * model it answers with is named only when it is one of those: when the version defines it for
   * itself the id is left empty, since no built version can answer with it, and a model its airlock
   * defines under the same id would be another model, which is not offered either.
   */
  public OpenedVersionDTO describeOpened(Space space, Airlock airlock, Row row) {
    return describeOpened(space, airlock, row, globals.document(), lending.lent());
  }

  /**
   * @param lent what is lent now ({@link LendingState#lent}), read once for the answer
   */
  private OpenedVersionDTO describeOpened(
      Space space, Airlock airlock, Row row, GlobalDocument global, List<Lent> lent) {
    VersionFormDTO form = VersionFormDTO.from(row, json);
    boolean itsOwn = form.llms().stream().anyMatch(llm -> llm.id().equals(form.llm()));
    return new OpenedVersionDTO(
        row.airlockId(),
        airlock.name(),
        row.version(),
        row.description(),
        itsOwn ? "" : form.llm(),
        form.prompt(),
        toolsListed(form, row.jar(), outside(airlock, lent)),
        BuildRules.modelsOffered(row, global, space, airlock),
        properties.maxPromptChars());
  }

  /**
   * The borrowed tools ({@link BorrowedTool}) the airlock's lending airlocks lend it now from a
   * connector: the mark of an outside tool server. Worked out from the lending side's rows alone,
   * read once for the whole answer ({@link LendingState#lentTo}, {@link
   * LendingState#connectorsLendingTo}); the airlock a borrowed name names is never looked up.
   *
   * @param now what is lent now ({@link LendingState#lent})
   */
  private static Predicate<BorrowedTool> outside(Airlock airlock, List<Lent> now) {
    Map<String, List<String>> lent = LendingState.lentTo(now, airlock.spaceId(), airlock.id());
    Set<String> connectors = LendingState.connectorsLendingTo(now, airlock.spaceId(), airlock.id());
    return tool ->
        connectors.contains(tool.airlock())
            && lent.getOrDefault(tool.airlock(), List.of()).contains(tool.tool());
  }

  /**
   * The tools the version lists, in its order: its own as its code publishes them, a borrowed one
   * ({@link BorrowedTool}) by its name, its lending airlock and whether it is an outside tool
   * server's. Nothing else is said of a borrowed tool: neither the lending airlock nor its code is
   * read, and whether it is lent is the version's page's to tell its developers; the mark says it
   * in the positive alone, and for a connector's tool alone.
   *
   * @param outside the borrowed tools lent now from a connector ({@link #outside})
   */
  private static List<OpenedVersionDTO.Tool> toolsListed(
      VersionFormDTO form, JarInspector.Contents jar, Predicate<BorrowedTool> outside) {
    List<OpenedVersionDTO.Tool> listed = new ArrayList<>();
    for (String name : form.tools()) {
      BorrowedTool borrowed = BorrowedTool.parse(name);
      if (borrowed != null) {
        listed.add(
            new OpenedVersionDTO.Tool(name, "", null, borrowed.airlock(), outside.test(borrowed)));
      } else if (jar != null && !BorrowedTool.isBorrowed(name)) {
        // A name with a / is never the code's; one that is no borrowed tool names nothing, and the
        // version's form refuses it.
        jar.tools().stream()
            .filter(tool -> tool.name().equals(name))
            .findFirst()
            .map(tool ->
                new OpenedVersionDTO.Tool(
                    tool.name(), tool.description(), tool.dataSource(), null, false))
            .ifPresent(listed::add);
      }
    }
    return List.copyOf(listed);
  }
}
