import { test, expect, type Page, type Locator } from "@playwright/test";
import { readFileSync } from "node:fs";

const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();

// Only the disposable compose.e2e database may be cleared by this suite.
// Keep this as one workflow: the shared isolated database is reset once, not
// between dependent steps. The existing config runs files with one worker.
test("phase two planning, recurring bills and exact ledger splits", async ({
  page,
}) => {
  test.setTimeout(120_000);
  const origin = new URL(String(test.info().project.use.baseURL));
  expect(origin.port).toBe("18080");
  expect(["127.0.0.1", "localhost", "[::1]"]).toContain(origin.hostname);
  const failures: string[] = [];
  page.on("pageerror", (error) => failures.push(error.message));

  async function navigate(name: string) {
    await page.getByRole("button", { name, exact: true }).click();
    await expect(
      page.getByRole("heading", { name, exact: true }),
    ).toBeVisible();
  }
  function section(heading: string): Locator {
    return page
      .locator("section")
      .filter({
        has: page.getByRole("heading", { name: heading, exact: true }),
      })
      .last();
  }
  async function submit(
    form: Locator,
    button: string,
    path: string,
    method = "POST",
  ) {
    const response = page.waitForResponse(
      (response) =>
        new URL(response.url()).pathname === `/api${path}` &&
        response.request().method() === method,
    );
    await form.getByRole("button", { name: button, exact: true }).click();
    expect((await response).ok(), `${method} ${path}`).toBeTruthy();
  }
  async function get(path: string) {
    const response = await page.request.get(`/api${path}`);
    expect(response.ok(), `GET ${path}`).toBeTruthy();
    return response.json();
  }
  async function mutate(
    method: "POST" | "DELETE",
    path: string,
    data: unknown,
  ) {
    // APIRequestContext shares this page's authenticated cookies. Refresh CSRF
    // after login and before every mutation; never bypass auth or CSRF.
    const csrf = await get("/csrf");
    const response = await page.request.fetch(`/api${path}`, {
      method,
      headers: { [csrf.headerName]: csrf.token },
      data,
    });
    expect(response.ok(), `${method} ${path}`).toBeTruthy();
    return response;
  }

  await test.step("authenticate and seed only disposable manual accounts", async () => {
    await page.goto("/");
    await page.getByLabel("Username").fill("household");
    await page.getByLabel("Password", { exact: true }).fill(password);
    await page.getByRole("button", { name: "Open my dashboard" }).click();
    await expect(
      page.getByRole("heading", {
        name: "A little clarity for your everyday.",
      }),
    ).toBeVisible();
    expect(new URL(page.url()).origin).toBe(origin.origin);
    const cleared = await mutate("DELETE", "/data", {
      confirmation: "DELETE ALL FINANCIAL DATA",
    });
    expect(cleared.status()).toBe(204);
    for (const account of [
      { name: "Phase two checking", type: "CHECKING", balance: "1000" },
      { name: "Phase two credit card", type: "CREDIT_CARD", balance: "500" },
    ])
      await mutate("POST", "/accounts", {
        ...account,
        institution: "Synthetic phase two bank",
        currency: "USD",
        ownerLabel: "Browser test",
        included: true,
      });
  });

  const accounts: { id: string; name: string; balance: string }[] =
    await get("/accounts");
  const checking = accounts.find(
    (account) => account.name === "Phase two checking",
  )!;
  const card = accounts.find(
    (account) => account.name === "Phase two credit card",
  )!;
  expect(checking).toBeDefined();
  expect(card).toBeDefined();
  const categories: { id: string; name: string }[] = await get("/categories");
  const groceries = categories.find((category) => category.id === "groceries")!;
  const other = categories.find(
    (category) =>
      category.id !== "groceries" &&
      !/income|transfer/i.test(`${category.id} ${category.name}`),
  )!;
  expect(groceries).toBeDefined();
  expect(other).toBeDefined();
  const now = new Date();
  const period = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}`;
  const bookedOn = `${period}-${String(now.getDate()).padStart(2, "0")}`;
  const periodStart = `${period}-01`;
  const periodEnd = `${period}-${new Date(now.getFullYear(), now.getMonth() + 1, 0).getDate()}`;
  await mutate("POST", "/transactions", {
    accountId: checking.id,
    externalId: "phase-two-mixed-purchase",
    date: bookedOn,
    description: "Phase two mixed purchase",
    amount: "-20.00",
    kind: "EXPENSE",
    category: groceries.id,
  });
  await page.reload();

  await test.step("save a budget and show real ledger spending", async () => {
    await navigate("Budgets");
    await page.getByLabel("Period", { exact: true }).fill(period);
    const form = section("Plan a category");
    await form
      .getByRole("combobox", { name: /^Category/ })
      .selectOption(groceries.id);
    await form.getByLabel("Currency", { exact: true }).selectOption("USD");
    await form.getByLabel("Planned amount", { exact: true }).fill("100.00");
    await submit(form, "Save budget", "/planning/budgets");
    const row = page
      .getByRole("table", { name: "Category budgets", exact: true })
      .getByRole("row")
      .filter({
        has: page.getByRole("rowheader", { name: groceries.name, exact: true }),
      });
    await expect(
      row.getByRole("cell", { name: "$100.00", exact: true }),
    ).toHaveCount(2); // planned and available
    await expect(
      row.getByRole("cell", { name: "$20.00", exact: true }),
    ).toBeVisible();
    await expect(
      row.getByRole("cell", { name: "$80.00", exact: true }),
    ).toBeVisible();
    await mutate("POST", "/planning/budgets", {
      category: groceries.id,
      currency: "USD",
      frequency: "MONTHLY",
      period,
      amount: "120.00",
      rollover: false,
    });
    await page.getByRole("button", { name: "Refresh view" }).click();
    await expect(
      row.getByRole("cell", { name: "$120.00", exact: true }),
    ).toHaveCount(2);
    await expect(
      row.getByRole("cell", { name: "$100.00", exact: true }),
    ).toBeVisible();
  });

  await test.step("create a goal and allocate existing funds", async () => {
    await navigate("Savings goals");
    const form = section("Create a savings goal");
    await form.getByLabel("Goal name").fill("Phase two emergency fund");
    await form.getByLabel("Target amount").fill("500.00");
    await form.getByLabel("Currency", { exact: true }).selectOption("USD");
    await form
      .getByLabel("Target date")
      .fill(`${new Date().getFullYear() + 1}-12-31`);
    await submit(form, "Create goal", "/planning/goals");
    const goal = section("Phase two emergency fund");
    const allocation = section("Set allocation for Phase two emergency fund");
    await allocation.getByLabel("Funding account").selectOption(checking.id);
    await allocation
      .getByLabel("Total allocation (USD)", { exact: true })
      .fill("200.00");
    const goals = await get("/planning/goals");
    const goalId = goals.find(
      (item: { name: string }) => item.name === "Phase two emergency fund",
    ).id;
    await submit(
      allocation,
      "Set allocation",
      `/planning/goals/${goalId}/allocations`,
    );
    await expect(goal.getByText("40.0% funded", { exact: true })).toBeVisible();
    await expect(goal.getByText("$200.00", { exact: true })).toBeVisible();
    const unchanged = await get("/accounts");
    expect(
      unchanged.find((item: { id: string }) => item.id === checking.id).balance,
    ).toMatch(/^1000(?:\.0+)?$/);
  });

  await test.step("save debt terms and calculate a one-month payoff", async () => {
    await navigate("Debt");
    const debt = section("Phase two credit card");
    await expect(debt.getByText("$500.00", { exact: true })).toBeVisible();
    await debt.getByLabel("APR (%)", { exact: true }).fill("12");
    await debt.getByLabel("Minimum payment (USD)", { exact: true }).fill("50");
    await debt.getByLabel("Due day of month").fill("15");
    await debt.getByLabel("Credit limit (USD)").fill("1000");
    await submit(
      debt,
      "Save debt details",
      `/planning/debts/${card.id}`,
      "PUT",
    );
    await expect(
      debt.getByText("Utilization: 50.0%", { exact: true }),
    ).toBeVisible();
    const plan = section("Explore a payoff plan");
    await plan.getByLabel("Strategy").selectOption("AVALANCHE");
    await plan.getByLabel("Extra monthly payment").fill("455");
    await plan.getByLabel("Currency", { exact: true }).selectOption("USD");
    await submit(plan, "Calculate payoff", "/planning/debts/project");
    const result = section("Payoff projection · USD");
    await expect(result.locator("dd").nth(1)).toHaveText("1");
    await expect(result.locator("dd").nth(2)).toHaveText("$5.00");
    await expect(result.locator("dd").nth(3)).toHaveText("$505.00");
    await expect(result.locator("dd").nth(4)).toHaveText("Yes");
  });

  await test.step("create a monthly bill and inspect its dated calendar", async () => {
    await navigate("Bills");
    await page.getByLabel("From", { exact: true }).fill(periodStart);
    await page.getByLabel("Through", { exact: true }).fill(periodEnd);
    const form = section("Add a bill or subscription");
    await form
      .getByLabel("Merchant", { exact: true })
      .fill("Phase two internet");
    await form.getByLabel("Account", { exact: true }).selectOption(checking.id);
    await form.getByLabel("Amount", { exact: true }).fill("25.00");
    await form.getByLabel("Currency", { exact: true }).selectOption("USD");
    await form.getByLabel("Frequency", { exact: true }).selectOption("MONTHLY");
    await form.getByLabel("Next date", { exact: true }).fill(bookedOn);
    await form.getByLabel("Subscription", { exact: true }).check();
    await submit(form, "Add recurring charge", "/recurring");
    const bill = section("Phase two internet");
    await expect(bill.locator(".bill-amount")).toContainText("$25.00");
    await bill.getByText("Details and all 0 payments").click();
    await expect(bill.getByText(/Annual equivalent \$300\.00/)).toBeVisible();
    const calendar = section("Bill calendar · selected dates")
      .getByRole("row")
      .filter({ hasText: "Phase two internet" });
    await expect(calendar).toContainText(bookedOn);
    await expect(calendar).toContainText("$25.00");
    await expect(calendar).toHaveCount(1);
  });

  await test.step("split a purchase exactly and persist edits across reload", async () => {
    await page
      .getByRole("button", { name: "Transactions", exact: true })
      .click();
    await page
      .getByRole("button", {
        name: "Edit Phase two mixed purchase",
        exact: true,
      })
      .click();
    const editor = page.getByRole("dialog", {
      name: "Edit transaction",
      exact: true,
    });
    await expect(editor.getByLabel("Notes", { exact: true })).toBeEnabled();
    await editor
      .getByLabel("Notes", { exact: true })
      .fill("Groceries and household items");
    await editor.getByLabel("Tags (comma-separated)").fill("phase-two, shared");
    await editor
      .getByRole("button", { name: "Add component", exact: true })
      .click();
    await editor
      .getByRole("button", { name: "Add component", exact: true })
      .click();
    const first = editor.getByRole("group", {
      name: "Component 1",
      exact: true,
    });
    const second = editor.getByRole("group", {
      name: "Component 2",
      exact: true,
    });
    await first.getByLabel("Amount (USD)").fill("-12.34");
    await first
      .getByRole("combobox", { name: /^Category/ })
      .selectOption(groceries.id);
    await second.getByLabel("Amount (USD)").fill("-7.65");
    await second
      .getByRole("combobox", { name: /^Category/ })
      .selectOption(other.id);
    await expect(
      editor.getByRole("button", { name: "Save changes", exact: true }),
    ).toBeDisabled();
    await second.getByLabel("Amount (USD)").fill("-7.66");
    await expect(editor.getByRole("status")).toContainText("Components match.");
    const transactions = await get(
      "/transactions?search=Phase%20two%20mixed%20purchase",
    );
    await submit(
      editor,
      "Save changes",
      `/ledger/transactions/${transactions[0].id}`,
      "PUT",
    );
    await expect(editor).not.toBeVisible();
    await page.reload();
    await page
      .getByRole("button", { name: "Transactions", exact: true })
      .click();
    await page
      .getByRole("button", {
        name: "Edit Phase two mixed purchase",
        exact: true,
      })
      .click();
    await expect(editor.getByLabel("Notes", { exact: true })).toHaveValue(
      "Groceries and household items",
    );
    await expect(editor.getByLabel("Tags (comma-separated)")).toHaveValue(
      "phase-two, shared",
    );
    // Split components have stable identity, but their display order is not accounting data.
    const components = editor.getByRole("group", { name: /^Component [12]$/ });
    await expect(components).toHaveCount(2);
    for (let index = 0; index < 2; index++) {
      const component = components.nth(index);
      const value = await component.getByLabel("Amount (USD)").inputValue();
      expect(value).toMatch(/^(?:-12\.34|-7\.66)(?:0+)?$/);
      await expect(
        component.getByRole("combobox", { name: "Category", exact: true }),
      ).toHaveValue(value.startsWith("-12.34") ? groceries.id : other.id);
    }
    await editor
      .getByRole("button", { name: "Close transaction editor", exact: true })
      .click();
    await navigate("Budgets");
    await page.getByLabel("Period", { exact: true }).fill(period);
    const row = page
      .getByRole("table", { name: "Category budgets", exact: true })
      .getByRole("row")
      .filter({
        has: page.getByRole("rowheader", { name: groceries.name, exact: true }),
      });
    await expect(
      row.getByRole("cell", { name: "$12.34", exact: true }),
    ).toBeVisible();
    await expect(
      row.getByRole("cell", { name: "$107.66", exact: true }),
    ).toBeVisible();
  });

  await test.step("show original-currency insight totals and import tools", async () => {
    await navigate("Insights");
    await page.getByLabel("From", { exact: true }).fill(periodStart);
    await page.getByLabel("Through", { exact: true }).fill(periodEnd);
    const categoryRows = section("Spending by category").getByRole("row");
    await expect(
      categoryRows.filter({ hasText: groceries.name }),
    ).toContainText("$12.34");
    await expect(categoryRows.filter({ hasText: other.name })).toContainText(
      "$7.66",
    );
    await expect(
      section("Monthly income and spending")
        .getByRole("row")
        .filter({ hasText: period })
        .filter({ hasText: "USD" }),
    ).toContainText("$20.00");
    await page
      .getByRole("button", { name: "Data & reports", exact: true })
      .click();
    await expect(
      page.getByRole("region", { name: "CSV balance import" }),
    ).toBeVisible();
  });
  await navigate("Budgets");
  await page.getByLabel("Period", { exact: true }).fill(period);
  await expect(
    page
      .getByRole("table", { name: "Category budgets", exact: true })
      .getByRole("cell", { name: "$107.66", exact: true }),
  ).toBeVisible();
  await page.screenshot({
    path: "test-results/phase-two-desktop.png",
    fullPage: true,
  });
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(
    page.getByRole("heading", { name: "Budgets", exact: true }),
  ).toBeVisible();
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  ).toBe(true);
  await page.screenshot({
    path: "test-results/phase-two-mobile.png",
    fullPage: true,
  });
  expect(failures).toEqual([]);
});
