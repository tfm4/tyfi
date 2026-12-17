import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";
const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();
// This suite belongs on the isolated compose.e2e project, never on a real household database.
test("household login, account ledger, CSV idempotency and exports", async ({
  page,
}) => {
  expect(new URL(String(test.info().project.use.baseURL)).port).toBe("18080");
  const failures: string[] = [];
  page.on("pageerror", (e) => failures.push(e.message));
  async function retryAfterLostSave(path: string) {
    let dropped = false;
    await page.route(path, async (route) => {
      if (route.request().method() !== "POST" || dropped) {
        await route.continue();
        return;
      }
      const saved = await route.fetch();
      expect(saved.ok()).toBe(true);
      dropped = true;
      await route.abort();
    });
    const dialog = page.getByRole("dialog");
    const save = dialog.getByRole("button", { name: "Save record" });
    await save.click();
    await expect(dialog.getByRole("alert")).toBeVisible();
    expect(dropped).toBe(true);
    await save.click();
    await expect(dialog).toBeHidden();
    await page.unroute(path);
  }
  await page.goto("/");
  await page.getByLabel("Username").fill("household");
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Open my dashboard" }).click();
  await expect(
    page.getByRole("heading", { name: "A little clarity for your everyday." }),
  ).toBeVisible();
  const csrf = await (await page.request.get("/api/csrf")).json();
  const cleared = await page.request.delete("/api/data", {
    headers: { [csrf.headerName]: csrf.token },
    data: { confirmation: "DELETE ALL FINANCIAL DATA" },
  });
  expect(cleared.status()).toBe(204);
  await page.route("**/api/dashboard", (route) =>
    route.fulfill({ status: 503 }),
  );
  await page.reload();
  await expect(page.getByText(/^Could not load overview/i)).toBeVisible();
  await page.getByRole("button", { name: "Refresh view" }).click();
  await expect(page.getByText(/^Could not load overview/i)).toBeVisible();
  await expect(page.locator(".banner.success")).toHaveCount(0);
  await page.getByRole("button", { name: "Accounts", exact: true }).click();
  await page.getByRole("button", { name: "Add account", exact: true }).click();
  await page
    .getByLabel("Account name", { exact: true })
    .fill("Browser test checking");
  await page.getByLabel("Financial institution").fill("Synthetic test bank");
  await page.getByLabel("Current balance").fill("1000.25");
  await retryAfterLostSave("**/api/accounts");
  await expect(
    page.getByRole("heading", { name: "Browser test checking" }),
  ).toBeVisible();
  await expect(page.getByText("$1,000.25", { exact: true })).toBeVisible();
  await page.unroute("**/api/dashboard");
  await page.getByRole("button", { name: "Transactions", exact: true }).click();
  await page.getByRole("button", { name: "Add transaction" }).click();
  await page
    .getByLabel("Description", { exact: true })
    .fill("Browser grocery purchase");
  const amount = page.getByLabel("Amount (negative for outflows)");
  const category = page
    .getByRole("dialog")
    .getByRole("combobox", { name: "Category", exact: true });
  await expect(category).toHaveValue("uncategorized");
  await category.selectOption("groceries");
  await amount.fill("12.34");
  await page.getByRole("button", { name: "Save record" }).click();
  await expect(page.getByRole("dialog").getByRole("alert")).toContainText(
    /negative/i,
  );
  await amount.fill("-12.34");
  await retryAfterLostSave("**/api/transactions");
  await expect(
    page.getByText("Browser grocery purchase", { exact: true }),
  ).toBeVisible();
  const missingCsrf = await page.request.post("/api/accounts", { data: {} });
  expect(missingCsrf.status()).toBe(403);
  await page
    .getByRole("button", { name: "Data & reports", exact: true })
    .click();
  const data = Buffer.from(
    "external_id,date,description,amount,currency,kind,category\nbrowser-csv,2026-11-01,CSV grocery purchase,-6.50,USD,EXPENSE,groceries\n",
  );
  await page
    .getByRole("region", { name: "Standard transaction CSV import" })
    .getByLabel("CSV file")
    .setInputFiles({ name: "test.csv", mimeType: "text/csv", buffer: data });
  await page.getByRole("button", { name: "Import CSV" }).click();
  await expect(page.getByRole("status")).toContainText("CSV processed");
  await page.getByRole("button", { name: "Import CSV" }).click();
  await expect(page.getByRole("status")).toContainText("CSV processed");
  const records = await (
    await page.request.get("/api/transactions?search=CSV%20grocery")
  ).json();
  expect(records).toHaveLength(1);
  expect(records[0].amount).toMatch(/^-6\.50/);
  const full = await (await page.request.get("/api/export")).json();
  expect(full.account).toHaveLength(1);
  expect(full.ledger_transaction).toHaveLength(2);
  expect(JSON.stringify(full)).not.toContain("password_hash");
  expect(JSON.stringify(full)).not.toContain("encrypted_token");
  await page.getByRole("button", { name: "Overview", exact: true }).click();
  await expect(
    page.getByText("HOUSEHOLD NET WORTH", { exact: true }),
  ).toBeVisible();
  const historyReport = await (await page.request.get("/api/dashboard")).json();
  const completeHistory = historyReport.history.filter(
    (point: { complete?: boolean }) => point.complete !== false,
  );
  if (completeHistory.length > 1)
    await expect(page.locator(".recharts-area-curve")).toBeVisible();
  else
    await expect(
      page.getByText("Your first balance observation is saved.", {
        exact: false,
      }),
    ).toBeVisible();
  await page.screenshot({
    path: "test-results/dashboard-desktop.png",
    fullPage: true,
  });
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(
    page.getByRole("heading", { name: "A little clarity for your everyday." }),
  ).toBeVisible();
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  ).toBe(true);
  await page.screenshot({
    path: "test-results/dashboard-mobile.png",
    fullPage: true,
  });
  expect(failures).toEqual([]);
  await page.getByRole("button", { name: "Sign out" }).click();
  await expect(
    page.getByRole("heading", { name: "Sign in to your household" }),
  ).toBeVisible();
});
