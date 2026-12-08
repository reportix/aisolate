import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/** Next writes a NEXT_PUBLIC_ variable into the JavaScript at build: one image per install again. */
const INLINED = /process\.env(\.|\[\s*["'])NEXT_PUBLIC_/;

const ROOTS = {
  "apps/frontend/src": new URL("../", import.meta.url),
  "libs/ui/src": new URL("../../../../libs/ui/src/", import.meta.url),
};

function sources(): Map<string, string> {
  const read = new Map<string, string>();
  for (const [name, url] of Object.entries(ROOTS)) {
    const root = fileURLToPath(url);
    for (const file of readdirSync(root, { recursive: true, encoding: "utf8" })) {
      if (!/\.[cm]?[jt]sx?$/.test(file)) continue;
      read.set(`${name}/${file}`, readFileSync(join(root, file), "utf8"));
    }
  }
  return read;
}

describe("the sources", () => {
  it("givenTheSources_whenRead_thenNoneReadsANextPublicVariable", () => {
    // Arrange / Act
    const read = sources();
    const inlining = [...read].filter(([, text]) => INLINED.test(text)).map(([file]) => file);

    // Assert: both trees were read, so an empty list means none matched
    expect(read.has("apps/frontend/src/lib/env.ts")).toBe(true);
    expect(read.has("libs/ui/src/runtime-config.ts")).toBe(true);
    expect(inlining).toEqual([]);
  });
});
