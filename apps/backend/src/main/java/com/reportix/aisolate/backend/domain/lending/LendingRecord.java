package com.reportix.aisolate.backend.domain.lending;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.builder.Effective;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingEvents.Event;
import com.reportix.aisolate.backend.domain.lending.LendingState.Lent;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.GlobalDocument;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The lending record (section 7.3 of the lending design): a reconciliation, not a hook on each
 * change. Once per transaction, just before it commits, what the rows say is lent and which models
 * the borrowing versions answer with is compared with what the record last wrote, and the
 * difference is appended ({@link LendingEvents}). A refused save rolls back with its rows, and a
 * deploy that creates a version and lends it is compared once, as a whole.
 *
 * <p>Every service that writes an airlock, a version, a space's or the global models, a build or a
 * publication step marks its transaction ({@link #changed}). The resync's schedule reconciles too
 * ({@link #reconcileAll}), so a save that forgot to mark is recorded within one round, as {@code
 * aisolate}.
 */
@Service
@RequiredArgsConstructor
public class LendingRecord {

  /** Who the record names for the backend's own reconciliation, and for a save nobody signed. */
  static final String ACTOR = "aisolate";

  /** Why an entry stopped lending: its block no longer names it. */
  static final String REMOVED = "removed";

  /** Its lending version can lend no more: it runs nothing, or lists none of its tools. */
  static final String VERSION = "version";

  /** The lending airlock is gone. */
  static final String DELETED = "deleted";

  /** The advisory lock of every reconciliation: "LENDINGS", apart from every other one. */
  private static final long LOCK = 0x4C454E44494E4753L;

  /** Bound for as long as a transaction is marked: one reconciliation per transaction. */
  private static final Object MARK = new Object();

  private static final Comparator<Lender> BY_NAME =
      Comparator.comparing(Lender::space).thenComparing(Lender::airlock);

  private final LendingState lending;
  private final LendingEvents events;
  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final SpaceRepository spaces;
  private final GlobalRepository globals;
  private final Access access;
  private final JdbcClient db;
  private final TransactionOperations transactions;

  /**
   * Marks the caller's transaction: it is reconciled once, just before it commits, as the caller's
   * actor ({@link Access#actor}), or {@code aisolate} where nobody signed in, such as a scheduled
   * step. A second mark of the same transaction, by a save the first one calls, adds nothing. A
   * failure of the reconciliation fails the commit, and the transaction rolls back with its save.
   *
   * @throws org.springframework.transaction.IllegalTransactionStateException no transaction to mark
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void changed() {
    if (TransactionSynchronizationManager.hasResource(MARK)) {
      return;
    }
    Reconciliation reconciliation = new Reconciliation();
    TransactionSynchronizationManager.bindResource(MARK, reconciliation);
    TransactionSynchronizationManager.registerSynchronization(reconciliation);
  }

  /**
   * What the rows say now, compared with what the record last wrote; the difference appended, under
   * one lock for the install, so that two transactions never append the same change. For each
   * lending airlock, in this order: {@code version_moved}, when its block names another version
   * than the record holds; {@code withdrawn}, for each entry the record says lends and that lends
   * no more; {@code lent}, for each that lends and the record says does not; {@code tools_changed},
   * for each that lends other tools; {@code borrower_version}, for each version borrowing from an
   * entry whose model is not the one written for it since the entry was last lent.
   *
   * @param actor who the rows name
   * @throws org.springframework.transaction.IllegalTransactionStateException no transaction to join
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void reconcile(String actor) {
    db.sql("SELECT pg_advisory_xact_lock(?)").param(LOCK).query().listOfRows();
    Now now = now();
    Recorded recorded = recorded();
    Set<Lender> lenders = new TreeSet<>(BY_NAME);
    lenders.addAll(now.blocks().keySet());
    lenders.addAll(now.lending().keySet());
    lenders.addAll(recorded.versions().keySet());
    for (Lender lender : lenders) {
      difference(lender, now, recorded, actor).forEach(events::record);
    }
  }

  /** The resync's schedule, as {@code aisolate}, in a transaction of its own. */
  @Scheduled(
      initialDelayString = "${aisolate.cluster.resync:PT5M}",
      fixedDelayString = "${aisolate.cluster.resync:PT5M}")
  public void reconcileAll() {
    transactions.executeWithoutResult(status -> reconcile(ACTOR));
  }

  /** What one lending airlock's record lacks, in the order {@link #reconcile} appends it. */
  private List<LendingEvent> difference(Lender lender, Now now, Recorded recorded, String actor) {
    List<LendingEvent> rows = new ArrayList<>();
    LendingFormDTO block = now.blocks().get(lender);
    Map<Entry, Lent> lendingNow = new LinkedHashMap<>();
    now.lending()
        .getOrDefault(lender, List.of())
        .forEach(lent -> lendingNow.put(Entry.of(lent), lent));
    Map<Entry, List<String>> lendingThen = recorded.lending().getOrDefault(lender, Map.of());
    // The version the record holds, as each row appended here leaves it: a withdrawn row carries
    // it, which after a version_moved is the version just moved to, so that the last row's version
    // is the block's and the next reconciliation finds no move to write again.
    String version = recorded.versions().get(lender);
    if (block != null
        && block.version() != null
        && !block.version().isBlank()
        && version != null
        && !block.version().equals(version)) {
      rows.add(Rows.moved(actor, lender, block.version(), version));
      version = block.version();
    }
    for (Map.Entry<Entry, List<String>> then : lendingThen.entrySet()) {
      if (!lendingNow.containsKey(then.getKey())) {
        rows.add(
            Rows.withdrawn(
                actor, then.getKey(), version, then.getValue(), why(lender, block, then.getKey())));
      }
    }
    Set<Entry> lentAnew = new HashSet<>();
    for (Map.Entry<Entry, Lent> lent : lendingNow.entrySet()) {
      if (!lendingThen.containsKey(lent.getKey())) {
        rows.add(Rows.lent(actor, lent.getKey(), lent.getValue()));
        lentAnew.add(lent.getKey());
      }
    }
    for (Map.Entry<Entry, Lent> lent : lendingNow.entrySet()) {
      List<String> before = lendingThen.get(lent.getKey());
      // The block's order is how it was written, not what is lent: the same tools in another
      // order are no change.
      if (before != null && !Set.copyOf(before).equals(Set.copyOf(lent.getValue().tools()))) {
        rows.add(Rows.toolsChanged(actor, lent.getKey(), lent.getValue(), before));
      }
    }
    for (Map.Entry<Entry, Lent> lent : lendingNow.entrySet()) {
      Map<String, List<Model>> written =
          lentAnew.contains(lent.getKey())
              ? Map.of()
              : recorded.models().getOrDefault(lent.getKey(), Map.of());
      for (Borrowing borrowing : now.borrowing().getOrDefault(lent.getKey(), List.of())) {
        if (!borrowing.models().equals(written.get(borrowing.version()))) {
          rows.add(Rows.borrowerVersion(actor, lent.getKey(), lent.getValue(), borrowing));
        }
      }
    }
    return rows;
  }

  /** Why an entry the record says lends lends no more. */
  private String why(Lender lender, LendingFormDTO block, Entry entry) {
    if (block == null) {
      boolean exists =
          airlocks
              .find(lender.airlock())
              .filter(airlock -> airlock.spaceId().equals(lender.space()))
              .isPresent();
      return exists ? REMOVED : DELETED;
    }
    boolean named =
        block.to().stream()
            .anyMatch(to ->
                entry.borrowerSpace().equals(to.space()) && entry.borrower().equals(to.airlock()));
    return named ? VERSION : REMOVED;
  }

  /** What the rows say now. */
  private Now now() {
    Map<Lender, LendingFormDTO> blocks = new HashMap<>();
    for (Airlock airlock : airlocks.listLending()) {
      blocks.put(new Lender(airlock.spaceId(), airlock.id()), airlock.form().lending());
    }
    Map<Lender, List<Lent>> entries = new HashMap<>();
    Map<Entry, List<Borrowing>> borrowing = new HashMap<>();
    Borrowers borrowers = new Borrowers();
    // Once: it reads every airlock with a block.
    for (Lent lent : lending.lent()) {
      entries
          .computeIfAbsent(
              new Lender(lent.lenderSpace(), lent.lender()), lender -> new ArrayList<>())
          .add(lent);
      borrowing.put(Entry.of(lent), borrowers.of(lent));
    }
    return new Now(blocks, entries, borrowing);
  }

  /** What the record last wrote. */
  private Recorded recorded() {
    Map<Lender, String> versions = new HashMap<>();
    for (LendingEvent row : events.lastOfEachAirlock()) {
      versions.put(new Lender(row.space(), row.airlock()), row.version());
    }
    Map<Lender, Map<Entry, List<String>>> entries = new HashMap<>();
    for (LendingEvent row : events.lastOfEachEntry()) {
      if (row.event() != Event.WITHDRAWN) {
        entries
            .computeIfAbsent(new Lender(row.space(), row.airlock()), l -> new LinkedHashMap<>())
            .put(Entry.of(row), row.tools());
      }
    }
    Map<Entry, Map<String, List<Model>>> models = new HashMap<>();
    for (LendingEvent row : events.modelsSinceLent()) {
      models
          .computeIfAbsent(Entry.of(row), e -> new HashMap<>())
          .put(row.borrowingVersion(), row.models());
    }
    return new Recorded(versions, entries, models);
  }

  /**
   * The versions borrowing from an entry, read once per borrowing airlock however many entries name
   * it, and the global models once.
   */
  private final class Borrowers {

    private final Map<String, Optional<Airlock>> airlocksById = new HashMap<>();
    private final Map<String, List<Row>> versionsByAirlock = new HashMap<>();
    private final Map<String, Space> spacesById = new HashMap<>();
    private GlobalDocument global;

    /**
     * The chat versions of the borrowing airlock that run and list a tool the entry lends, each
     * with the model that answers it: read from that airlock in the space the entry names, and
     * nowhere else.
     */
    List<Borrowing> of(Lent lent) {
      Optional<Airlock> found =
          airlocksById
              .computeIfAbsent(lent.borrower(), airlocks::find)
              .filter(airlock -> airlock.spaceId().equals(lent.borrowerSpace()));
      if (found.isEmpty()) {
        return List.of();
      }
      Airlock airlock = found.get();
      List<Row> rows = versionsByAirlock.computeIfAbsent(airlock.id(), versions::list);
      Map<String, Row> byName =
          rows.stream().collect(Collectors.toMap(Row::version, Function.identity()));
      Set<String> borrowed =
          lent.tools().stream()
              .map(tool -> new BorrowedTool(lent.lender(), tool).name())
              .collect(Collectors.toSet());
      List<Borrowing> borrowing = new ArrayList<>();
      for (Row row : rows) {
        Optional<VersionFormDTO> runs = Effective.of(row, byName::get).map(Effective::form);
        if (runs.isEmpty()
            || runs.get().isGateway()
            || runs.get().tools().stream().noneMatch(borrowed::contains)) {
          continue;
        }
        borrowing.add(new Borrowing(row.version(), models(airlock, runs.get())));
      }
      return borrowing;
    }

    /**
     * The model that answers the version as it runs, resolved over its levels as its page resolves
     * it ({@link AirlockService#llmLevels}): none when nothing defines its id.
     */
    private List<Model> models(Airlock airlock, VersionFormDTO form) {
      if (global == null) {
        global = globals.document();
      }
      Space space = spacesById.computeIfAbsent(airlock.spaceId(), spaces::require);
      AirlockVersion.MainLlm main =
          AirlockVersion.MainLlm.of(
              form.llm(), AirlockService.llmLevels(global, space, airlock, form));
      return main == null
          ? List.of()
          : List.of(new Model(main.id(), main.provider(), main.model()));
    }
  }

  /** The synchronization a mark binds to its transaction. */
  private final class Reconciliation implements TransactionSynchronization {

    // A transaction suspended for another keeps its mark for when it resumes; the other one is
    // marked on its own.
    @Override
    public void suspend() {
      TransactionSynchronizationManager.unbindResource(MARK);
    }

    @Override
    public void resume() {
      TransactionSynchronizationManager.bindResource(MARK, this);
    }

    // A failure here is thrown out of the commit, which then rolls back.
    @Override
    public void beforeCommit(boolean readOnly) {
      String actor = access.actor();
      reconcile(actor == null ? ACTOR : actor);
    }

    @Override
    public void afterCompletion(int status) {
      TransactionSynchronizationManager.unbindResourceIfPossible(MARK);
    }
  }

  /** A lending airlock, as the record names it: in its space. */
  private record Lender(String space, String airlock) {}

  /** A lending airlock and one airlock its block names. */
  private record Entry(String space, String airlock, String borrowerSpace, String borrower) {

    static Entry of(Lent lent) {
      return new Entry(lent.lenderSpace(), lent.lender(), lent.borrowerSpace(), lent.borrower());
    }

    static Entry of(LendingEvent row) {
      return new Entry(
          row.space(), row.airlock(), row.borrower().space(), row.borrower().airlock());
    }

    LendingEvent.Borrower borrowing() {
      return new LendingEvent.Borrower(borrowerSpace, borrower);
    }
  }

  /** A version borrowing from an entry, and the model that answers it. */
  private record Borrowing(String version, List<Model> models) {}

  /**
   * What the rows say now.
   *
   * @param blocks every airlock's block, by the airlock
   * @param lending the entries that lend, by lending airlock, in their block's order
   * @param borrowing the versions borrowing from each entry that lends
   */
  private record Now(
      Map<Lender, LendingFormDTO> blocks,
      Map<Lender, List<Lent>> lending,
      Map<Entry, List<Borrowing>> borrowing) {}

  /**
   * What the record last wrote.
   *
   * @param versions the version of each lending airlock's last row
   * @param lending the entries whose last {@code lent}, {@code tools_changed} or {@code withdrawn}
   *     says they lend, with what, by lending airlock in the borrowers' order
   * @param models by entry and borrowing version, the models written since the entry was last lent
   */
  private record Recorded(
      Map<Lender, String> versions,
      Map<Lender, Map<Entry, List<String>>> lending,
      Map<Entry, Map<String, List<Model>>> models) {}

  /** The rows of the record, as {@link #difference} appends them. */
  private static final class Rows {

    private Rows() {}

    static LendingEvent moved(String actor, Lender lender, String version, String before) {
      return new LendingEvent(
          0,
          null,
          actor,
          Event.VERSION_MOVED,
          lender.space(),
          lender.airlock(),
          version,
          null,
          null,
          null,
          before,
          null,
          null,
          null,
          null);
    }

    static LendingEvent withdrawn(
        String actor, Entry entry, String version, List<String> tools, String why) {
      return new LendingEvent(
          0,
          null,
          actor,
          Event.WITHDRAWN,
          entry.space(),
          entry.airlock(),
          version,
          entry.borrowing(),
          tools,
          null,
          null,
          null,
          null,
          why,
          null);
    }

    static LendingEvent lent(String actor, Entry entry, Lent lent) {
      return new LendingEvent(
          0,
          null,
          actor,
          Event.LENT,
          entry.space(),
          entry.airlock(),
          lent.version(),
          entry.borrowing(),
          lent.tools(),
          null,
          null,
          null,
          null,
          null,
          null);
    }

    static LendingEvent toolsChanged(String actor, Entry entry, Lent lent, List<String> before) {
      return new LendingEvent(
          0,
          null,
          actor,
          Event.TOOLS_CHANGED,
          entry.space(),
          entry.airlock(),
          lent.version(),
          entry.borrowing(),
          lent.tools(),
          before,
          null,
          null,
          null,
          null,
          null);
    }

    static LendingEvent borrowerVersion(String actor, Entry entry, Lent lent, Borrowing borrowing) {
      return new LendingEvent(
          0,
          null,
          actor,
          Event.BORROWER_VERSION,
          entry.space(),
          entry.airlock(),
          lent.version(),
          entry.borrowing(),
          null,
          null,
          null,
          borrowing.version(),
          borrowing.models(),
          null,
          null);
    }
  }
}
