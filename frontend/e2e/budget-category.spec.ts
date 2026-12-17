import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";

const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();

test("USD budget history, budget edits and category corrections with optional merchant rules", async ({
  page,
}) => {
  test.setTimeout(120000);
  expect(new URL(String(test.info().project.use.baseURL)).port).toBe("18080");
  await page.goto("/");
  await page.getByLabel("Username").fill("household");
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Open my dashboard" }).click();
  await expect(
    page.getByRole("button", { name: "Accounts", exact: true }),
  ).toBeVisible();
  async function get(path: string) {
    const response = await page.request.get("/api" + path);
    expect(response.ok()).toBeTruthy();
    return response.json();
  }
  async function change(method: string, path: string, data: unknown) {
    const csrf = await get("/csrf");
    const response = await page.request.fetch("/api" + path, {
      method,
      data,
      headers: { [csrf.headerName]: csrf.token },
    });
    expect(response.ok(), path).toBeTruthy();
    return response;
  }
  await change("DELETE", "/data", {
    confirmation: "DELETE ALL FINANCIAL DATA",
  });
  const preferences = await get("/workspace");
  try {
    await change("PUT", "/workspace", {
      ...preferences,
      configured: true,
      features: ["budgets"],
      widgets: ["netWorth", "recent", "budgets"],
    });
    await change("POST", "/accounts", {
      name: "Category test checking",
      institution: "Disposable bank",
      type: "CHECKING",
      currency: "USD",
      ownerLabel: "Test only",
      balance: "1000",
      included: true,
    });
    const account = (await get("/accounts"))[0];
    async function transaction(
      id: string,
      description: string,
      category: string,
      date: string,
      amount = "-10",
    ) {
      await change("POST", "/transactions", {
        accountId: account.id,
        externalId: id,
        description,
        category,
        date,
        amount,
        kind: "EXPENSE",
      });
    }
    await transaction(
      "budget-category-june",
      "June grocery expense",
      "groceries",
      "2026-06-15",
      "-130",
    );
    await change("POST", "/planning/budgets", {
      category: "groceries",
      currency: "USD",
      frequency: "MONTHLY",
      period: "2026-06",
      amount: "100",
      rollover: true,
    });
    await change("POST", "/planning/budgets", {
      category: "groceries",
      currency: "USD",
      frequency: "MONTHLY",
      period: "2026-07",
      amount: "100",
      rollover: false,
    });
    const original = (await get("/planning/budgets?period=2026-07")).rows[0];
    await page.reload();
    await page.getByRole("button", { name: "Budgets", exact: true }).click();
    await page.getByLabel("Period", { exact: true }).fill("2026-07");
    const budgetTable = page.getByRole("table", {
      name: "Category budgets",
      exact: true,
    });
    const row = budgetTable.getByRole("row").filter({ hasText: "Groceries" });
    await expect(row).toContainText("Off");
    const buttons = row.getByRole("button");
    await expect(buttons.nth(0)).toHaveText("Delete");
    await expect(buttons.nth(1)).toHaveText("Edit");
    await row.getByRole("button", { name: "Edit Groceries budget" }).click();
    const edit = page.locator("#budget-form");
    await expect(edit.getByLabel("Planned amount")).toHaveValue("100");
    await edit.getByLabel("Carry remaining funds forward").check();
    await edit.getByLabel("Planned amount").fill("$1,234.56");
    await edit.getByRole("button", { name: "Save budget changes" }).click();
    await expect(row).toContainText("On");
    await expect(row).toContainText("$1,234.56");
    const updated = (await get("/planning/budgets?period=2026-07")).rows[0];
    expect(updated.id).toBe(original.id);
    expect(updated.rollover).toBe("-30");
    expect(updated.available).toBe("1204.56");
    const history = page.getByRole("region", {
      name: "Budget history · USD",
      exact: true,
    });
    await expect(history).toContainText("July 2026");
    await expect(history).not.toContainText("2026-07");
    await expect(history).not.toContainText("EUR");
    await expect(history.getByRole("row")).toHaveCount(7);
    const recentDate = new Date().toISOString().slice(0, 10);
    await transaction(
      "category-correction-first",
      "Reliable Market",
      "shopping",
      recentDate,
    );
    await transaction(
      "category-correction-existing",
      "Reliable Market earlier",
      "shopping",
      recentDate,
    );
    await page.reload();
    const recent = page.locator('[data-widget="recent"]');
    await recent
      .getByRole("combobox", {
        name: "Category for Reliable Market",
        exact: true,
      })
      .selectOption("groceries");
    const dialog = page.getByRole("dialog", { name: "Correct category" });
    await expect(
      dialog.getByRole("checkbox", { name: "Also save a merchant rule" }),
    ).not.toBeChecked();
    await dialog
      .getByRole("checkbox", { name: "Also save a merchant rule" })
      .check();
    await dialog.getByLabel("Description contains").fill("Reliable Market");
    await dialog
      .getByRole("button", { name: "Save category and rule" })
      .click();
    await expect(dialog).toHaveCount(0);
    expect(
      (await get("/rules")).filter(
        (rule: { contains_text: string }) =>
          rule.contains_text === "Reliable Market",
      ),
    ).toHaveLength(1);
    let entries = await get("/transactions?search=Reliable%20Market");
    expect(
      entries.find(
        (entry: { description: string }) =>
          entry.description === "Reliable Market earlier",
      ).category_id,
    ).toBe("shopping");
    await transaction(
      "category-correction-future",
      "Reliable Market next purchase",
      "uncategorized",
      recentDate,
    );
    entries = await get("/transactions?search=Reliable%20Market");
    const future = entries.find(
      (entry: { description: string }) =>
        entry.description === "Reliable Market next purchase",
    );
    expect(future.category_id).toBe("groceries");
    await page
      .getByRole("button", { name: "Transactions", exact: true })
      .click();
    await page
      .getByRole("textbox", { name: /search/i })
      .fill("Reliable Market next purchase");
    await page
      .getByRole("combobox", {
        name: "Category for Reliable Market next purchase",
        exact: true,
      })
      .selectOption("pets");
    await expect(
      dialog.getByRole("checkbox", { name: "Also save a merchant rule" }),
    ).not.toBeChecked();
    await dialog
      .getByRole("button", { name: "Save category", exact: true })
      .click();
    await expect(dialog).toHaveCount(0);
    expect(
      (await get("/transactions?search=Reliable%20Market%20next"))[0]
        .category_id,
    ).toBe("pets");
    expect(await get("/accounts")).toEqual([account]);
  } finally {
    const current = await get("/workspace");
    await change("PUT", "/workspace", {
      ...preferences,
      revision: current.revision,
    });
  }
});
