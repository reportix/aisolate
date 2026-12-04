import { describe, expect, it } from "vitest";
import { appendPage } from "../useLoad";

describe("a list read a page at a time takes a next page only for the key it was read for", () => {
  const list = (key: string) => ({ key, items: [1, 2], next: "c2" });

  it("givenTheListOfTheKeyThePageWasReadFor_whenThePageArrives_thenAppendedAndItsNextKept", () => {
    // Arrange
    const add = appendPage("openings/12/events/0", { items: [3], next: null });

    // Act
    const after = add(list("openings/12/events/0"));

    // Assert
    expect(after).toEqual({ key: "openings/12/events/0", items: [1, 2, 3], next: null });
  });

  it("givenAStepReadTheListAgainMeanwhile_whenTheOldPageArrives_thenTheFreshListStaysAsItIs", () => {
    // Arrange: a step bumped the key, and its first page replaced the list before the old next page came
    const fresh = list("openings/12/events/1");
    const add = appendPage("openings/12/events/0", { items: [3], next: "c3" });

    // Act
    const after = add(fresh);

    // Assert
    expect(after).toBe(fresh);
  });

  it("givenNoListYet_whenAPageArrives_thenStillNone", () => {
    // Arrange
    const add = appendPage("openings/12/events/0", { items: [3], next: null });

    // Act
    const after = add(null);

    // Assert
    expect(after).toBeNull();
  });
});
