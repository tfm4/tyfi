import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";
const password = readFileSync(
  process.env.E2E_PASSWORD_FILE ??
    new URL("../../secrets/household_password", import.meta.url),
  "utf8",
).trim();

test("debt meaning, complete uncategorized queue, compact bills and retained dismissals", async ({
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
    expect(r.ok(), path + " " + (await r.text())).toBeTruthy();
    return r;
  }
  const prefs = await get("/workspace");
  try {
    await change("DELETE", "/data", {
      confirmation: "DELETE ALL FINANCIAL DATA",
    });
    await change("PUT", "/workspace", {
      ...prefs,
      configured: true,
      features: ["debt", "bills"],
      widgets: ["netWorth", "recent", "bills"],
    });
    await change("POST", "/accounts", {
      name: "Beta checking",
      institution: "Disposable bank",
      type: "CHECKING",
      currency: "USD",
      balance: "1000",
      included: true,
    });
    await change("POST", "/accounts", {
      name: "Beta card",
      institution: "Disposable bank",
      type: "CREDIT_CARD",
      currency: "USD",
      balance: "125.25",
      included: true,
    });
    const accounts = await get("/accounts"),
      checking = accounts.find(
        (a: { name: string }) => a.name === "Beta checking",
      );
    const now = new Date();
    now.setUTCDate(15);
    for (let i = 0; i < 5; i++) {
      const d = new Date(now);
      d.setUTCMonth(d.getUTCMonth() - i);
      await change("POST", "/transactions", {
        accountId: checking.id,
        externalId: `beta-month-${i}`,
        description: "Beta Streaming",
        date: d.toISOString().slice(0, 10),
        amount: "-12.50",
        kind: "EXPENSE",
        category: "uncategorized",
      });
    }
    await change("POST", "/recurring/detect", {});
    await page.reload();
    await page.getByRole("button", { name: "Accounts", exact: true }).click();
    const card = page.locator(".account-card").filter({
      has: page.getByRole("heading", {
        name: "Beta card",
        institution: "Disposable bank",
        exact: true,
      }),
    });
    await expect(card.getByText("Amount owed", { exact: true })).toBeVisible();
    await expect(card.getByText("$125.25", { exact: true })).toBeVisible();
    await expect(card).toHaveClass(/liability-owed/);
    await page.getByRole("button", { name: "Debt", exact: true }).click();
    await expect(
      page.getByText("Amount owed · USD", { exact: true }),
    ).toBeVisible();
    await page
      .getByRole("button", { name: "Transactions", exact: true })
      .click();
    await page
      .getByRole("button", { name: "Uncategorized (5)", exact: true })
      .click();
    await expect(page.getByLabel("Filter category")).toHaveValue(
      "uncategorized",
    );
    await expect(
      page.locator("tbody tr").filter({ hasText: "Beta Streaming" }),
    ).toHaveCount(5);
    const row = page
      .locator("tbody tr")
      .filter({ hasText: "Beta Streaming" })
      .first();
    await row.getByRole("combobox").selectOption("entertainment");
    const correction = page.getByRole("dialog", { name: "Correct category" });
    await correction
      .getByRole("button", { name: "Save category", exact: true })
      .click();
    await expect(
      page.getByRole("button", { name: "Uncategorized (4)", exact: true }),
    ).toBeVisible();
    await expect(
      page.locator("tbody tr").filter({ hasText: "Beta Streaming" }),
    ).toHaveCount(4);
    await page.getByRole("button", { name: "Bills", exact: true }).click();
    const bill = page.locator(".bill-card").filter({
      has: page.getByRole("heading", { name: "beta streaming", exact: true }),
    });
    await expect(bill).toBeVisible();
    await expect(bill.getByRole("listitem")).toHaveCount(3);
    await expect(
      bill.getByText("Annual equivalent", { exact: false }),
    ).not.toBeVisible();
    await bill.getByText("Details and all 5 payments").click();
    await expect(bill.getByRole("row")).toHaveCount(6);
    await bill.getByRole("button", { name: "Dismiss suggestion" }).click();
    await expect(bill).toHaveCount(0);
    await page
      .getByRole("button", { name: "Detect recurring charges" })
      .click();
    await expect(bill).toHaveCount(0);
    await page
      .getByLabel("Show ended, dismissed and old suggestions", { exact: false })
      .check();
    await expect(bill.getByText("DISMISSED", { exact: true })).toBeVisible();
    await change("POST", "/recurring", {
      merchant: "Beta internet",
      accountId: checking.id,
      amount: "25",
      currency: "USD",
      frequency: "MONTHLY",
      nextDate: now.toISOString().slice(0, 10),
      isSubscription: false,
    });
    await page.reload();
    const manual = page.locator(".bill-card").filter({
      has: page.getByRole("heading", { name: "Beta internet", exact: true }),
    });
    await page.getByRole("button", { name: "Bills", exact: true }).click();
    await manual.getByRole("button", { name: "Mark ended" }).click();
    await expect(manual).toHaveCount(0);
    await page
      .getByLabel("Show ended, dismissed and old suggestions", { exact: false })
      .check();
    await expect(manual.getByText("ENDED", { exact: true })).toBeVisible();
    expect((await get("/transactions")).length).toBe(5);
    expect(
      (await get("/accounts")).find(
        (a: { name: string }) => a.name === "Beta card",
      ).balance,
    ).toBe("125.25000000");
  } finally {
    const latest = await get("/workspace");
    await change("PUT", "/workspace", { ...prefs, revision: latest.revision });
  }
});

