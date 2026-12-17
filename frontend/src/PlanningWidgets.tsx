import { useEffect, useState } from "react";
import Decimal from "decimal.js";
import { api } from "./api";
import { money } from "./money";
import { Button } from "./components/ui/button";

type Budget = {
  id: string;
  categoryName: string;
  currency: string;
  planned: string;
  available: string;
  spent: string;
  remaining: string;
};
type Goal = {
  id: string;
  name: string;
  target: string;
  allocated: string;
  currency: string;
  fundingShortfall: boolean;
};
type Bill = {
  id: string;
  merchant: string;
  date: string;
  amount: string;
  currency: string;
};
export function PlanningWidgets({
  date,
  revision,
  navigate,
  widget,
  className,
}: {
  date: string;
  revision: number;
  widget: "budgets" | "goals" | "bills";
  className?: string;
  navigate: (view: "Budgets" | "Savings goals" | "Bills") => void;
}) {
  const [budgets, setBudgets] = useState<Budget[]>([]),
    [goals, setGoals] = useState<Goal[]>([]),
    [bills, setBills] = useState<Bill[]>([]),
    [error, setError] = useState("");
  useEffect(() => {
    let current = true;
    const end = new Date(date + "T12:00:00Z");
    end.setUTCDate(end.getUTCDate() + 30);
    Promise.all([
      widget === "budgets"
        ? api<{ rows: Budget[] }>(
            "/planning/budgets?period=" + date.slice(0, 7),
            { background: true },
          )
        : Promise.resolve({ rows: [] }),
      widget === "goals"
        ? api<Goal[]>("/planning/goals", { background: true })
        : Promise.resolve([]),
      widget === "bills"
        ? api<Bill[]>(
            "/recurring/calendar?from=" +
              date +
              "&to=" +
              end.toISOString().slice(0, 10),
            { background: true },
          )
        : Promise.resolve([]),
    ])
      .then(([b, g, r]) => {
        if (current) {
          setBudgets(b.rows);
          setGoals(g);
          setBills(r);
          setError("");
        }
      })
      .catch((e) => {
        if (current) setError((e as Error).message);
      });
    return () => {
      current = false;
    };
  }, [date, revision, widget]);
  if (error)
    return (
      <p className="banner error" role="alert">
        Planning summary: {error}
      </p>
    );
  const percent = (value: string, total: string) =>
    new Decimal(total).isPositive()
      ? Decimal.min(
          100,
          Decimal.max(0, new Decimal(value).div(total).mul(100)),
        ).toFixed(2)
      : "0";
  return (
    <>
      {widget === "budgets" && (
        <section className={className ?? "card"}>
          <div className="section-top">
            <h2>Budget check-in</h2>
            <span className="subtle">{date.slice(0, 7)}</span>
          </div>
          {budgets.slice(0, 4).map((b) => (
            <div className="planning-mini" key={b.id}>
              <strong>
                {b.categoryName} · {b.currency}
              </strong>
              <span>
                {money(b.spent, b.currency)} / {money(b.available, b.currency)}
              </span>
              <div className="planning-meter">
                <i style={{ width: percent(b.spent, b.available) + "%" }} />
              </div>
              <small>{money(b.remaining, b.currency)} remaining</small>
            </div>
          ))}
          {!budgets.length && (
            <p className="tiny">
              Give this month a plan with category budgets.
            </p>
          )}
          <Button variant="ghost" onClick={() => navigate("Budgets")}>
            Explore budgets →
          </Button>
        </section>
      )}
      {widget === "goals" && (
        <section className={className ?? "card"}>
          <div className="section-top">
            <h2>What you’re saving for</h2>
          </div>
          {goals.slice(0, 3).map((g) => (
            <div className="planning-mini" key={g.id}>
              <strong>{g.name}</strong>
              <span>
                {money(g.allocated, g.currency)} / {money(g.target, g.currency)}
              </span>
              <div className="planning-meter">
                <i style={{ width: percent(g.allocated, g.target) + "%" }} />
              </div>
              {g.fundingShortfall && (
                <small className="error">Allocated funds need review.</small>
              )}
            </div>
          ))}
          {!goals.length && (
            <p className="tiny">
              Set a target and reserve existing cash toward it.
            </p>
          )}
          <Button variant="ghost" onClick={() => navigate("Savings goals")}>
            View savings goals →
          </Button>
        </section>
      )}
      {widget === "bills" && (
        <section className={className ?? "card"}>
          <div className="section-top">
            <h2>Coming up next</h2>
            <span className="subtle">30 days</span>
          </div>
          {bills.slice(0, 5).map((b) => (
            <div className="planning-mini" key={b.id + b.date}>
              <strong>{b.merchant}</strong>
              <span>
                {b.date} · {money(b.amount, b.currency)}
              </span>
            </div>
          ))}
          {!bills.length && (
            <p className="tiny">
              Confirmed recurring bills appear here as their due dates approach.
            </p>
          )}
          <Button variant="ghost" onClick={() => navigate("Bills")}>
            Open bill calendar →
          </Button>
        </section>
      )}
    </>
  );
}
