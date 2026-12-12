package com.reportix.aisolate.backend.domain.lending;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.builder.Effective;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.Affected;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.Borrowing;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.DayCount;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.Move;
import com.reportix.aisolate.backend.domain.lending.LendingState.Lent;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the lending team reads (section 7.1 of the lending design): an airlock's lending, who
 * borrows what through which versions, models and connectors, the calls lent by day, what moving
 * the lending version would take, and the record of it ({@link LendingEvents}). The route's check
 * admits the admin, the auditor and a developer of the space ({@link Access#LENDING_READER}); what
 * each is told is decided here.
 *
 * <p>Of a borrowing airlock the lending team learns what its own block names: whether that airlock
 * is in that space, and its versions that borrow with their models and the connectors they reach,
 * which are worked out from the lending side's rows. Nothing is read by an id a borrowing version
 * names.
 */
@Service
@RequiredArgsConstructor
public class LendingService {

  /**
   * How far back the calls lent are counted: the 30 whole UTC days ending today ({@link
   * AuditRepository#lentCallsByDay}).
   */
  static final Duration CALLS = Duration.ofDays(30);

  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final SpaceRepository spaces;
  private final GlobalRepository globals;
  private final LendingState lending;
  private final LendingEvents events;
  private final AuditRepository audit;
  private final Access access;
  private final TransactionOperations transactions;
  private final JsonMapper json;
  private final Clock clock;

  /**
   * The airlock's lending as its team reads it: the block as saved, each entry with whether it
   * lends and the versions borrowing through it, the calls lent over the last 30 days, and each
   * version the block could be moved to with the lent tools it lacks or lists with another input
   * schema.
   *
   * @throws AirlockNotFoundException no such airlock in the space
   */
  public LendingDTO lending(String spaceId, String airlockId) {
    Airlock airlock = airlocks.require(spaceId, airlockId);
    LendingFormDTO block = airlock.form().lending();
    Borrowers borrowers = new Borrowers(airlocks, versions, spaces, globals);
    // What lends, worked out once for the borrowers and the moves alike: an entry lent now whose
    // airlock is in the space it names. lent() reads every airlock of the install with a block,
    // so it is called once and filtered here; the borrowers' connectors are among all of it.
    List<Lent> all = lending.lent();
    List<Lent> lends =
        all.stream()
            .filter(entry -> entry.lenderSpace().equals(spaceId))
            .filter(entry -> entry.lender().equals(airlockId))
            .filter(entry -> borrowers.exists(entry.borrowerSpace(), entry.borrower()))
            .toList();
    return new LendingDTO(
        block,
        borrowers(block, lends, all, borrowers),
        calls(spaceId, airlockId),
        moves(airlockId, block, lends));
  }

  /**
   * A page of the airlock's record, newest first ({@link LendingEvents#list}), as the caller's
   * roles alone decide. The rows are the path's space's alone, and an airlock that is gone keeps
   * its record.
   *
   * <p>The admin and the auditor read every row as stored, {@code unseen} null, and nothing is
   * written for them: their role answers first, even where the space's list names them.
   *
   * <p>Anyone else the route admits ({@link Access#LENDING_READER}) is a developer of the space,
   * and reads no {@code actor} on a {@code borrower_version} row, whether or not their token
   * carries an e-mail: it names a person of the borrowing space, of whom the lending team is told
   * nothing ({@link LendingEvent}). The stored row keeps it.
   *
   * <p>A developer whose token carries an e-mail ({@link Access#readsAsDeveloper}) is also told of
   * each row whether it is new to them, against the newest row they were shown before this read;
   * the newest page then records its newest row as shown, and an older page records nothing. A
   * developer without one is told {@code unseen} null, and nothing is written for them.
   *
   * @param before only the rows older than the one of this id; null for the newest page
   */
  public List<LendingEvent> events(String spaceId, String airlockId, Long before) {
    if (access.admin() || access.auditor()) {
      return events.list(spaceId, airlockId, before);
    }
    if (!access.readsAsDeveloper(spaceId)) {
      return events.list(spaceId, airlockId, before).stream()
          .map(LendingService::asDeveloperReadsIt)
          .toList();
    }
    String email = access.callerEmail();
    long seen = events.seen(spaceId, airlockId, email);
    List<LendingEvent> rows = events.list(spaceId, airlockId, before);
    if (before == null && !rows.isEmpty()) {
      events.markSeen(spaceId, airlockId, email, rows.getFirst().id());
    }
    return rows.stream().map(row -> asDeveloperReadsIt(row.withUnseen(row.id() > seen))).toList();
  }

  /** A row as a developer of the lending space reads it: with no person of the borrowing space. */
  private static LendingEvent asDeveloperReadsIt(LendingEvent row) {
    return row.event() == LendingEvents.Event.BORROWER_VERSION ? row.withActor(null) : row;
  }

  /**
   * One per entry of the block, in its order, lending when it is among {@code lends}: so the
   * lending team learns that its borrower is gone, from a block it owns.
   *
   * @param lends the entries that lend, as {@link #lending} works them out
   * @param all every entry that lends now, of any airlock: where a borrowing version's connectors
   *     are found, as the record finds them
   */
  private static List<Borrowing> borrowers(
      LendingFormDTO block, List<Lent> lends, List<Lent> all, Borrowers borrowers) {
    if (block == null) {
      return List.of();
    }
    List<Borrowing> answer = new ArrayList<>();
    for (LendingFormDTO.Borrower entry : block.to()) {
      // A block that saved names an airlock once.
      Optional<Lent> lent =
          lends.stream()
              .filter(each -> Objects.equals(each.borrowerSpace(), entry.space()))
              .filter(each -> Objects.equals(each.borrower(), entry.airlock()))
              .findFirst();
      answer.add(
          new Borrowing(
              entry.space(),
              entry.airlock(),
              entry.tools(),
              lent.isPresent(),
              lent.map(each -> borrowers.of(each, all)).orElse(List.of())));
    }
    return answer;
  }

  /** The calls lent over {@link #CALLS}, read as the audit's writer, as every count of it is. */
  private List<DayCount> calls(String spaceId, String airlockId) {
    // One instant for both ends of the window, so its days are 30 whatever the clocks say.
    Instant now = clock.instant();
    Instant since = now.minus(CALLS);
    return transactions.execute(status -> {
      audit.becomeWriter();
      return audit.lentCallsByDay(spaceId, airlockId, since, now);
    });
  }

  /**
   * One per version the block could be moved to: every chat version of the airlock that is no
   * draft, and every connector, but the one it names; stopped and Invalid ones included, which run
   * nothing and so lack every lent tool. A lent tool is one an entry of {@code lends} lends; each
   * is told with those entries, in the block's order. A connector has no code, so no input schema
   * is compared for it, as a candidate or as the version the block names: its tools' schemas are
   * its tool server's, which the backend never asks.
   *
   * @param lends the entries that lend, as {@link #lending} works them out
   */
  private List<Move> moves(String airlockId, LendingFormDTO block, List<Lent> lends) {
    Map<String, List<LendingEvent.Borrower>> borrowedBy = new LinkedHashMap<>();
    for (Lent entry : lends) {
      for (String tool : entry.tools()) {
        borrowedBy
            .computeIfAbsent(tool, t -> new ArrayList<>())
            .add(new LendingEvent.Borrower(entry.borrowerSpace(), entry.borrower()));
      }
    }
    List<Row> rows = versions.list(airlockId);
    Map<String, Row> byName =
        rows.stream().collect(Collectors.toMap(Row::version, Function.identity()));
    String named = block == null ? null : block.version();
    JarInspector.Contents lendingCode = code(byName.get(named), byName);
    List<Move> moves = new ArrayList<>();
    for (Row row : rows) {
      if (row.version().equals(named)
          || LendingState.isDraft(row)
          || LendingState.isGateway(row, byName::get)) {
        continue;
      }
      Optional<Effective> runs = Effective.of(row, byName::get);
      List<String> tools = runs.map(effective -> effective.form().tools()).orElse(List.of());
      JarInspector.Contents code = runs.map(Effective::jar).orElse(null);
      List<Affected> lacks = new ArrayList<>();
      List<Affected> changed = new ArrayList<>();
      borrowedBy.forEach((tool, borrowers) -> {
        if (!tools.contains(tool)) {
          lacks.add(new Affected(tool, borrowers));
        } else if (otherSchema(inputSchema(lendingCode, tool), inputSchema(code, tool))) {
          changed.add(new Affected(tool, borrowers));
        }
      });
      moves.add(new Move(row.version(), lacks, changed));
    }
    return moves;
  }

  /** The code the version runs; null for none, and for a version that runs nothing. */
  private static JarInspector.Contents code(Row row, Map<String, Row> byName) {
    return row == null ? null : Effective.of(row, byName::get).map(Effective::jar).orElse(null);
  }

  /** The tool's input schema in that code; null when the code is none or does not know it. */
  private static Map<String, Object> inputSchema(JarInspector.Contents code, String tool) {
    if (code == null) {
      return null;
    }
    return code.tools().stream()
        .filter(each -> each.name().equals(tool))
        .findFirst()
        .map(JarInspector.Tool::inputSchema)
        .orElse(null);
  }

  /**
   * Whether two schemas both known differ, as JSON trees: the order of an object's keys is none of
   * a schema's meaning.
   */
  private boolean otherSchema(Map<String, Object> lending, Map<String, Object> candidate) {
    return lending != null
        && candidate != null
        && !json.valueToTree(lending).equals(json.valueToTree(candidate));
  }
}
