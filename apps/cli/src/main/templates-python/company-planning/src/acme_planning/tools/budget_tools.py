from typing import Any

from aisolate import Column, ColumnType, Entity, GovernedQuery, Result, ToolPlugin, arguments, tool

NUMBER, TEXT = ColumnType.NUMBER, ColumnType.TEXT

# One row per department, year and category. The department is named as in the HR airlock's
# contracts, so a question joins the two by it; visibility is what the rules filter on. The amount
# is published as budget_eur: a figure the model calls a "travel budget" holds its word, which
# AIsolate's grounding checks.
BUDGETS = Entity(
    "finance.budgets",
    "finance.budgets b",
    "budget_id",
    Column("budget_id", "b.id", NUMBER),
    Column("department", "b.department", TEXT),
    Column("year", "b.year::text", TEXT),
    Column("category", "b.category", TEXT),
    Column("budget_eur", "b.amount_eur", NUMBER, unit="EUR"),
    Column("visibility", "b.visibility", TEXT),
    subject_name="department",
    period="year",
)

# What the model reads to pick a column.
COLUMNS = ", ".join(BUDGETS.columns)


class BudgetTools(ToolPlugin):
    """Acme's budget tool plugin: the departments' budgets and the one tool it publishes on AIsolate's
    tool server. The contracts' terms are not here: the HR airlock lends its read_contract_terms, and
    this airlock's version names it beside read_budget. Who reads which rows is the rules' word, from the
    project's rules/ folder, never from here: the CEO every row, an employee the all-staff ones; every
    query goes through the governed query AIsolate hands the tool."""

    name = "budget-tools"
    entities = (BUDGETS,)
    # The id of the data source that holds the finance schema, which the admin defines.
    data_source = "finance"

    @tool(
        "read_budget",
        "Read the departments' budgets, one row per department, year and category: "
        + COLUMNS
        + ". category is personnel (the salaries and bonuses of the department's contracts), travel or"
        " equipment; the year is text (YYYY). A read with no filters returns every row the asking user may"
        " see. Filter by department (ilike, the name the contracts use) and category when the question"
        " names them. An empty result means there is nothing this user may see.",
        arguments.schema({"filters": arguments.FILTERS_SCHEMA}, []),
    )
    def read_budget(self, query: GovernedQuery, args: dict[str, Any]) -> Result:
        # At most 50 rows: every department's year, and the assistant never pastes more into a prompt.
        return query.read(BUDGETS.name, arguments.filters(args.get("filters")), 50)
