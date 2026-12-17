import { useEffect, useState } from "react";
import {
  ResponsiveContainer,
  AreaChart,
  Area,
  CartesianGrid,
  XAxis,
  YAxis,
  Tooltip,
} from "recharts";
import { api } from "./api";
import { coordinate, money } from "./money";
type Row = Record<string, unknown>;
export function GroceryCharts({
  history,
  month,
}: {
  history: Row[];
  month: string;
}) {
  const [budgets, setBudgets] = useState<Row[]>([]),
    [error, setError] = useState("");
  const currencies = [...new Set(history.map((row) => String(row.currency)))];
  useEffect(() => {
    let active = true;
    api<{ rows: Row[] }>(
      "/planning/budgets?period=" + encodeURIComponent(month),
    )
      .then((b) => {
        if (active)
          setBudgets(b.rows.filter((r) => r.category === "groceries"));
      })
      .catch((e) => {
        if (active) setError((e as Error).message);
      });
    return () => {
      active = false;
    };
  }, [month]);
  return (
    <section className="card finance-section">
      <h2>Grocery spending history</h2>
      <p className="tiny">
        Card-posted amounts keep their recorded currency. Refunds and linked
        reimbursements offset expenses; transfers and pending records are
        excluded.
      </p>
      {error && <p className="error">{error}</p>}
      <div className={currencies.length > 1 ? "finance-grid" : undefined}>
        {currencies.map((currency) => {
          const rows = history
            .filter((r) => r.currency === currency)
            .map((r) => ({ ...r, plot: coordinate(String(r.amount)) }));
          const budget = budgets.find((b) => b.currency === currency);
          return (
            <div key={currency}>
              <h3>{currency} grocery basket</h3>
              {budget ? (
                <p className="tiny">
                  This month: {money(String(budget.spent), currency)} of{" "}
                  {money(String(budget.available), currency)} available ·{" "}
                  {money(String(budget.remaining), currency)} remaining.
                </p>
              ) : (
                <p className="tiny">
                  No grocery budget set for {month} in {currency}.
                </p>
              )}
              <div style={{ height: 200, minWidth: 0 }}>
                <ResponsiveContainer width="100%" height="100%">
                  <AreaChart data={rows}>
                    <CartesianGrid
                      vertical={false}
                      stroke="var(--chart-grid)"
                    />
                    <XAxis dataKey="month" tick={{ fontSize: 10 }} />
                    <YAxis width={45} tick={{ fontSize: 10 }} />
                    <Tooltip
                      formatter={(_, __, item) =>
                        money(String(item.payload.amount), currency)
                      }
                    />
                    <Area
                      type="monotone"
                      dataKey="plot"
                      name="Groceries"
                      stroke="var(--green)"
                      fill="var(--chart-fill)"
                      isAnimationActive={false}
                    />
                  </AreaChart>
                </ResponsiveContainer>
              </div>
            </div>
          );
        })}
      </div>
    </section>
  );
}
