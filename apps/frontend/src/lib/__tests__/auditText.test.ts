import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { AuditTextNotice } from "@/components/AuditTextNotice";
import { CLEAR_NOTICE } from "../auditText";

const shown = (text: "sealed" | "clear" | null) =>
  renderToStaticMarkup(createElement(AuditTextNotice, { text }));

describe("a clear install shows the audit text notice on every page, and nothing else does", () => {
  it("givenAClearInstall_whenRendered_thenTheNoticeAsAnAlertWithNoWayToCloseIt", () => {
    // Arrange / Act
    const html = shown("clear").replaceAll("&#x27;", "'");

    // Assert
    expect(html).toContain(CLEAR_NOTICE);
    expect(html).toContain('role="alert"');
    expect(html).not.toContain("<button");
  });

  it("givenASealingInstallOrAModeNotRead_whenRendered_thenNothing", () => {
    // Arrange / Act / Assert
    expect(shown("sealed")).toBe("");
    expect(shown(null)).toBe("");
  });

  it("givenTheNotice_whenRead_thenItSaysWhatAClearInstallKeepsAndWhoReadsIt", () => {
    // Arrange / Act / Assert
    expect(CLEAR_NOTICE).toBe(
      "This install does not seal audit text. Every question, answer and tool argument is kept in clear, and the admin, the auditors and each space's developers read it. Use it for development only.",
    );
  });
});
