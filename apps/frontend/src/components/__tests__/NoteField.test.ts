import { createElement, type ComponentProps } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { NoteField } from "../NoteField";

type Props = ComponentProps<typeof NoteField>;

const field = (over: Partial<Props> = {}) =>
  renderToStaticMarkup(
    createElement(NoteField, {
      label: "Why you refuse it",
      required: true,
      value: "",
      refused: [],
      onChange: () => undefined,
      ...over,
    }),
  );

describe("NoteField", () => {
  it("given_a_note_outside_the_basic_plane_when_rendered_then_counted_in_characters", () => {
    // Arrange / Act: two characters, four UTF-16 units
    const html = field({ value: "𝔸𝔸" });

    // Assert
    expect(html).toContain("2 / 2000");
  });

  it("given_a_note_too_long_when_rendered_then_said_under_it_as_it_is_typed", () => {
    // Arrange / Act
    const html = field({ value: "a".repeat(2001) });

    // Assert
    expect(html).toContain("at most 2000 characters, not 2001");
    expect(html).toContain('aria-invalid="true"');
  });

  it("given_an_empty_note_as_a_refusal_starts_when_rendered_then_no_error_yet", () => {
    // Arrange / Act
    const html = field();

    // Assert
    expect(html).not.toContain("required");
    expect(html).not.toContain("aria-invalid");
  });

  it("given_a_note_the_backend_refused_when_rendered_then_why_under_it", () => {
    // Arrange / Act: a note the backend reads as blank
    const html = field({ value: "\u001f", refused: ["note: required"] });

    // Assert
    expect(html).toMatch(/id="field-note-error"[\s\S]*required/);
    expect(html).toContain('aria-invalid="true"');
  });

  it("given_an_optional_note_when_rendered_then_said_optional", () => {
    // Arrange / Act
    const html = field({ label: "Note for the reviewer", required: false });

    // Assert
    expect(html).toContain("Note for the reviewer");
    expect(html).toContain("(optional)");
  });
});
