import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { AuditTextNotice } from "@/components/AuditTextNotice";
import { CLEAR_NOTICE } from "../auditText";

const shown = (text: "sealed" | "clear" | null) =>
  renderToStaticMarkup(createElement(AuditTextNotice, { text }));

describe("the audit text notice", () => {
  it("a clear install shows the notice on every page, and it cannot be closed", () => {
    // Arrange / Act
    const html = shown("clear").replaceAll("&#x27;", "'");

    // Assert
    expect(html).toContain(CLEAR_NOTICE);
    expect(html).toContain('role="alert"');
    expect(html).not.toContain("<button");
  });

  it("a sealing install, or one whose mode could not be read, shows none", () => {
    // Arrange / Act / Assert
    expect(shown("sealed")).toBe("");
    expect(shown(null)).toBe("");
  });

  it("says what a clear install keeps and who reads it", () => {
    // Arrange / Act / Assert
    expect(CLEAR_NOTICE).toBe(
      "This install does not seal audit text. Every question, answer and tool argument is kept in clear, and the admin, the auditors and each space's developers read it. Use it for development only.",
    );
  });
});
