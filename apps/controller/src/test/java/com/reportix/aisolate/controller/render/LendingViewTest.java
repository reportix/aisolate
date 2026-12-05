package com.reportix.aisolate.controller.render;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A view of lending may be logged or land in an exception's message, and a borrowing pod's secret
 * goes nowhere but its Secret's data.
 */
class LendingViewTest {

  /** 43 characters of the base64url alphabet, as a lending's secret is. */
  private static final String SECRET = "Zm9vYmFyYmF6cXV4_-0123456789abcdefghijklmno";

  @Test
  void givenABorrowedEntry_whenPrinted_thenItsSecretIsLeftOut() {
    // Arrange
    LendingView.Borrowed borrowed =
        new LendingView.Borrowed("hr", "hr-contracts", "v2", SECRET, List.of("read_headcount"));
    LendingView view = new LendingView(List.of(), List.of(borrowed));

    // Act
    String entry = borrowed.toString();
    String whole = view.toString();

    // Assert: the rest stays, so a line still tells which lending it is
    assertThat(entry).doesNotContain(SECRET).contains("hr-contracts", "v2", "read_headcount");
    assertThat(whole).doesNotContain(SECRET).contains(entry);
  }
}
