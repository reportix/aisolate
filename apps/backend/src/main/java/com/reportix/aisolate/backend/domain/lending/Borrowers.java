package com.reportix.aisolate.backend.domain.lending;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.BorrowingVersion;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Connector;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingState.Lent;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.GlobalDocument;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The versions borrowing from an entry that lends, each with the model that answers it and the
 * connectors it reaches: what the record writes as {@code borrower_version} ({@link LendingRecord})
 * and what the lending's answer lists ({@link LendingService}), worked out here alone, so the two
 * never disagree. Read once per borrowing airlock however many entries name it, and the global
 * models once: one instance serves one reconciliation or one answer, and is then dropped.
 */
final class Borrowers {

  /** The order a version's connectors are written in, whatever order they lend in. */
  private static final Comparator<Connector> BY_NAME =
      Comparator.comparing(Connector::space).thenComparing(Connector::airlock);

  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final SpaceRepository spaces;
  private final GlobalRepository globals;

  private final Map<String, Optional<Airlock>> airlocksById = new HashMap<>();
  private final Map<String, List<Row>> versionsByAirlock = new HashMap<>();
  private final Map<String, Space> spacesById = new HashMap<>();
  private GlobalDocument global;

  Borrowers(
      AirlockRepository airlocks,
      AirlockVersionRepository versions,
      SpaceRepository spaces,
      GlobalRepository globals) {
    this.airlocks = airlocks;
    this.versions = versions;
    this.spaces = spaces;
    this.globals = globals;
  }

  /**
   * Whether an airlock of that id is in that space: an entry naming one that is not lends it
   * nothing. Only the lending side asks, of an airlock its own block names.
   */
  boolean exists(String space, String airlock) {
    return find(space, airlock).isPresent();
  }

  /**
   * The chat versions of the borrowing airlock that run and list a tool the entry lends, each with
   * the model that answers it and the connectors it reaches: read from that airlock in the space
   * the entry names, and nowhere else.
   *
   * @param all every entry that lends now ({@link LendingState#lent}), {@code lent} among them: a
   *     version reaches a connector when an entry of {@code all} lends its borrower, from a
   *     connector, a tool the version lists. Worked out from the lending side's rows alone, as the
   *     mark of an outside tool server is: the airlock a borrowed name names is never looked up.
   */
  List<BorrowingVersion> of(Lent lent, List<Lent> all) {
    Optional<Airlock> found = find(lent.borrowerSpace(), lent.borrower());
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
    Map<Connector, Set<String>> connectors = connectorsLending(lent, all);
    List<BorrowingVersion> borrowing = new ArrayList<>();
    for (Row row : rows) {
      Optional<VersionFormDTO> runs = LendingState.runsChat(row, byName::get);
      if (runs.isEmpty() || runs.get().tools().stream().noneMatch(borrowed::contains)) {
        continue;
      }
      borrowing.add(
          new BorrowingVersion(
              row.version(), models(airlock, runs.get()), reached(connectors, runs.get().tools())));
    }
    return List.copyOf(borrowing);
  }

  /**
   * The airlocks that lend the entry's borrower now from a connector, by space then airlock, each
   * with the names its lent tools are borrowed by.
   */
  private static Map<Connector, Set<String>> connectorsLending(Lent lent, List<Lent> all) {
    Map<Connector, Set<String>> connectors = new TreeMap<>(BY_NAME);
    for (Lent entry : all) {
      if (Borrowed.CONNECTOR.equals(entry.kind())
          && LendingState.names(entry, lent.borrowerSpace(), lent.borrower())) {
        Set<String> names =
            connectors.computeIfAbsent(
                new Connector(entry.lenderSpace(), entry.lender()), connector -> new HashSet<>());
        entry.tools().forEach(tool -> names.add(new BorrowedTool(entry.lender(), tool).name()));
      }
    }
    return connectors;
  }

  /** Those of the connectors that lend a tool the version lists, in their order. */
  private static List<Connector> reached(
      Map<Connector, Set<String>> connectors, List<String> tools) {
    return connectors.entrySet().stream()
        .filter(connector -> tools.stream().anyMatch(connector.getValue()::contains))
        .map(Map.Entry::getKey)
        .toList();
  }

  private Optional<Airlock> find(String space, String airlock) {
    if (space == null || airlock == null) {
      return Optional.empty();
    }
    return airlocksById
        .computeIfAbsent(airlock, airlocks::find)
        .filter(found -> found.spaceId().equals(space));
  }

  /**
   * The model that answers the version as it runs, resolved over its levels as its page resolves it
   * ({@link AirlockService#llmLevels}): none when nothing defines its id.
   */
  private List<Model> models(Airlock airlock, VersionFormDTO form) {
    if (global == null) {
      global = globals.document();
    }
    Space space = spacesById.computeIfAbsent(airlock.spaceId(), spaces::require);
    AirlockVersion.MainLlm main =
        AirlockVersion.MainLlm.of(
            form.llm(), AirlockService.llmLevels(global, space, airlock, form));
    return main == null ? List.of() : List.of(new Model(main.id(), main.provider(), main.model()));
  }
}
