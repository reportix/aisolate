package com.reportix.aisolate.backend.domain.lending;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.builder.Effective;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.BorrowedTool;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * What is lent now, worked out from the backend's own rows as the controller works it out from the
 * cluster's resources ({@code Lendings}): what a deploy and the AIsolate UI tell a developer, while
 * the controller stays the side that enforces it.
 *
 * <p>Read from the lending side alone: every airlock whose form holds a block, the block's entries,
 * and the lending version of that same airlock. Nothing here reads an airlock by the id a borrowing
 * version names: such a read can find nothing, and an answer that differed for it would tell a
 * developer about another team's airlock. A borrower is matched against the entries that name it,
 * by its space and its id, and against nothing else.
 *
 * <p>A lending version is a chat version that is no draft, or a connector, which relays to an
 * outside tool server and is never a draft. A gateway runs no tool and lends nothing.
 */
@Service
@RequiredArgsConstructor
public class LendingState {

  /**
   * One entry that lends now: its block names it and its lending version can lend.
   *
   * @param version the lending version's label
   * @param tools what the borrower is lent, in the entry's order, at least one
   * @param kind what the lending version is, as {@code borrowed.json} names it: {@link
   *     Borrowed#AIRLOCK} for a chat version, {@link Borrowed#CONNECTOR} for a connector
   */
  public record Lent(
      String lenderSpace,
      String lender,
      String version,
      String borrowerSpace,
      String borrower,
      List<String> tools,
      String kind) {
    public Lent {
      tools = List.copyOf(tools);
    }
  }

  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;

  /** Every entry that lends now, across the install, by lender then by the block's order. */
  public List<Lent> lent() {
    List<Lent> lent = new ArrayList<>();
    for (Airlock lender : airlocks.listLending()) {
      LendingFormDTO block = lender.form().lending();
      // The versions of the lending airlock itself: its block's label, and the opened version a
      // built one follows.
      Function<String, Row> byName = name -> versions.find(lender.id(), name).orElse(null);
      Row row = block.to().isEmpty() ? null : byName.apply(block.version());
      Optional<VersionFormDTO> lending = row == null ? Optional.empty() : lendingForm(row, byName);
      if (lending.isEmpty()) {
        continue;
      }
      List<String> own = ownTools(lending.get());
      String kind = lending.get().isConnector() ? Borrowed.CONNECTOR : Borrowed.AIRLOCK;
      for (LendingFormDTO.Borrower entry : block.to()) {
        // The save refuses an airlock that lends to itself; an entry that got past it lends to
        // nobody, as the controller has it.
        if (lender.id().equals(entry.airlock())) {
          continue;
        }
        List<String> tools = entry.tools().stream().filter(own::contains).toList();
        if (!tools.isEmpty()) {
          lent.add(
              new Lent(
                  lender.spaceId(),
                  lender.id(),
                  block.version(),
                  entry.space(),
                  entry.airlock(),
                  tools,
                  kind));
        }
      }
    }
    return List.copyOf(lent);
  }

  /**
   * What each airlock lends to the airlock {@code borrower} of {@code borrowerSpace} now, by
   * lending airlock in the order of {@link #lent()}: {@code Borrowing.check}'s {@code lent}. Built
   * from {@link #lent()} alone, from the entries that name exactly this space and this id: an
   * airlock of the same id in another space is lent nothing, and an airlock is never lent its own
   * tools.
   */
  public Map<String, List<String>> lentTo(String borrowerSpace, String borrower) {
    return lentTo(lent(), borrowerSpace, borrower);
  }

  /**
   * {@link #lentTo(String, String)} over the entries of a read of {@link #lent()} already made: an
   * answer that also asks {@link #connectorsLendingTo(List, String, String)} reads the lending of
   * the install once, and both agree.
   */
  public static Map<String, List<String>> lentTo(
      List<Lent> lent, String borrowerSpace, String borrower) {
    Map<String, List<String>> tools = new LinkedHashMap<>();
    for (Lent entry : lent) {
      if (names(entry, borrowerSpace, borrower)) {
        // A block that saved names an airlock once; two entries would add up rather than hide one.
        tools.computeIfAbsent(entry.lender(), lender -> new ArrayList<>()).addAll(entry.tools());
      }
    }
    tools.replaceAll((lender, listed) -> List.copyOf(listed));
    return Collections.unmodifiableMap(tools);
  }

