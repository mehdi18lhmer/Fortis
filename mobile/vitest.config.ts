import { defineConfig } from "vitest/config";

// Unit tests cover pure logic only (receipt parsing, selectors) — no React Native runtime.
export default defineConfig({
  test: { include: ["src/**/*.test.ts"], environment: "node" },
});
