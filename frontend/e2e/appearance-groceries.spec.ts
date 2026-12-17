import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";

const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();

test("dark-only startup ignores device theme; demo is absent and USD groceries stand alone", async ({
  page,
}) => {
  test.setTimeout(120000);
  expect(new URL(String(test.info().project.use.baseURL)).port).toBe("18080");
  const errors: string[] = [];
  page.on("pageerror", (e) => errors.push(e.message));
  await page.emulateMedia({ colorScheme: "light" });
  await page.goto("/");
  await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
  await expect(page.locator("html")).toHaveCSS(
    "background-color",
    "rgb(17, 27, 24)",
  );
  await page.getByLabel("Username").fill("household");
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Open my dashboard" }).click();
  await expect(
    page.getByRole("button", { name: "Settings", exact: true }),
  ).toBeVisible();
  async function get(path: string) {
    const r = await page.request.get("/api" + path);
    expect(r.ok()).toBeTruthy();
    return r.json();
  }
  async function change(method: string, path: string, data?: unknown) {
    const csrf = await get("/csrf");
    const r = await page.request.fetch("/api" + path, {
      method,
      data,
      headers: { [csrf.headerName]: csrf.token },
    });
    expect(r.ok(), `${method} ${path}`).toBeTruthy();
    return r;
  }
  await change("DELETE", "/data", {
    confirmation: "DELETE ALL FINANCIAL DATA",
  });
  const initial = await get("/workspace");
  await change("PUT", "/workspace", { ...initial, configured: true });
  await change("POST", "/accounts", {
    name: "My own checking",
    institution: "Manual test",
    type: "CHECKING",
    currency: "USD",
    balance: "1234.56",
    included: true,
  });
  await page.reload();
  await page.getByRole("button", { name: "Settings", exact: true }).click();
  const before = await get("/accounts");
  const totals = await get("/dashboard");
  await expect(page.getByLabel("Color theme")).toHaveCount(0);
  await page.reload();
  await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
  expect(await get("/accounts")).toEqual(before);
  expect((await get("/dashboard")).netWorth).toBe(totals.netWorth);
  await page.screenshot({
    path: "test-results/dark-overview.png",
    fullPage: true,
  });
  await page.getByRole("button", { name: "Accounts", exact: true }).click();
  await page.getByRole("button", { name: "Add account", exact: true }).click();
  await expect(page.getByRole("dialog")).toBeVisible();
  await page.screenshot({
    path: "test-results/dark-account-dialog.png",
    fullPage: true,
  });
  await page
    .getByRole("dialog")
    .getByRole("button", { name: "Close", exact: true })
    .click();
  await page.getByRole("button", { name: "Settings", exact: true }).click();
  await page.emulateMedia({ colorScheme: "dark" });
  await expect(page.locator("html")).toHaveCSS("color-scheme", "dark");
  await page.emulateMedia({ colorScheme: "light" });
  await expect(page.locator("html")).toHaveCSS("color-scheme", "dark");
  await expect(
    page.getByRole("heading", { name: /exchange.rate|EUR/i }),
  ).toHaveCount(0);

  const csrf = await get("/csrf");
  for (const path of [
    "/connections/mock",
    "/demo/disable",
    "/demo/resume",
    "/fx/refresh",
    "/exchange-rates/eur-usd",
  ]) {
    const retired = await page.request.post("/api" + path, {
      headers: { [csrf.headerName]: csrf.token },
    });
    expect(retired.status()).toBe(404);
  }
  await page.getByRole("button", { name: "Connections", exact: true }).click();
  await expect(
    page.getByRole("button", { name: "Try synthetic household" }),
  ).toHaveCount(0);
  await expect(
    page.getByRole("region", { name: "Demo data", exact: true }),
  ).toHaveCount(0);
  const own = (await get("/accounts"))[0];
  const today = (await get("/dashboard")).asOf;
  await change("POST", "/transactions", {
    accountId: own.id,
    externalId: "own-usd-grocery",
    date: today,
    description: "Card-posted USD groceries",
    amount: "-12.34",
    kind: "EXPENSE",
    category: "groceries",
  });
  await page.getByRole("button", { name: "Insights", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "USD grocery basket", exact: true }),
  ).toBeVisible();
  await expect(
    page.getByRole("heading", { name: "EUR grocery basket", exact: true }),
  ).toHaveCount(0);
  const insights = await get(`/analytics/spending?from=${today}&to=${today}`);
  expect(insights.groceries.current).toEqual([
    { currency: "USD", amount: "12.34" },
  ]);
  await page.screenshot({
    path: "test-results/usd-grocery-basket.png",
    fullPage: true,
  });
  expect(errors).toEqual([]);
});