  /**
   * The ids of the airlocks that lend to the airlock {@code borrower} of {@code borrowerSpace} now
   * from a connector, in the order of {@link #lent()}: where the mark of an outside tool server
   * comes from. Built from {@link #lent()} alone, as {@link #lentTo(String, String)} is: an airlock
   * that does not exist, lends this airlock nothing, or lends from a chat version is absent alike,
   * and none is looked up by the id a borrowing version names.
   */
  public Set<String> connectorsLendingTo(String borrowerSpace, String borrower) {
    return connectorsLendingTo(lent(), borrowerSpace, borrower);
  }

  /**
   * {@link #connectorsLendingTo(String, String)} over the entries of a read of {@link #lent()}
   * already made, beside {@link #lentTo(List, String, String)} over the same.
   */
  public static Set<String> connectorsLendingTo(
      List<Lent> lent, String borrowerSpace, String borrower) {
    Set<String> connectors = new LinkedHashSet<>();
    for (Lent entry : lent) {
      if (names(entry, borrowerSpace, borrower) && Borrowed.CONNECTOR.equals(entry.kind())) {
        connectors.add(entry.lender());
      }
    }
    return Collections.unmodifiableSet(connectors);
  }

  /**
   * The entry lends to exactly this airlock of this space, by its space and its id alone: the one
   * rule of {@link #lentTo(List, String, String)}, {@link #connectorsLendingTo(List, String,
   * String)} and the connectors {@code Borrowers} gives a borrowing version.
   */
  static boolean names(Lent entry, String borrowerSpace, String borrower) {
    return borrowerSpace.equals(entry.borrowerSpace()) && borrower.equals(entry.borrower());
  }

  /**
   * A stored version can lend: one that runs a chat version and is no draft, or a connector. A
   * connector's tools are its tool server's, which it offers by their names, and it is never a
   * draft: it cannot be opened, so nothing is built from it.
   */
  public static boolean canLend(Row row, Function<String, Row> byName) {
    return lendingForm(row, byName).isPresent();
  }

  /**
   * A built draft, or one awaiting approval: it answers its testers alone, so it lends to nobody,
   * whatever it runs.
   */
  public static boolean isDraft(Row row) {
    return row.built() != null && row.built().isDraft();
  }

  /**
   * What the version runs is a gateway, which runs no tool. A version that runs nothing is none: a
   * built version is never a gateway.
   *
   * @param byName a version of the same airlock by its name, as stored now; null for none
   */
  public static boolean isGateway(Row row, Function<String, Row> byName) {
    return runs(row, byName).filter(VersionFormDTO::isGateway).isPresent();
  }

  /** The tools the version lists that are its own: a borrowed tool is never lent onward. */
  public static List<String> ownTools(VersionFormDTO form) {
    return form.tools().stream().filter(tool -> !BorrowedTool.isBorrowed(tool)).toList();
  }

  /**
   * What the version runs when it runs a chat version, a draft included; empty for a gateway, a
   * connector or nothing. A draft borrows for its testers, so {@code Borrowers} asks this; only
   * lending leaves a draft out ({@link #canLend}). A connector borrows nothing, so no borrowing
   * version is ever one.
   *
   * @param byName a version of the same airlock by its name, as stored now; null for none
   */
  public static Optional<VersionFormDTO> runsChat(Row row, Function<String, Row> byName) {
    // A version that runs nothing (stopped, withdrawn, Invalid) runs no chat version.
    return runs(row, byName).filter(VersionFormDTO::isChat);
  }

  /**
   * What the version runs, when it can lend: a chat version that is no draft, or a connector.
   *
   * @param byName a version of the same airlock by its name, as stored now; null for none
   */
  private static Optional<VersionFormDTO> lendingForm(Row row, Function<String, Row> byName) {
    return isDraft(row)
        ? Optional.empty()
        : runs(row, byName).filter(form -> form.isChat() || form.isConnector());
  }

  /** What the version runs ({@link Effective}); empty for one that runs nothing. */
  private static Optional<VersionFormDTO> runs(Row row, Function<String, Row> byName) {
    return Effective.of(row, byName).map(Effective::form);
  }
}
