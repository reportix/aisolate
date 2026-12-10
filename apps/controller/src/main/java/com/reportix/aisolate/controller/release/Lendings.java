package com.reportix.aisolate.controller.release;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.controller.api.v1.Airlock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Which lendings of one Airlock hold now, from the resources alone: its block and its lending
 * version as the release of its space serves them, and every Airlock of the namespace for the
 * borrowers. Each lending's secret, its two network rules and what its two pods read derive from
 * this answer and from nothing else, so a Secret written by hand lends nothing.
 *
 * <p>A block the loader refuses holds the Airlock back with its versions, so it lends nothing and
 * the release tells why. A block that loads and names what does not hold now lends nothing or less,
 * and is told in {@link Resolved#notes}: the lending Airlock stays {@code Ready}.
 */
public final class Lendings {

  /**
   * One lending that holds now, as the resources say it.
   *
   * @param version the lending version's label
   * @param kind {@link Borrowed#CONNECTOR} when the lending version is a connector, else {@link
   *     Borrowed#AIRLOCK}: what the borrower is told it calls, from the lending version's document
   * @param tools what the borrower is lent, in the entry's order, at least one
   */
  public record Live(
      String lenderSpace,
      String lender,
      String version,
      String kind,
      String borrowerSpace,
      String borrower,
      List<String> tools) {
    public Live {
      tools = List.copyOf(tools);
    }

    /** {@code lending.<lender>.<borrower>}: an id holds no dot, so the name reads one way. */
    public String secretName() {
      return "lending." + lender + "." + borrower;
    }
  }

  /**
   * @param live the lendings that hold, sorted by borrower
   * @param notes what the block names and does not hold now, for the lending Airlock's status, in
   *     the block's order
   */
  public record Resolved(List<Live> live, List<String> notes) {
    public Resolved {
      live = List.copyOf(live);
      notes = List.copyOf(notes);
    }
  }

  private static final Resolved NOTHING = new Resolved(List.of(), List.of());

  /**
   * @param lender the lending Airlock's name
   * @param airlocks every Airlock of the namespace
   * @param release the release of the lender's space
   */
  public static Resolved resolve(String lender, List<Airlock> airlocks, Release release) {
    Configuration served = release.configuration();
    AirlockDocument airlock = served == null ? null : served.airlocks().get(lender);
    if (airlock == null || !airlock.lends()) {
      return NOTHING;
    }
    String at = "Airlock " + lender + ": ";
    AirlockDocument.Lending lending = airlock.spec().lending();
    AirlockVersionDocument version = lendingVersion(served, lender, lending.version());
    if (version == null) {
      return new Resolved(
          List.of(),
          List.of(
              at
                  + "spec.lending.version "
                  + lending.version()
                  + " is no chat version or connector of it that is served and no draft: it"
                  + " lends nothing"));
    }
    // A connector's tools are its tool server's names, none with a slash: matched as any lending
    // version's own tools are
    List<String> own = version.ownTools();
    String kind = version.isConnector() ? Borrowed.CONNECTOR : Borrowed.AIRLOCK;
    List<Live> live = new ArrayList<>();
    List<String> notes = new ArrayList<>();
    for (int i = 0; i < lending.to().size(); i++) {
      AirlockDocument.Borrower entry = lending.to().get(i);
      String field = at + "spec.lending.to[" + i + "]";
      boolean borrows = airlocks.stream().anyMatch(a -> isTheBorrower(a, entry, lender));
      if (!borrows) {
        notes.add(
            field
                + ": no airlock "
                + entry.airlock()
                + " in space "
                + entry.space()
                + ": it lends to nobody");
      }
      // Told even for an entry that lends to nobody: the lending team fixes the block in one go.
      List<String> tools = new ArrayList<>();
      for (String tool : entry.tools()) {
        if (own.contains(tool)) {
          tools.add(tool);
        } else {
          notes.add(field + ".tools " + tool + " is not a tool of version " + lending.version());
        }
      }
      if (borrows && !tools.isEmpty()) {
        live.add(
            new Live(
                airlock.spec().space(),
                lender,
                lending.version(),
                kind,
                entry.space(),
                entry.airlock(),
                tools));
      }
    }
    live.sort(Comparator.comparing(Live::borrower));
    return new Resolved(live, notes);
  }

  /**
   * The served chat version or connector {@code <lender>-<label>} that is no draft, or null. Looked
   * up whole and then checked against its own spec: {@code hr-contracts-eu}'s {@code v2} bears the
   * name {@code hr-contracts}' {@code eu-v2} would. A gateway runs no tool, and a draft answers its
   * testers alone; a connector runs its tool server's, which it lends as a chat version lends its
   * code's.
   */
  private static AirlockVersionDocument lendingVersion(
      Configuration served, String lender, String label) {
    AirlockVersionDocument version = served.airlockVersions().get(lender + "-" + label);
    boolean lends =
        version != null
            && lender.equals(version.spec().airlock())
            && label.equals(version.spec().version())
            && !version.isGateway()
            && version.spec().draft() == null;
    return lends ? version : null;
  }

  /**
   * The entry's airlock in the entry's space, exactly: an id can be freed and taken by another
   * team, and the space ties the lending to the team it was written for. The lender is never its
   * own borrower: the loader refuses such an entry, and one that gets past it lends to nobody.
   */
  private static boolean isTheBorrower(
      Airlock airlock, AirlockDocument.Borrower entry, String lender) {
    String name = airlock.getMetadata().getName();
    return !name.equals(lender)
        && name.equals(entry.airlock())
        && airlock.getSpec() != null
        && Objects.equals(airlock.getSpec().space(), entry.space());
  }

  private Lendings() {}
}
