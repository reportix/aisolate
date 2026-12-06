package com.reportix.aisolate.backend.domain.lending;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a save of an airlock's lending, or of its lending version, is refused for, beyond the
 * block's own rules ({@code LendingRules}, which the airlock's form holds): what depends on the
 * airlock's versions as stored. Read in the save's transaction, so a deploy that creates a version
 * and lends it in one call is checked against the version it just saved.
 *
 * <p>The lending airlock's own versions alone are read, never the borrowing airlock: a lending
 * names it, and whether it exists is the controller's to tell, as lending to nobody.
 */
@Service
@RequiredArgsConstructor
public class LendingChecks {

  private final AirlockVersionRepository versions;
  private final JsonMapper json;

  /**
   * The airlock's block against its versions: the version it names is one of this airlock's, a chat
   * version and no draft, and lists every tool the entries lend. A stopped or Invalid built version
   * may be named: it is a chat version and no draft, and lends nothing while it runs nothing.
   *
   * @return one sentence on the version, or one per tool it lacks, each starting with {@code
   *     lending}; empty when the block holds, has no entry (a withdrawal, whatever version it
   *     names) or is absent
   */
  public List<String> lendingProblems(Airlock airlock) {
    LendingFormDTO block = airlock.form().lending();
    // Without a version the block is the rules' to refuse; they ran before the save.
    if (block == null
        || block.to().isEmpty()
        || block.version() == null
        || block.version().isBlank()) {
      return List.of();
    }
    String version = block.version();
    Function<String, Row> byName = name -> versions.find(airlock.id(), name).orElse(null);
    Row row = byName.apply(version);
    if (row == null) {
      return List.of("lending.version " + version + " is no version of this airlock");
    }
    if (LendingState.isGateway(row, byName)) {
      return List.of(
          "lending.version " + version + " is a gateway: a gateway runs no tool and cannot lend");
    }
    if (LendingState.isDraft(row)) {
      return List.of(
          "lending.version "
              + version
              + " is a draft: a draft answers its testers alone and cannot lend");
    }
    // What the version lists, whether it runs now or not: a stopped one lists them all the same.
    List<String> listed = LendingState.ownTools(VersionFormDTO.from(row, json));
    List<String> problems = new ArrayList<>();
    for (int i = 0; i < block.to().size(); i++) {
      for (String tool : block.to().get(i).tools()) {
        if (!listed.contains(tool)) {
          problems.add(
              "lending.to[" + i + "].tools " + tool + " is not a tool of version " + version);
        }
      }
    }
    return problems;
  }

  /**
   * The lent tools a save of {@code version} listing {@code tools} would take from a borrower: a
   * tool the stored version lists that an entry of the airlock's block lends, and the save leaves
   * out. A tool leaves a borrower by the lending alone. A version the block does not name, or one
   * not stored yet, lends nothing a save could drop; a tool an entry names that the stored version
   * never listed was never lent, and {@link #lendingProblems} tells it on the airlock's save.
   *
   * @param airlock as the save's transaction reads it, the deploy's own save of it included
   * @return one sentence per entry and tool, starting with {@code tools:}
   */
  public List<String> droppedLentTools(Airlock airlock, String version, List<String> tools) {
    LendingFormDTO block = airlock.form().lending();
    if (block == null || !version.equals(block.version())) {
      return List.of();
    }
    Optional<Row> stored = versions.find(airlock.id(), version);
    if (stored.isEmpty()) {
      return List.of();
    }
    List<String> listed = LendingState.ownTools(VersionFormDTO.from(stored.get(), json));
    List<String> problems = new ArrayList<>();
    for (int i = 0; i < block.to().size(); i++) {
      for (String tool : block.to().get(i).tools()) {
        if (listed.contains(tool) && !tools.contains(tool)) {
          problems.add(
              "tools: "
                  + tool
                  + " is lent by this airlock's lending (lending.to["
                  + i
                  + "]); take it out of the lending first");
        }
      }
    }
    return problems;
  }
}
