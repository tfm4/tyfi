import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";

const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();

test("dark-only USD forms accept dollar amounts and dashboard widgets drag and persist", async ({
  page,
}) => {
  test.setTimeout(120000);
  page.setDefaultTimeout(10000);
  expect(new URL(String(test.info().project.use.baseURL)).port).toBe("18080");
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  await page.emulateMedia({ colorScheme: "light" });
  await page.goto("/");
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
  async function change(method: string, path: string, data: unknown) {
    const csrf = await get("/csrf");
    const r = await page.request.fetch("/api" + path, {
      method,
      data,
      headers: { [csrf.headerName]: csrf.token },
    });
    expect(r.ok(), path).toBeTruthy();
    return r;
  }
  async function nav(name: string) {
    await page.getByRole("button", { name, exact: true }).click();
    await expect(
      page.getByRole("heading", { name, exact: true }),
    ).toBeVisible();
    await expect(
      page.locator("select option").filter({ hasText: /^EUR$/ }),
    ).toHaveCount(0);
  }
  await change("DELETE", "/data", {
    confirmation: "DELETE ALL FINANCIAL DATA",
  });
  const prefs = await get("/workspace");
  await change("PUT", "/workspace", {
    ...prefs,
    configured: true,
    features: ["goals", "debt"],
    widgets: ["netWorth", "monthly", "recent", "goals"],
  });
  await page.reload();
  await nav("Accounts");
  await page.getByRole("button", { name: "Add account", exact: true }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByLabel("Account name", { exact: true }).fill("USD card");
  await dialog.getByLabel("Financial institution").fill("Disposable test");
  await dialog.locator('select[name="type"]').selectOption("CREDIT_CARD");
  await dialog.getByLabel("Current balance").fill("$500.00");
  await dialog.getByRole("button", { name: "Save record" }).click();
  await expect(
    page.getByRole("heading", { name: "USD card", exact: true }),
  ).toBeVisible();
  const before = await get("/accounts");
  expect(before[0].currency).toBe("USD");
  expect(before[0].balance).toMatch(/^500(?:\.0+)?$/);
  await nav("Savings goals");
  await page.getByLabel("Goal name", { exact: true }).fill("Emergency fund");
  const target = page.getByLabel("Target amount", { exact: true });
  await expect(target).toHaveAttribute("type", "text");
  await target.fill("$1,234.56");
  await page.getByLabel("Target date", { exact: true }).fill("2027-12-01");
  await page.getByRole("button", { name: "Create goal", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "Emergency fund", exact: true }),
  ).toBeVisible();
  expect((await get("/planning/goals"))[0].target).toBe("1234.56");
  await page.getByLabel("Goal name", { exact: true }).fill("Invalid amount");
  await target.fill("1,2");
  await page.getByLabel("Target date", { exact: true }).fill("2027-12-01");
  await page.getByRole("button", { name: "Create goal", exact: true }).click();
  await expect(page.getByRole("alert")).toContainText(
    "Target amount: Enter a dollar amount",
  );
  expect(await get("/planning/goals")).toHaveLength(1);
  await nav("Debt");
  const details = page
    .locator("section")
    .filter({
      has: page.getByRole("heading", { name: "Payment details", exact: true }),
    })
    .last();
  await details.getByLabel("APR (%)", { exact: true }).fill("19.99");
  await details
    .getByLabel("Minimum payment (USD)", { exact: true })
    .fill("$25.50");
  await details.getByLabel("Due day of month").fill("15");
  await details
    .getByLabel("Credit limit (USD)", { exact: true })
    .fill("$1,000.00");
  await details.getByRole("button", { name: "Save debt details" }).click();
  await expect(page.locator(".finance-pages").getByRole("status")).toContainText("Changes saved.");
  const debt = (await get("/planning/debts"))[0];
  expect(debt.minimumPayment).toBe("25.5");
  expect(debt.creditLimit).toBe("1000");
  await page
    .getByLabel("Extra monthly payment", { exact: true })
    .fill("$12.34");
  await page
    .getByRole("button", { name: "Calculate payoff", exact: true })
    .click();
  await expect(
    page.getByRole("heading", { name: "Payoff projection · USD", exact: true }),
  ).toBeVisible();
  expect(await get("/accounts")).toEqual(before);
  await page.screenshot({ path: "test-results/usd-debt.png", fullPage: true });
  await nav("Settings");
  await expect(page.getByLabel("Color theme")).toHaveCount(0);
  await expect(
    page.getByRole("heading", { name: /exchange.rate|EUR/i }),
  ).toHaveCount(0);
  await expect(
    page.getByRole("button", { name: /^Move .* (up|down)$/ }),
  ).toHaveCount(0);
  const custom = page.getByRole("region", {
    name: "Customize Tyfi",
    exact: true,
  });
  await custom
    .getByRole("button", {
      name: "Drag Monthly income and spending",
      exact: true,
    })
    .dragTo(custom.locator('[data-widget-id="netWorth"]'));
  await expect(custom.locator("[data-widget-id]").first()).toHaveAttribute(
    "data-widget-id",
    "monthly",
  );
  await custom
    .getByRole("button", { name: "Save customization", exact: true })
    .click();
  await expect
    .poll(async () => (await get("/workspace")).widgets[0])
    .toBe("monthly");
  await page.reload();
  await nav("Settings");
  await expect(custom.locator("[data-widget-id]").first()).toHaveAttribute(
    "data-widget-id",
    "monthly",
  );
  const handle = custom.getByRole("button", {
    name: "Drag Monthly income and spending",
    exact: true,
  });
  await handle.focus();
  await handle.press("Space");
  await handle.press("ArrowDown");
  await handle.press("Space");
  await expect(custom.locator("[data-widget-id]").nth(1)).toHaveAttribute(
    "data-widget-id",
    "monthly",
  );
  await custom
    .getByRole("button", { name: "Save customization", exact: true })
    .click();
  await expect
    .poll(async () => (await get("/workspace")).widgets[1])
    .toBe("monthly");
  await page.screenshot({
    path: "test-results/draggable-settings.png",
    fullPage: true,
  });
  expect(await get("/accounts")).toEqual(before);
  expect(errors).toEqual([]);
});
