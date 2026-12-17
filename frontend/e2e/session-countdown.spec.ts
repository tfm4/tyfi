import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";
const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();

test("logout countdown warns, extends through CSRF and locks the workspace at expiry", async ({
  page,
}) => {
  expect(new URL(String(test.info().project.use.baseURL)).port).toBe("18080");
  await page.goto("/");
  await page.getByLabel("Username").fill("household");
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Open my dashboard" }).click();
  await expect(page.locator(".session-countdown")).toContainText("Session");
  await expect(
    page.getByRole("button", { name: "Stay signed in" }),
  ).toHaveCount(0);
  let phase = "warning";
  let dashboardReads = 0;
  await page.route("**/api/dashboard", async (route) => {
    const response = await route.fetch();
    dashboardReads++;
    const server = Date.now() + (phase === "expiring" ? 7200000 : 3600000);
    await route.fulfill({
      response,
      headers: {
        ...response.headers(),
        "x-tyfi-server-time": String(server),
        "x-tyfi-session-expires-at": String(
          server + (phase === "expiring" ? 1500 : 90000),
        ),
      },
    });
  });
  await page.route("**/api/session/extend", async (route) => {
    expect(route.request().headers()["x-csrf-token"]).toBeTruthy();
    const response = await route.fetch();
    expect(response.status()).toBe(204);
    const server = Date.now() + 3600000;
    await route.fulfill({
      response,
      headers: {
        ...response.headers(),
        "x-tyfi-server-time": String(server),
        "x-tyfi-session-expires-at": String(server + 1800000),
      },
    });
  });
  await page.getByRole("button", { name: "Refresh view" }).click();
  await expect(page.locator(".session-countdown")).toContainText(
    "Signing out in",
  );
  await page.getByRole("button", { name: "Stay signed in" }).click();
  await expect(page.locator(".session-countdown")).toContainText("Session");
  await expect(
    page.getByRole("button", { name: "Stay signed in" }),
  ).toHaveCount(0);
  phase = "expiring";
  await page.getByRole("button", { name: "Refresh view" }).click();
  await expect(
    page.getByRole("button", { name: "Open my dashboard" }),
  ).toBeVisible({ timeout: 8000 });
  expect(dashboardReads).toBeGreaterThan(1);
});
