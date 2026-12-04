import { fileURLToPath } from "node:url";
import { defineConfig } from "vitest/config";

export default defineConfig({
  // Vitest does not read tsconfig `paths`; mirror the `@/*` alias.
  resolve: { alias: { "@": fileURLToPath(new URL("./src", import.meta.url)) } },
  test: {
    environment: "node",
    include: ["src/**/*.test.ts"],
    // A parameterised test's name is a value of its case, given…_when…_then… whole: shown whole,
    // where the default cuts it at 40 characters.
    taskTitleValueFormatTruncate: 0,
  },
});
