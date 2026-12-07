package com.acme.planning.tools;

import com.reportix.aisolate.sdk.Arguments;
import com.reportix.aisolate.sdk.Column;
import com.reportix.aisolate.sdk.Entity;
import com.reportix.aisolate.sdk.Tool;
import com.reportix.aisolate.sdk.ToolPlugin;
import java.util.List;
import java.util.Map;

/**
 * Acme's budget tool plugin: the departments' budgets and the one tool it publishes on AIsolate's
 * tool server. The contracts' terms are not here: the HR airlock lends its read_contract_terms, and
 * this airlock's version names it beside read_budget. Who reads which rows is the rules' word, from
 * the project's rules/ folder, never from here: the CEO every row, an employee the all-staff ones;
 * every query goes through the governed query AIsolate hands the tool.
 */
public final class BudgetTools implements ToolPlugin {

  // One row per department, year and category. The department is named as in the HR airlock's
  // contracts, so a question joins the two by it; visibility is what the rules filter on. The
  // amount is published as budget_eur: a figure the model calls a "travel budget" holds its word,
  // which AIsolate's grounding checks.
  public static final Entity BUDGETS =
      new Entity(
              "finance.budgets",
              "finance.budgets b",
              "budget_id",
              new Column("budget_id", "b.id", Column.Type.NUMBER),
              new Column("department", "b.department", Column.Type.TEXT),
              new Column("year", "b.year::text", Column.Type.TEXT),
              new Column("category", "b.category", Column.Type.TEXT),
              new Column("budget_eur", "b.amount_eur", Column.Type.NUMBER).withUnit("EUR"),
              new Column("visibility", "b.visibility", Column.Type.TEXT))
          .withSubjectName("department")
          .withPeriod("year");

  /** What the model reads to pick a column. */
  private static final String COLUMNS = String.join(", ", BUDGETS.columns().keySet());

  private static final Map<String, Object> FILTERS =
      Arguments.schema(Map.of("filters", Arguments.FILTERS_SCHEMA), List.of());

  @Override
  public String name() {
    return "budget-tools";
  }

  @Override
  public List<Entity> entities() {
    return List.of(BUDGETS);
  }

  /** The id of the data source that holds the finance schema, which the admin defines. */
  @Override
  public String dataSource() {
    return "finance";
  }

  @Override
  public List<Tool> tools() {
    return List.of(
        new Tool(
            "read_budget",
            "Read the departments' budgets, one row per department, year and category: "
                + COLUMNS
                + ". category is personnel (the salaries and bonuses of the department's"
                + " contracts), travel or equipment; the year is text (YYYY). A read with no"
                + " filters returns every row the asking user may see. Filter by department"
                + " (ilike, the name the contracts use) and category when the question names them."
                + " An empty result means there is nothing this user may see.",
            FILTERS,
            (query, args) ->
                // At most 50 rows: every department's year, and the assistant never pastes more
                // into a prompt.
                query.read(BUDGETS.name(), Arguments.filters(args.get("filters")), 50)));
  }
}
