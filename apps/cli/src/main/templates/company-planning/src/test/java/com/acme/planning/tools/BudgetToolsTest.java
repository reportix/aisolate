package com.acme.planning.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.sdk.Column;
import com.reportix.aisolate.sdk.Entity;
import com.reportix.aisolate.sdk.Filter;
import com.reportix.aisolate.sdk.GovernedQuery;
import com.reportix.aisolate.sdk.Result;
import com.reportix.aisolate.sdk.Tool;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BudgetToolsTest {

  /** Records what a tool asks of the governed query; returns no rows. */
  static final class RecordingQuery implements GovernedQuery {
    record Read(String entity, List<Filter> filters, int limit) {}

    final List<Read> calls = new ArrayList<>();

    @Override
    public Result read(String entity, List<Filter> filters, int limit) {
      calls.add(new Read(entity, filters, limit));
      return null;
    }

    @Override
    public Result aggregate(
        String entity, Fn function, String column, String groupBy, List<Filter> filters) {
      throw new UnsupportedOperationException("the plugin has no aggregate tool");
    }
  }

  private final RecordingQuery query = new RecordingQuery();

  @Test
  void givenNoArguments_whenReadBudget_thenEveryRowTheUserMaySee() {
    // Arrange
    Map<String, Object> args = Map.of();

    // Act
    tool("read_budget").handler().call(query, args);

    // Assert
    assertThat(query.calls)
        .containsExactly(new RecordingQuery.Read("finance.budgets", List.of(), 50));
  }

  @Test
  void givenFilters_whenReadBudget_thenPassedOnAsTheyAre() {
    // Arrange: a department's personnel budget, as the model asks for it
    Map<String, Object> args =
        Map.of(
            "filters",
            List.of(
                Map.of("column", "department", "op", "ilike", "value", "Engineering"),
                Map.of("column", "category", "op", "eq", "value", "personnel")));

    // Act
    tool("read_budget").handler().call(query, args);

    // Assert
    assertThat(query.calls)
        .containsExactly(
            new RecordingQuery.Read(
                "finance.budgets",
                List.of(
                    new Filter("department", Filter.Op.ILIKE, "Engineering"),
                    new Filter("category", Filter.Op.EQ, "personnel")),
                50));
  }

  @Test
  void givenThePlugin_whenRead_thenOneToolOverTheDataSourceFinance() {
    // Arrange
    BudgetTools plugin = new BudgetTools();

    // Act
    List<String> tools = plugin.tools().stream().map(Tool::name).toList();

    // Assert
    assertThat(plugin.name()).isEqualTo("budget-tools");
    assertThat(plugin.dataSource()).isEqualTo("finance");
    assertThat(tools).containsExactly("read_budget");
    assertThat(plugin.entities()).extracting(Entity::name).containsExactly("finance.budgets");
  }

  @Test
  void givenTheBudgets_whenTheirLabelsRead_thenEachFigureShowsItsDepartmentYearAndEuro() {
    // Arrange: the rules filter on visibility, so the entity must declare it
    Entity budgets = BudgetTools.BUDGETS;

    // Act
    String unit = budgets.column("budget_eur").unit();

    // Assert
    assertThat(budgets.subjectName()).isEqualTo("department");
    assertThat(budgets.period()).isEqualTo("year");
    assertThat(unit).isEqualTo("EUR");
    assertThat(budgets.columns()).containsKey("visibility");
  }

  @Test
  void givenTheBudgets_whenRead_thenTheAmountIsPublishedAsBudgetEurFromTheTablesAmountEur() {
    // Arrange: AIsolate's grounding takes a claim such as "travel budget" when it holds the column's
    // word
    Entity budgets = BudgetTools.BUDGETS;

    // Act
    Column column = budgets.columns().get("budget_eur");

    // Assert
    assertThat(column).isNotNull();
    assertThat(column.expression()).isEqualTo("b.amount_eur");
    assertThat(column.unit()).isEqualTo("EUR");
    assertThat(budgets.columns()).doesNotContainKey("amount_eur");
  }

  private static Tool tool(String name) {
    return new BudgetTools()
        .tools().stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
  }
}
