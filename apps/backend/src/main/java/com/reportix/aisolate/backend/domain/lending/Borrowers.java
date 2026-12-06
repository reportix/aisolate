package com.reportix.aisolate.backend.domain.lending;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.builder.Effective;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.BorrowingVersion;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingState.Lent;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.GlobalDocument;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The versions borrowing from an entry that lends, each with the model that answers it: what the
 * record writes as {@code borrower_version} ({@link LendingRecord}) and what the lending's answer
 * lists ({@link LendingService}), worked out here alone, so the two never disagree. Read once per
 * borrowing airlock however many entries name it, and the global models once: one instance serves
 * one reconciliation or one answer, and is then dropped.
 */
final class Borrowers {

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
   * the model that answers it: read from that airlock in the space the entry names, and nowhere
   * else.
   */
  List<BorrowingVersion> of(Lent lent) {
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
    List<BorrowingVersion> borrowing = new ArrayList<>();
    for (Row row : rows) {
      Optional<VersionFormDTO> runs = Effective.of(row, byName::get).map(Effective::form);
      if (runs.isEmpty()
          || runs.get().isGateway()
          || runs.get().tools().stream().noneMatch(borrowed::contains)) {
        continue;
      }
      borrowing.add(new BorrowingVersion(row.version(), models(airlock, runs.get())));
    }
    return List.copyOf(borrowing);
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
