package com.reportix.aisolate.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import org.junit.jupiter.api.Test;

class ColumnTest {

  @Test
  void givenNumberColumn_whenMarkedAFact_thenIllegalArgument() {
    // Arrange
    Column salary = new Column("salary", "c.salary", Column.Type.NUMBER);

    // Act
    Throwable built =
        catchThrowable(
            () -> new Column("salary", "c.salary", Column.Type.NUMBER, null, null, null, true));
    Throwable marked = catchThrowable(salary::asFact);

    // Assert: every typed number is checked anyway
    assertThat(List.of(built, marked))
        .allSatisfy(refused ->
            assertThat(refused)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("column salary is a number: only a text column can be a fact"));
  }

  @Test
  void givenTextColumn_whenAsFact_thenAFactThroughEveryWitherAndNothingElseChanged() {
    // Arrange
    Column drug = new Column("drug", "m.drug", Column.Type.TEXT);

    // Act
    Column fact = drug.asFact();

    // Assert
    assertThat(drug.fact()).isFalse();
    assertThat(fact)
        .isEqualTo(new Column("drug", "m.drug", Column.Type.TEXT, null, null, null, true));
    assertThat(List.of(fact.withUnit("mg"), fact.withUnitFrom("unit"), fact.withDecimals(1)))
        .allMatch(Column::fact);
  }

  @Test
  void givenTheConstructorBeforeFacts_whenAColumnIsBuilt_thenItIsNoFact() {
    // Arrange: the six arguments a plugin compiled against the SDK before facts passes

    // Act
    Column column = new Column("amount", "c.amount", Column.Type.NUMBER, "EUR", null, 2);

    // Assert
    assertThat(column)
        .isEqualTo(new Column("amount", "c.amount", Column.Type.NUMBER, "EUR", null, 2, false));
  }

  @Test
  void givenNumberColumn_whenMarkedAGroup_thenIllegalArgument() {
    // Arrange
    Column year = new Column("year", "b.year", Column.Type.NUMBER);

    // Act
    Throwable built =
        catchThrowable(
            () -> new Column("year", "b.year", Column.Type.NUMBER, null, null, null, false, true));
    Throwable marked = catchThrowable(year::asGroup);

    // Assert: a figure's subject is a name, and no number is one
    assertThat(List.of(built, marked))
        .allSatisfy(refused ->
            assertThat(refused)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("column year is a number: only a text column can be a group"));
  }

  @Test
  void givenTextColumn_whenAsGroup_thenAGroupThroughEveryWitherAndNothingElseChanged() {
    // Arrange
    Column department = new Column("department", "e.department", Column.Type.TEXT);

    // Act
    Column group = department.asGroup();

    // Assert
    assertThat(department.group()).isFalse();
    assertThat(group)
        .isEqualTo(
            new Column(
                "department", "e.department", Column.Type.TEXT, null, null, null, false, true));
    assertThat(
            List.of(
                group.withUnit("mg"),
                group.withUnitFrom("unit"),
                group.withDecimals(1),
                group.asFact()))
        .allMatch(Column::group);
    assertThat(department.asFact().asGroup()).isEqualTo(group.asFact()).matches(Column::fact);
  }

  @Test
  void givenTheConstructorsBeforeGroups_whenAColumnIsBuilt_thenItIsNoGroup() {
    // Arrange: the three, six and seven arguments a plugin compiled against an earlier SDK passes

    // Act
    Column three = new Column("drug", "m.drug", Column.Type.TEXT);
    Column six = new Column("drug", "m.drug", Column.Type.TEXT, null, null, null);
    Column seven = new Column("drug", "m.drug", Column.Type.TEXT, null, null, null, true);

    // Assert
    assertThat(List.of(three, six, seven)).noneMatch(Column::group);
    assertThat(List.of(three.fact(), six.fact(), seven.fact())).containsExactly(false, false, true);
  }
}
