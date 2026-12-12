package com.reportix.aisolate.backend.domain.lending;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.infrastructure.lending.LendingProperties;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.config.Borrowing;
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
 * and lends it in one call is checked against the version it just saved. And what a save of a
 * borrowing version is refused for ({@link #borrowing}).
 *
 * <p>The lending airlock's own versions alone are read, never the borrowing airlock: a lending
 * names it, and whether it exists is the controller's to tell, as lending to nobody. Nor does a
 * borrowing version's check read the airlock it borrows from: what is lent is worked out from the
 * lending side's rows ({@link LendingState#lentTo}).
 */
@Service
@RequiredArgsConstructor
public class LendingChecks {

  private final AirlockVersionRepository versions;
  private final LendingState lending;
  private final LendingProperties properties;
  private final JsonMapper json;

  /**
   * The airlock's block against its versions: the version it names is one of this airlock's, a
   * connector or a chat version that is no draft ({@link LendingState#canLend}), and lists every
   * tool the entries lend. A connector's tools are checked as a chat version's are: the ones it
   * offers, by its tool server's names, and no other the server may list. A stopped or Invalid
   * built version may be named: it is a chat version and no draft, and lends nothing while it runs
   * nothing.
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
    // A connector passes both: it is no gateway, and never a draft.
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
   * out, a chat version's or a connector's alike. A tool leaves a borrower by the lending alone. A
   * version the block does not name, or one not stored yet, lends nothing a save could drop; a tool
   * an entry names that the stored version never listed was never lent, and {@link
   * #lendingProblems} tells it on the airlock's save.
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

  /**
   * What section 4.3 of the lending design refuses of a version of {@code airlock} that lists
   * {@code tools}: {@link Borrowing#check}'s sentences, as written, over what each airlock lends
   * this one now. One sentence for a tool that is not lent, whatever the reason: the lending
   * airlock is never looked up by the id the version names, so nothing answers differently when it
   * does not exist.
   *
   * @param tools the version's tools as written, its own and borrowed ones
   * @return one sentence per borrowed tool refused, in the version's order, each starting with
   *     {@code spec.tools}; empty when every borrowed tool is lent, or none is listed
   */
  public List<String> borrowing(Airlock airlock, List<String> tools) {
    // Most versions borrow nothing: their saves need not read every lending of the install.
    if (tools.stream().noneMatch(name -> BorrowedTool.parse(name) != null)) {
      return List.of();
    }
    return Borrowing.check(
            tools, lending.lentTo(airlock.spaceId(), airlock.id()), properties.maxAirlocks())
        .problems();
  }
}
