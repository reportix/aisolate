package com.reportix.aisolate.backend.domain.lending;

import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * What the lending team reads of its airlock's lending (section 7.1 of the lending design): the
 * block, who borrows which tools with the versions that borrow them, their models and the
 * connectors they reach, the calls by day as numbers alone, and what moving the lending version
 * would take from whom. Nothing in it is text a person wrote or a person's e-mail.
 *
 * @param lending the block as saved; null when the airlock has none
 * @param borrowers one per entry of the block, in its order; none without a block
 * @param calls the calls lent to each borrowing airlock by UTC day, over the last 30 days, by the
 *     borrower's space, its id, then the day
 * @param moves one per version the block could be moved to, by version
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LendingDTO(
    LendingFormDTO lending, List<Borrowing> borrowers, List<DayCount> calls, List<Move> moves) {

  public LendingDTO {
    borrowers = List.copyOf(borrowers);
    calls = List.copyOf(calls);
    moves = List.copyOf(moves);
  }

  /**
   * One per entry, in the block's order; lends: the entry lends now and its airlock is in that
   * space.
   *
   * @param tools the entry's, as the block lists them
   * @param lends false for an entry whose lending version cannot lend, and for one naming an
   *     airlock that is not in that space: how the lending team learns its borrower is gone
   * @param versions the borrowing airlock's versions that run and list a tool the entry lends, each
   *     with its models; none when it does not lend
   */
  public record Borrowing(
      String space,
      String airlock,
      List<String> tools,
      boolean lends,
      List<BorrowingVersion> versions) {
    public Borrowing {
      tools = List.copyOf(tools);
      versions = List.copyOf(versions);
    }
  }

  /**
   * A version of a borrowing airlock, the model that answers it and the connectors it reaches, as
   * the record's {@code borrower_version} names them.
   *
   * @param models the model that answers it, resolved over its levels; empty when none resolves
   * @param connectors the lending airlocks that lend it a tool it lists from a connector now, by
   *     space then airlock, the entry's own lender included when it is one; empty when none
   */
  public record BorrowingVersion(
      String version, List<LendingEvent.Model> models, List<LendingEvent.Connector> connectors) {
    public BorrowingVersion {
      models = List.copyOf(models);
      connectors = List.copyOf(connectors);
    }
  }

  /**
   * The calls lent to one borrowing airlock on one UTC day.
   *
   * @param people the distinct people among them: a machine client's call names nobody
   */
  public record DayCount(String space, String airlock, LocalDate day, long calls, long people) {}

  /**
   * One per other chat version of the airlock that is no draft.
   *
   * @param lacks the lent tools the version does not list, all of them when it runs nothing
   * @param changed the lent tools it lists whose input schema differs from the lending version's,
   *     where both codes know it
   */
  public record Move(String version, List<Affected> lacks, List<Affected> changed) {
    public Move {
      lacks = List.copyOf(lacks);
      changed = List.copyOf(changed);
    }
  }

  /**
   * A lent tool and who borrows it.
   *
   * @param borrowers the entries that lend it, as {@link Borrowing#lends} says, in the block's
   *     order
   */
  public record Affected(String tool, List<LendingEvent.Borrower> borrowers) {
    public Affected {
      borrowers = List.copyOf(borrowers);
    }
  }
}
