import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";

const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();

test("Plaid controls require login and CSRF; browser authorization can resume and complete", async ({
  page,
}) => {
  expect(new URL(String(test.info().project.use.baseURL)).port).toBe("18080");
  expect((await page.request.get("/api/plaid/status")).status()).toBe(401);
  expect(
    (await page.request.post("/api/plaid/link", { data: {} })).status(),
  ).toBe(403);
  await page.goto("/");
  await page.getByLabel("Username").fill("household");
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Open my dashboard" }).click();
  await expect(
    page.getByRole("button", { name: "Connections", exact: true }),
  ).toBeVisible();
  expect(
    (await page.request.post("/api/plaid/link", { data: {} })).status(),
  ).toBe(403);
  await page.getByRole("button", { name: "Connections", exact: true }).click();
  await expect(
    page.getByText("Plaid credentials are not configured", { exact: false }),
  ).toBeVisible();
  await expect(
    page.getByRole("button", { name: "Connect an institution" }),
  ).toHaveCount(0);
  // Isolated UI fixture only: the packaged app has no synthetic production provider.
  const session = {
    id: "00000000-0000-0000-0000-000000000015",
    state: "WAITING",
    url: "https://secure.plaid.com/hl/browser-fixture",
    expiresAt: "2099-01-01T00:00:00Z",
    connectionId: null,
  };
  let pending = false;
  let checks = 0;
  let states = 0;
  await page.route("**/api/plaid/status", (route) =>
    route.fulfill({ json: { configured: true, environment: "production" } }),
  );
  await page.route("**/api/plaid/link", (route) => {
    if (route.request().method() === "POST") {
      pending = true;
      return route.fulfill({ json: session });
    }
    return pending
      ? route.fulfill({ json: session })
      : route.fulfill({ status: 204 });
  });
  await page.route("**/api/plaid/link/*/check", (route) => {
    checks++;
    expect(route.request().headers()["x-tyfi-background"]).toBe("true");
    return route.fulfill({
      json: {
        ...session,
        state: "CONNECTED",
        url: null,
        connectionId: "00000000-0000-0000-0000-000000000016",
        sync: {
          phase: "RUNNING",
          lastSuccessAt: null,
          retryAt: null,
          message: null,
        },
      },
    });
  });
  await page.route("**/api/plaid/connections/*/sync-state", (route) => {
    states++;
    return route.fulfill({
      json: {
        phase: states > 1 ? "SYNCED" : "RETRY_SCHEDULED",
        lastSuccessAt: states > 1 ? new Date().toISOString() : null,
        retryAt: new Date(Date.now() + 120000).toISOString(),
        message: null,
      },
    });
  });
  await page.reload();
  await page.getByRole("button", { name: "Connections", exact: true }).click();
  await page.getByRole("button", { name: "Connect an institution" }).click();
  await expect(
    page.getByRole("link", { name: "Continue in browser" }),
  ).toHaveAttribute("href", session.url);
  await expect(
    page.getByRole("link", { name: "Continue in browser" }),
  ).toHaveAttribute("rel", "noreferrer");
  await page.getByRole("button", { name: "Overview", exact: true }).click();
  await expect.poll(() => states, { timeout: 15000 }).toBeGreaterThan(1);
  await page.getByRole("button", { name: "Connections", exact: true }).click();
  await expect(
    page.getByText(
      "Connected. Your accounts and latest available data have been refreshed.",
      { exact: true },
    ),
  ).toBeVisible({ timeout: 15000 });
  expect(checks).toBeGreaterThan(0);
  expect(states).toBeGreaterThan(1);
  await expect(
    page.getByRole("link", { name: "Continue in browser" }),
  ).toHaveCount(0);
  await expect(
    page.getByRole("button", { name: "Connect an institution" }),
  ).toBeVisible();
});
