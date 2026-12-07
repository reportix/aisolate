from aisolate import Filter, Op
from support import RecordingQuery

from acme_planning.tools.budget_tools import BUDGETS, BudgetTools


def tool(name):
    return next(t for t in BudgetTools().tools() if t.name == name)


def test_given_no_arguments_when_read_budget_then_every_row_the_user_may_see():
    # Arrange
    query = RecordingQuery()

    # Act
    tool("read_budget").handler(query, {})

    # Assert
    assert query.calls == [("read", "finance.budgets", [], 50)]


def test_given_filters_when_read_budget_then_passed_on_as_they_are():
    # Arrange: a department's personnel budget, as the model asks for it
    query = RecordingQuery()
    args = {
        "filters": [
            {"column": "department", "op": "ilike", "value": "Engineering"},
            {"column": "category", "op": "eq", "value": "personnel"},
        ]
    }

    # Act
    tool("read_budget").handler(query, args)

    # Assert
    assert query.calls == [
        (
            "read",
            "finance.budgets",
            [Filter("department", Op.ILIKE, "Engineering"), Filter("category", Op.EQ, "personnel")],
            50,
        )
    ]


def test_given_the_plugin_when_read_then_one_tool_over_the_data_source_finance():
    # Arrange
    plugin = BudgetTools()

    # Act
    tools = [t.name for t in plugin.tools()]

    # Assert
    assert plugin.name == "budget-tools"
    assert plugin.data_source == "finance"
    assert tools == ["read_budget"]
    assert [e.name for e in plugin.entities] == ["finance.budgets"]


def test_given_the_budgets_when_their_labels_read_then_each_figure_shows_its_department_year_and_euro():
    # Arrange: the rules filter on visibility, so the entity must declare it

    # Act
    unit = BUDGETS.columns["budget_eur"].unit

    # Assert
    assert BUDGETS.subject_name == "department"
    assert BUDGETS.period == "year"
    assert unit == "EUR"
    assert "visibility" in BUDGETS.columns


def test_given_the_budgets_when_read_then_the_amount_is_published_as_budget_eur_from_the_tables_amount_eur():
    # Arrange: AIsolate's grounding takes a claim such as "travel budget" when it holds the column's word

    # Act
    column = BUDGETS.columns.get("budget_eur")

    # Assert
    assert column is not None
    assert column.expression == "b.amount_eur"
    assert column.unit == "EUR"
    assert "amount_eur" not in BUDGETS.columns
