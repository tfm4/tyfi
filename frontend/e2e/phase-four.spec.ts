import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";
const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();
test("phase four reports, explainable anomalies and forecast-only cash plans", async ({
  page,
}) => {
  test.setTimeout(90000);
  page.setDefaultTimeout(10000);
  const origin = new URL(String(test.info().project.use.baseURL));
  expect(origin.port).toBe("18080");
  expect(["127.0.0.1", "localhost", "[::1]"]).toContain(origin.hostname);
  const errors: string[] = [];
  page.on("pageerror", (e) => errors.push(e.message));
  async function get(path: string) {
    const r = await page.request.get("/api" + path);
    expect(r.ok(), path).toBeTruthy();
    return r.json();
  }
  async function change(method: string, path: string, data: unknown) {
    const csrf = await get("/csrf");
    const r = await page.request.fetch("/api" + path, {
      method,
      headers: { [csrf.headerName]: csrf.token },
      data,
    });
    expect(r.ok(), path).toBeTruthy();
    return r;
  }
  async function nav(name: string) {
    await page.getByRole("button", { name, exact: true }).click();
    await expect(
      page.getByRole("heading", { name, exact: true }),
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
    await change("DELETE", "/data", {
      confirmation: "DELETE ALL FINANCIAL DATA",
    });
    await change("PUT", "/workspace", {
      ...original,
      configured: true,
      features: [
        "budgets",
        "goals",
        "debt",
        "bills",
        "insights",
        "investments",
        "retirement",
        "reports",
        "forecast",
        "anomalies",
      ],
    });
    await change("POST", "/accounts", {
      name: "Forecast checking",
      institution: "Synthetic Phase4",
      type: "CHECKING",
      currency: "USD",
      balance: "1000",
      included: true,
    });
    const account = (await get("/accounts")).find(
      (a: { name: string }) => a.name === "Forecast checking",
    );
    const today = new Date();
    const date = (offset: number) => {
      const d = new Date(today);
      d.setDate(d.getDate() + offset);
      return d.toISOString().slice(0, 10);
    };
    for (const [offset, amount] of [
      [-30, "-10"],
      [-20, "-10"],
      [-10, "-10"],
      [0, "-100"],
    ] as const)
      await change("POST", "/transactions", {
        accountId: account.id,
        externalId: "phase4-" + offset,
        date: date(offset),
        description: "Repeated local merchant",
        amount,
        kind: "EXPENSE",
        category: "groceries",
      });
    await change("POST", "/recurring", {
      merchant: "Forecast rent",
      accountId: account.id,
      amount: "200",
      currency: "USD",
      frequency: "MONTHLY",
      nextDate: date(1),
      isSubscription: false,
    });
    await page.reload();
    await nav("Reports");
    await page.getByLabel("Report from", { exact: true }).fill(date(-40));
    await page.getByLabel("Report through", { exact: true }).fill(date(0));
    await expect(
      page.getByRole("table", { name: "Category report", exact: true }),
    ).toContainText("$130.00");
    await page
      .getByLabel("Saved report name", { exact: true })
      .fill("Phase4 spending");
    await page
      .getByRole("button", { name: "Save report filters", exact: true })
      .click();
    await expect(
      page.getByRole("button", { name: "Phase4 spending", exact: true }),
    ).toHaveCount(1);
    const csv = await page.request.get(
      `/api/advanced/report.csv?from=${date(-40)}&to=${date(0)}&currency=USD`,
    );
    expect(csv.ok()).toBe(true);
    expect(await csv.text()).toContain("130");
    await nav("Anomalies");
    await expect(
      page.getByRole("heading", {
        name: /Repeated local merchant/i,
        exact: true,
      }),
    ).toBeVisible();
    await page
      .getByRole("button", { name: "Mark reviewed", exact: true })
      .click();
    await expect(
      page.getByRole("heading", {
        name: /Repeated local merchant/i,
        exact: true,
      }),
    ).toHaveCount(0);
    await page
      .getByLabel("Include reviewed suggestions", { exact: true })
      .check();
    await expect(
      page.getByText("Reviewed for this observation.", { exact: true }),
    ).toBeVisible();
    await nav("Forecast");
    await page.getByLabel("Forecast days", { exact: true }).fill("2");
    await page
      .getByLabel("Plan name", { exact: true })
      .fill("Synthetic paycheck");
    await page
      .getByLabel("Signed plan amount (USD)", { exact: true })
      .fill("500");
    await page
      .getByLabel("Plan frequency", { exact: true })
      .selectOption("ONCE");
    await page.getByLabel("Next planned date", { exact: true }).fill(date(1));
    await page
      .getByRole("button", { name: "Save cash-flow plan", exact: true })
      .click();
    await expect(
      page.getByRole("table", { name: "Daily cash estimate", exact: true }),
    ).toContainText("$1,300.00");
    expect(
      (await get("/accounts")).find((a: { id: string }) => a.id === account.id)
        .balance,
    ).toMatch(/^1000(?:\.0+)?$/);
    await page.reload();
    await nav("Forecast");
    await page.getByLabel("Forecast days", { exact: true }).fill("2");
    await expect(
      page.getByRole("table", { name: "Daily cash estimate", exact: true }),
    ).toContainText("$1,300.00");
    await page.screenshot({
      path: "test-results/phase-four-desktop.png",
      fullPage: true,
    });
    await page.setViewportSize({ width: 390, height: 844 });
    await expect
      .poll(() =>
        page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
      )
      .toBe(true);
    await page.screenshot({
      path: "test-results/phase-four-mobile.png",
      fullPage: true,
    });
    expect(errors).toEqual([]);
  } finally {
    const current = await get("/workspace");
    await change("PUT", "/workspace", {
      ...original,
      revision: current.revision,
      configured: true,
    });
  }
});
