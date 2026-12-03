import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { bedrockRegion, residencyNotice } from "../bedrock";

type Cases = {
  regions: { url: string; region: string | null }[];
  residency: { model: string; url: string; kind: string; notice: string }[];
};

// The file the Java and Python runtimes read: one set of rules, three readers.
const cases: Cases = JSON.parse(
  readFileSync(
    fileURLToPath(new URL("../../../../../conformance/cases/llm/bedrock.json", import.meta.url)),
    "utf8",
  ),
);

describe("bedrock", () => {
  it.each(cases.regions.map((c) => [c.url, c.region] as const))(
    "givenACase_%s_whenItsRegionIsRead_thenTheCasesRegion",
    (url, region) => {
      // Arrange / Act
      const read = bedrockRegion(url);

      // Assert
      expect(read).toBe(region);
    },
  );

  it.each(cases.residency.map((c) => [`${c.model} ${c.url}`, c] as const))(
    "givenACase_%s_whenPlaced_thenTheCasesNotice",
    (_, c) => {
      // Arrange / Act
      const notice = residencyNotice(c.model, c.url);

      // Assert
      expect(notice).toBe(c.notice);
    },
  );
});
