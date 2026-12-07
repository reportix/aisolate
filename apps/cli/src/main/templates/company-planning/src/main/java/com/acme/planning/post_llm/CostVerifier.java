package com.acme.planning.post_llm;

import com.acme.planning.tools.BudgetTools;
import com.reportix.aisolate.sdk.AIsolateManager;
import com.reportix.aisolate.sdk.Answer;
import com.reportix.aisolate.sdk.AnswerVerifier;
import com.reportix.aisolate.sdk.Description;
import com.reportix.aisolate.sdk.Evidence;
import com.reportix.aisolate.sdk.Json;
import com.reportix.aisolate.sdk.Verdict;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Every figure the answer cites comes from where this airlock's answers may take it: a term of the
 * contracts (a salary, a bonus) from the read_contract_terms the HR airlock lends, a budget from
 * this airlock's own read_budget. The airlock pod marks a borrowed tool's evidence with the airlock
 * that lent it ({@link Evidence#lendingAirlock}); an own tool's evidence carries none. A figure is
 * told by the entity of the result it cites, as company-hr's verifier tells the terms it checks: a
 * figure from any other evidence fails, for nothing says where it comes from. Reads the grounding
 * AIsolate wrote and the exchange's evidence; no model, no data source, no state kept between
 * exchanges.
 */
@Description("Check each figure's source")
public final class CostVerifier implements AnswerVerifier {
  @Override
  public int order() {
    return 1;
  }

  // The entity of the HR airlock's read_contract_terms, as the company-hr template declares it.
  private static final String TERMS = "hr.contract_terms";
  private static final String LENT_TOOL = "read_contract_terms";
  private static final String OWN_TOOL = "read_budget";

  // A source the answer cites, with the display it is shown under.
  private record Cited(Object display, Map<String, Object> source) {}

  @Override
  public Verdict verify(Answer answer, List<Evidence> evidence, AIsolateManager aisolate) {
    if (answer.groundingJson().isEmpty()) {
      return Verdict.pass("no figure to check");
    }
    Map<String, Evidence> byId = new HashMap<>();
    evidence.forEach(each -> byId.putIfAbsent(each.id(), each));
    // A set: a cell cited twice, as a figure and in a table, is one problem.
    Set<String> problems = new LinkedHashSet<>();
    int checked = 0;
    for (Cited cited : sources(object(Json.parse(answer.groundingJson())))) {
      // A figure the model typed cites no evidence: grounding flags it as unsourced itself.
      if (!(cited.source().get("evidence") instanceof String id)) {
        continue;
      }
      checked++;
      Evidence from = byId.get(id);
      String entity = from == null ? null : entity(from);
      if (TERMS.equals(entity)) {
        // Borrowed: the airlock pod names the evidence <the lending airlock>/<its tool>.
        if (from.lendingAirlock().isEmpty()
            || !from.source().equals(from.lendingAirlock() + "/" + LENT_TOOL)) {
          problems.add(
              cited.display()
                  + " is a term of the contracts: it must come from the "
                  + LENT_TOOL
                  + " the HR airlock lends, not from "
                  + origin(from));
        }
      } else if (BudgetTools.BUDGETS.name().equals(entity)) {
        if (!from.lendingAirlock().isEmpty() || !from.source().equals(OWN_TOOL)) {
          problems.add(
              cited.display()
                  + " is a budget: it must come from this airlock's own "
                  + OWN_TOOL
                  + ", not from "
                  + origin(from));
        }
      } else {
        problems.add(
            cited.display()
                + " comes from "
                + id
                + ", which holds neither the contracts' terms nor a budget");
      }
    }
    if (!problems.isEmpty()) {
      return Verdict.fail(String.join("; ", problems));
    }
    if (checked == 0) {
      return Verdict.pass("no figure to check");
    }
    return Verdict.pass(
        "every figure is from the contracts' terms the HR airlock lends or this airlock's own"
            + " budget");
  }

  // The entity of a tool's result; null for passages, which are a JSON list, and a result that
  // names none.
  private static String entity(Evidence evidence) {
    if (!evidence.contentJson().startsWith("{")) {
      return null;
    }
    return object(Json.parse(evidence.contentJson())).get("entity") instanceof String entity
        ? entity
        : null;
  }

  // Where an evidence comes from, as the verdict names it: a borrowed tool reads
  // <airlock>/<tool>.
  private static String origin(Evidence evidence) {
    return evidence.lendingAirlock().isEmpty()
        ? "this airlock's own " + evidence.source()
        : evidence.source();
  }

  // Each source the answer cites, with the display it is shown under: a figure's, its computation's
  // operands, ranked rows and row, a table cell's. Any status counts: a mismatch keeps its source,
  // and where it comes from is checked all the same. A null is left out of the grounding, so a
  // source may be missing.
  private static List<Cited> sources(Map<String, Object> grounding) {
    List<Cited> sources = new ArrayList<>();
    for (Object item : array(grounding.get("figures"))) {
      Map<String, Object> figure = object(item);
      Map<String, Object> computed = object(figure.get("computed"));
      sources.add(new Cited(figure.get("display"), object(figure.get("source"))));
      for (Object operand : array(computed.get("of"))) {
        sources.add(new Cited(object(operand).get("display"), object(operand)));
      }
      for (Object ranked : array(computed.get("rows"))) {
        sources.add(new Cited(object(ranked).get("display"), object(ranked)));
      }
      sources.add(new Cited(figure.get("display"), object(computed.get("row"))));
    }
    for (Object table : array(grounding.get("tables"))) {
      for (Object row : array(object(table).get("rows"))) {
        for (Object item : array(row)) {
          Map<String, Object> cell = object(item);
          sources.add(new Cited(cell.get("display"), object(cell.get("source"))));
        }
      }
    }
    return sources;
  }

  // Json.parse gives a Map for an object and a List for an array; anything else reads as empty.
  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object json) {
    return json instanceof Map<?, ?> ? (Map<String, Object>) json : Map.of();
  }

  @SuppressWarnings("unchecked")
  private static List<Object> array(Object json) {
    return json instanceof List<?> ? (List<Object>) json : List.of();
  }
}
