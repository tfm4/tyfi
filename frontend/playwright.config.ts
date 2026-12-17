import { defineConfig } from "@playwright/test";
export default defineConfig({
  testDir: "./e2e",
  fullyParallel: false,
  workers: 1,
  timeout: 30000,
  use: {
    browserName: process.env.E2E_BROWSER === "webkit" ? "webkit" : "chromium",
    baseURL: process.env.E2E_BASE_URL ?? "http://127.0.0.1:18080",
    viewport: { width: 1440, height: 1000 },
    screenshot: "only-on-failure",
    trace: "off",
  },
  reporter: "list",
});