test("friend setup guidance and explicit revocation confirmation", async ({
  page,
}) => {
  expect(new URL(String(test.info().project.use.baseURL)).port).toBe("18080");
  const connectionId = "00000000-0000-0000-0000-000000000099";
  expect(
    (
      await page.request.post(
        `/api/plaid/connections/${connectionId}/disconnect`,
        { data: { confirmation: "DISCONNECT" } },
      )
    ).status(),
  ).toBe(403);
  await page.goto("/");
  await page.getByLabel("Username").fill("household");
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Open my dashboard" }).click();
  await page.getByRole("button", { name: "Connections", exact: true }).click();
  await expect(
    page.getByText("On Mac, choose Tyfi", { exact: false }),
  ).toBeVisible();
  let disconnected = false,
    revocations = 0;
  await page.route("**/api/connections", (route) =>
    route.fulfill({
      json: [
        {
          id: connectionId,
          provider: "plaid",
          label: "Disposable linked bank",
          status: disconnected ? "DISCONNECTED" : "CONNECTED",
          cadence_hours: 12,
          last_success_at: "2026-11-21T00:00:00Z",
          next_run_at: "2099-01-01T00:00:00Z",
          manual_after: "2000-01-01T00:00:00Z",
          last_error: null,
        },
      ],
    }),
  );
  await page.route(
    `**/api/plaid/connections/${connectionId}/disconnect`,
    (route) => {
      revocations++;
      expect(route.request().postDataJSON()).toEqual({
        confirmation: "DISCONNECT",
      });
      expect(route.request().headers()["x-csrf-token"]).toBeTruthy();
      disconnected = true;
      return route.fulfill({
        json: {
          phase: "DISCONNECTED",
          lastSuccessAt: null,
          retryAt: null,
          message: null,
        },
      });
    },
  );
  await page.reload();
  await page.getByRole("button", { name: "Connections", exact: true }).click();
  await page
    .getByRole("button", {
      name: "Disconnect Disposable linked bank",
      exact: true,
    })
    .click();
  const dialog = page.getByRole("alertdialog", {
    name: "Confirm bank disconnection",
  });
  await expect(dialog).toContainText(
    "Stored transactions, balances and net-worth inclusion stay unchanged",
  );
  await dialog.getByRole("button", { name: "Keep connection" }).click();
  expect(revocations).toBe(0);
  await page
    .getByRole("button", {
      name: "Disconnect Disposable linked bank",
      exact: true,
    })
    .click();
  await dialog
    .getByRole("button", { name: "Confirm disconnect", exact: true })
    .click();
  await expect(
    page.getByText("Provider access revoked; your saved history is retained.", {
      exact: false,
    }),
  ).toBeVisible();
  expect(revocations).toBe(1);
  await expect(
    page.getByRole("button", { name: "Sync now", exact: true }),
  ).toBeDisabled();
  await page.getByText("Verify your imported data", { exact: true }).click();
  await expect(
    page.getByText("Compare a completed statement period", { exact: false }),
  ).toBeVisible();
});
