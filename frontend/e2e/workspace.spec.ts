import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";
const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();
test("custom workspace persists without changing finances; investments and retirement are optional", async ({
  page,
}) => {
  test.setTimeout(120000);
  page.setDefaultTimeout(10000);
  const origin = new URL(String(test.info().project.use.baseURL));
  expect(origin.port).toBe("18080");
  expect(["127.0.0.1", "localhost", "[::1]"]).toContain(origin.hostname);
  const errors: string[] = [];
  page.on("pageerror", (e) => errors.push(e.message));
  async function get(path: string) {
    const r = await page.request.get(`/api${path}`, { timeout: 10000 });
    expect(r.ok()).toBeTruthy();
    return r.json();
  }
  async function mutate(method: string, path: string, data?: unknown) {
    const csrf = await get("/csrf");
    const r = await page.request.fetch(`/api${path}`, {
      method,
      headers: { [csrf.headerName]: csrf.token },
      data,
    });
    expect(r.ok(), `${method} ${path}`).toBeTruthy();
    return r;
  }
  async function nav(name: string) {
    await page.getByRole("button", { name, exact: true }).click();
    await expect(
      page.getByRole("heading", {
        name:
          name === "Overview" ? "A little clarity for your everyday." : name,
        exact: true,
      }),
    ).toBeVisible();
  }
  await page.goto("/");
  await page.getByLabel("Username").fill("household");
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Open my dashboard" }).click();
  await expect(
    page.getByRole("button", { name: "Settings", exact: true }),
  ).toBeVisible();
  const original = await get("/workspace");
  try {
    await nav("Settings");
    const custom = page.getByRole("region", {
      name: "Customize Tyfi",
      exact: true,
    });
    const presetPanel = original.configured
      ? custom
      : page.getByRole("region", {
          name: "Set up your workspace",
          exact: true,
        });
    await presetPanel
      .getByRole("button", { name: /Everyday finances/ })
      .click();
    await presetPanel
      .getByRole("button", {
        name: original.configured ? "Save customization" : "Open my workspace",
        exact: true,
      })
      .click();
    await expect(
      page.getByRole("button", { name: "Debt", exact: true }),
    ).toHaveCount(0);
    await expect(
      page.getByRole("button", { name: "Retirement", exact: true }),
    ).toHaveCount(0);
    await expect(
      page.getByRole("button", { name: "Investments", exact: true }),
    ).toHaveCount(0);
    await page.reload();
    await expect(
      page.getByRole("button", { name: "Retirement", exact: true }),
    ).toHaveCount(0);
    await nav("Overview");
    await expect(
      page.getByRole("heading", { name: "Budget check-in", exact: true }),
    ).toHaveCount(0);
    await expect(
      page.getByRole("heading", {
        name: "This month, at a glance",
        exact: true,
      }),
    ).toBeVisible();
    const before = await get("/accounts");
    const totalsBefore = await get("/dashboard");
    await nav("Settings");
    await custom.getByRole("button", { name: /Full household/ }).click();
    await custom
      .getByRole("button", {
        name: "Drag Monthly income and spending",
        exact: true,
      })
      .dragTo(custom.locator('[data-widget-id="netWorth"]'));
    await custom
      .getByRole("button", { name: "Save customization", exact: true })
      .click();
    await expect(
      page.getByRole("button", { name: "Investments", exact: true }),
    ).toBeVisible();
    await expect(
      page.getByRole("button", { name: "Retirement", exact: true }),
    ).toBeVisible();
    await page.screenshot({
      path: "test-results/customize-desktop.png",
      fullPage: true,
    });
    const after = await get("/accounts");
    expect(after).toEqual(before);
    const totalsAfter = await get("/dashboard");
    expect(totalsAfter.netWorth).toBe(totalsBefore.netWorth);
    await page.reload();
    await nav("Overview");
    const order = await page
      .locator(".custom-dashboard>[data-widget]")
      .evaluateAll((nodes) => nodes.map((n) => n.getAttribute("data-widget")));
    expect(order.slice(0, 2)).toEqual(["monthly", "netWorth"]);
    await mutate("POST", "/accounts", {
      name: "Optional TSP test",
      institution: "Synthetic test only",
      type: "TSP",
      currency: "USD",
      ownerLabel: "Browser test",
      balance: "1000",
      included: true,
    });
    await page.reload();
    await nav("Investments");
    await page
      .getByLabel("Investment account", { exact: true })
      .selectOption({ label: "Optional TSP test · USD" });
    const set = page.locator("section").filter({
      has: page.getByRole("heading", {
        name: "Record a holding set",
        exact: true,
      }),
    });
    await set.getByLabel("Symbol / fund code", { exact: true }).fill("C");
    await set.getByLabel("Holding name", { exact: true }).fill("TSP C Fund");
    await set.getByLabel("Quantity", { exact: true }).fill("10");
    await set.getByLabel("Market value (USD)", { exact: true }).fill("1000");
    await set
      .getByRole("button", { name: "Save holding set", exact: true })
      .click();
    await expect(
      page
        .getByRole("table", { name: "Investment holdings", exact: true })
        .getByRole("row", { name: /C TSP C Fund/ }),
    ).toContainText("$1,000.00");
    const activity = page.locator("section").filter({
      has: page.getByRole("heading", {
        name: "Record investment activity",
        exact: true,
      }),
    });
    await activity
      .getByLabel("Stable activity identifier", { exact: true })
      .fill("test-contribution-1");
    await activity
      .getByLabel("Activity amount (USD)", { exact: true })
      .fill("100");
    await activity
      .getByLabel("Activity description", { exact: true })
      .fill("Synthetic contribution");
    await activity
      .getByRole("button", { name: "Save activity", exact: true })
      .click();
    await expect(
      page.getByRole("table", { name: "Investment activity" }),
    ).toContainText("Synthetic contribution");
    await page.reload();
    await nav("Investments");
    await page
      .getByLabel("Investment account", { exact: true })
      .selectOption({ label: "Optional TSP test · USD" });
    await expect(
      page.getByRole("table", { name: "Investment holdings" }),
    ).toContainText("TSP C Fund");
    await nav("Retirement");
    await page
      .getByLabel("Scenario name", { exact: true })
      .fill("Browser retirement scenario");
    await page.getByLabel("Current age", { exact: true }).fill("40");
    await page.getByLabel("Retirement age", { exact: true }).fill("41");
    await page.getByLabel("Projection through age", { exact: true }).fill("43");
    await page
      .getByLabel("Starting retirement balance", { exact: true })
      .fill("1000");
    await page
      .getByLabel("Monthly contribution until retirement", { exact: true })
      .fill("100");
    await page
      .getByLabel("Nominal annual return (%)", { exact: true })
      .fill("0");
    await page.getByLabel("Annual inflation (%)", { exact: true }).fill("0");
    await page
      .getByLabel("Monthly retirement spending (today’s money)", {
        exact: true,
      })
      .fill("0");
    await page
      .getByRole("button", { name: "Save scenario", exact: true })
      .click();
    const result = page.getByRole("region", {
      name: "Retirement projection results",
    });
    await expect(result).toContainText("$2,200.00");
    await expect(result).toContainText("Not reached within the projection");
    await page.reload();
    await nav("Retirement");
    await page
      .getByLabel("Saved retirement scenario", { exact: true })
      .selectOption({ label: "Browser retirement scenario" });
    await expect(
      page.getByLabel("Starting retirement balance", { exact: true }),
    ).toHaveValue("1000");
    await page
      .getByRole("button", { name: "Calculate projection", exact: true })
      .click();
    await expect(result).toContainText("$2,200.00");
    await page.screenshot({
      path: "test-results/retirement-desktop.png",
      fullPage: true,
    });
    await page.setViewportSize({ width: 390, height: 844 });
    await expect
      .poll(() =>
        page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
      )
      .toBe(true);
    await page.screenshot({
      path: "test-results/retirement-mobile.png",
      fullPage: true,
    });
    await nav("Settings");
    await custom.getByRole("button", { name: /Everyday finances/ }).click();
    await custom
      .getByRole("button", { name: "Save customization", exact: true })
      .click();
    await expect(
      page.getByRole("button", { name: "Retirement", exact: true }),
    ).toHaveCount(0);
    expect(
      (await get("/investments/retirement/scenarios")).some(
        (s: { name: string }) => s.name === "Browser retirement scenario",
      ),
    ).toBe(true);
    await expect
      .poll(() =>
        page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
      )
      .toBe(true);
    await page.screenshot({
      path: "test-results/customize-mobile.png",
      fullPage: true,
    });
    expect(errors).toEqual([]);
  } finally {
    const current = await get("/workspace");
    await mutate("PUT", "/workspace", {
      ...original,
      revision: current.revision,
      configured: true,
    });
  }
});
