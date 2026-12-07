package com.reportix.aisolate.backend.domain.airlock;

import com.reportix.aisolate.config.AirlockDocument;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * An airlock's lending block as the form holds it: the label of the version whose tools are lent,
 * and for each borrowing airlock, with its space, the tools lent to it. Null on an airlock that
 * lends nothing. Kept as written, padding included: the block's rules ({@code LendingRules}) refuse
 * what a lending could never match, rather than have the form fix it.
 *
 * @param version the label of the version whose tools are lent
 * @param to an entry per borrowing airlock, in the order written; none lends nothing
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LendingFormDTO(String version, List<Borrower> to) {

  public LendingFormDTO {
    to = to == null ? List.of() : List.copyOf(to);
  }

  /**
   * One borrowing airlock and the tools lent to it.
   *
   * @param space the borrowing airlock's space: an id can be freed and taken by another team
   * @param airlock the borrowing airlock's id
   * @param tools by the names the lending version lists
   */
  public record Borrower(String space, String airlock, List<String> tools) {
    public Borrower {
      tools = tools == null ? List.of() : List.copyOf(tools);
    }
  }

  /** The block as the airlock's document writes it. */
  public AirlockDocument.Lending toDocument() {
    return new AirlockDocument.Lending(
        version,
        to.stream()
            .map(entry ->
                new AirlockDocument.Borrower(entry.space(), entry.airlock(), entry.tools()))
            .toList());
  }

  /** The document's block as the form holds it; null for none. */
  public static LendingFormDTO of(AirlockDocument.Lending lending) {
    return lending == null
        ? null
        : new LendingFormDTO(
            lending.version(),
            lending.to().stream()
                .map(entry -> new Borrower(entry.space(), entry.airlock(), entry.tools()))
                .toList());
  }
}
