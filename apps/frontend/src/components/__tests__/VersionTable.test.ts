import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { airlockOf, spaceOf, versionOf } from "@/lib/__tests__/airlock.fixture";
import type { AirlockVersion } from "@/lib/types";
import { emptyVersionForm } from "@/lib/version";
import { VersionTable } from "../VersionTable";

const table = (versions: AirlockVersion[]) =>
  renderToStaticMarkup(
    createElement(VersionTable, { space: spaceOf(), airlock: airlockOf(), versions }),
  );

/** A version nora built from v1: the airlock's list of versions holds it too. */
const built = (version: string) =>
  versionOf({
    version,
    built_from: "v1",
    built_by: "nora@example.com",
    state: "draft",
  });

describe("VersionTable", () => {
  it("given_versions_with_built_ones_when_table_rendered_then_the_developers_versions_alone", () => {
    // Arrange
    const versions = [versionOf({ version: "v1" }), built("trial"), versionOf({ version: "v2" })];

    // Act
    const html = table(versions);

    // Assert
    expect(html).toContain('href="/spaces/acme/airlocks/hr/versions/v1"');
    expect(html).toContain('href="/spaces/acme/airlocks/hr/versions/v2"');
    expect(html).not.toContain("trial");
  });

  it("given_a_connector_when_table_rendered_then_no_endpoint_and_its_tool_server", () => {
    // Arrange: a connector is never asked, so it has no endpoint
    const connector = versionOf({
      version: "archive-v1",
      description: "Minutes of the board",
      endpoint: null,
      form: {
        ...emptyVersionForm(),
        version: "archive-v1",
        connector: { tool_server: "archive" },
        tools: ["search_minutes", "read_minute"],
      },
    });

    // Act
    const html = table([connector]);

    // Assert: Version, Description, Endpoint, Model, Tools
    const cells = [...html.matchAll(/<td[^>]*>(.*?)<\/td>/g)].map((m) =>
      m[1].replace(/<[^>]*>/g, ""),
    );
    expect(cells).toEqual(["archive-v1", "Minutes of the board", "—", "tool server archive", "2"]);
  });

  it("given_built_versions_alone_when_table_rendered_then_no_version_yet", () => {
    // Arrange
    const versions = [built("trial")];

    // Act
    const html = table(versions);

    // Assert
    expect(html).toContain("There are no versions yet.");
    expect(html).not.toContain("trial");
  });
});
