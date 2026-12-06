package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.BorrowedTool;
import java.util.List;
import java.util.Objects;

/**
 * The versions the unit tests talk to: hr-acme/acme-hr/v1, listing Eric, on the acme_hr data
 * source; and planning/workforce-cost/v1, which borrows.
 */
public final class TestAirlocks {

  public static final AirlockDefinition.HandlerSelection NO_HANDLERS =
      new AirlockDefinition.HandlerSelection(null, null, null, null);

  public static AirlockDefinition acmeHr(
      String revision,
      String model,
      List<String> tools,
      AirlockDefinition.HandlerSelection handlers) {
    return new AirlockDefinition(
        "acme-hr",
        "v1",
        "",
        revision,
        "hr-acme",
        "Acme HR assistant",
        new AirlockDocument.Access(List.of("eric@example.com"), List.of("acme-chat")),
        model,
        tools,
        List.of(),
        List.of("acme_hr"),
        "You are the Acme HR assistant.",
        handlers,
        false,
        null,
        null);
  }

  /**
   * planning/workforce-cost/v1 at revision 3f1c0a9e2b7d, its {@code spec.tools} as given: those
   * that hold no {@code /} its own, the others borrowed, as {@link AirlockDefinition#from} maps
   * them.
   */
  public static AirlockDefinition workforceCost(String... specTools) {
    List<String> tools = List.of(specTools);
    return new AirlockDefinition(
        "workforce-cost",
        "v1",
        "",
        "3f1c0a9e2b7d",
        "planning",
        "Workforce cost",
        new AirlockDocument.Access(List.of("planner"), List.of("acme-chat")),
        "ollama",
        tools.stream().filter(name -> !BorrowedTool.isBorrowed(name)).toList(),
        tools.stream().map(BorrowedTool::parse).filter(Objects::nonNull).toList(),
        List.of(),
        "You estimate what a workforce costs.",
        NO_HANDLERS,
        false,
        null,
        null);
  }

  private TestAirlocks() {}
}
