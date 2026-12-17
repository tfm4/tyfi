import { useEffect, useId, useState, type ReactNode } from "react";
import {
  ResponsiveContainer,
  LineChart,
  Line,
  CartesianGrid,
  XAxis,
  YAxis,
  Tooltip,
} from "recharts";
import { api, type Account } from "./api";
import { money, coordinate } from "./money";
import { Button } from "./components/ui/button";
import "./advanced-pages.css";
type Row = Record<string, unknown>;
function Field({
  name,
  children,
}: {
  name: string;
  children: (id: string) => ReactNode;
}) {
  const id = useId();
  return (
    <div className="advanced-field">
      <label htmlFor={id}>{name}</label>
      {children(id)}
    </div>
  );
}
function Table({
  title,
  rows,
  columns,
  currency,
}: {
  title: string;
  rows: Row[];
  columns: [string, string][];
  currency: string;
}) {
  const numeric = new Set([
    "amount",
    "income",
    "outflow",
    "spending",
    "balance",
    "credit_balance",
    "surplus",
    "assets",
    "liabilities",
    "target",
    "allocated",
  ]);
  return (
    <section className="card">
      <h2>{title}</h2>
      {!rows.length ? (
        <p className="tiny">No records for this selection.</p>
      ) : (
        <div className="table-scroll">
          <table aria-label={title}>
            <thead>
              <tr>
                {columns.map(([key, label]) => (
                  <th key={key}>{label}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {rows.map((row, i) => (
                <tr key={i}>
                  {columns.map(([key]) => (
                    <td key={key}>
                      {row[key] === null || row[key] === undefined
                        ? "—"
                        : numeric.has(key)
                          ? money(String(row[key]), currency)
                          : String(row[key])}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
function Currency({ value, set }: { value: string; set: (v: string) => void }) {
  return (
    <Field name="Reporting currency">
      {(id) => (
        <select id={id} value={value} onChange={(e) => set(e.target.value)}>
          <option>USD</option>
        </select>
      )}
    </Field>
  );
}
function download(value: unknown, name: string) {
  const url = URL.createObjectURL(
    new Blob([JSON.stringify(value, null, 2)], { type: "application/json" }),
  );
  const link = document.createElement("a");
  link.href = url;
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
export function AdvancedPages({
  view,
  accounts,
  refresh,
}: {
  view: "Reports" | "Forecast" | "Anomalies";
  accounts: Account[];
  refresh: number;
}) {
  return view === "Reports" ? (
    <Reports accounts={accounts} refresh={refresh} />
  ) : view === "Forecast" ? (
    <Forecast accounts={accounts} refresh={refresh} />
  ) : (
    <Anomalies refresh={refresh} />
  );
}
function Reports({
  accounts,
  refresh,
}: {
  accounts: Account[];
  refresh: number;
}) {
  const [currency, setCurrency] = useState("USD"),
    [from, setFrom] = useState(
      new Date().toLocaleDateString("en-CA").slice(0, 7) + "-01",
    ),
    [to, setTo] = useState(new Date().toLocaleDateString("en-CA")),
    [account, setAccount] = useState(""),
    [report, setReport] = useState<Row | null>(null),
    [saved, setSaved] = useState<Row[]>([]),
    [name, setName] = useState(""),
    [error, setError] = useState(""),
    [busy, setBusy] = useState(false);
  const query = new URLSearchParams({
    from,
    to,
    currency,
    ...(account ? { account } : {}),
  }).toString();
  async function loadSaved() {
    setSaved(await api<Row[]>("/advanced/saved-reports"));
  }
  useEffect(() => {
    let active = true;
    setReport(null);
    setError("");
    api<Row>("/advanced/report?" + query)
      .then((r) => {
        if (active) setReport(r);
      })
      .catch((e) => {
        if (active) setError((e as Error).message);
      });
    return () => {
      active = false;
    };
  }, [query, refresh]);
  useEffect(() => {
    void loadSaved().catch((e) => setError((e as Error).message));
  }, [refresh]);
  async function save() {
    setBusy(true);
    setError("");
    try {
      await api("/advanced/saved-reports", {
        method: "POST",
        body: JSON.stringify({
          name,
          from,
          to,
          currency,
          accountId: account || null,
        }),
      });
      await loadSaved();
      setName("");
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  const rows = (key: string) => (report?.[key] ?? []) as Row[],
    totals = (report?.totals ?? {}) as Record<string, string | null>;
  return (
    <div className="advanced-pages">
      <section className="card">
        <h2>Financial reports</h2>

        <p>
          Choose dates and one native currency. Reports use posted ledger
          components, including splits and reimbursements, with transfers
          excluded.
        </p>
        <div className="advanced-fields">
          <Currency
            value={currency}
            set={(c) => {
              setCurrency(c);
              setAccount("");
            }}
          />
          <Field name="Report from">
            {(id) => (
              <input
                id={id}
                type="date"
                value={from}
                max={to}
                required
                onChange={(e) => setFrom(e.target.value)}
              />
            )}
          </Field>
          <Field name="Report through">
            {(id) => (
              <input
                id={id}
                type="date"
                value={to}
                min={from}
                required
                onChange={(e) => setTo(e.target.value)}
              />
            )}
          </Field>
          <Field name="Report account">
            {(id) => (
              <select
                id={id}
                value={account}
                onChange={(e) => setAccount(e.target.value)}
              >
                <option value="">All accounts in {currency}</option>
                {accounts
                  .filter((a) => a.currency === currency)
                  .map((a) => (
                    <option key={a.id} value={a.id}>
                      {a.name}
                      {a.archived ? " (archived)" : ""}
                    </option>
                  ))}
              </select>
            )}
          </Field>
        </div>
        <div className="advanced-actions">
          <Button
            disabled={!report}
            onClick={() => download(report, "tyfi-report.json")}
          >
            Export report JSON
          </Button>
          <a
            className="button button-outline"
            href={"/api/advanced/report.csv?" + query}
            download
          >
            Export report CSV
          </a>
        </div>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void save();
          }}
        >
          <Field name="Saved report name">
            {(id) => (
              <input
                id={id}
                required
                maxLength={160}
                value={name}
                onChange={(e) => setName(e.target.value)}
              />
            )}
          </Field>
          <Button disabled={busy}>Save report filters</Button>
        </form>
        {saved.length > 0 && (
          <div className="saved-reports">
            <h3>Saved reports</h3>
            {saved.map((r) => (
              <div key={String(r.id)}>
                <button
                  type="button"
                  className="text-link"
                  onClick={() => {
                    setCurrency(String(r.currency));
                    setAccount(r.account_id ? String(r.account_id) : "");
                    setFrom(String(r.from_date));
                    setTo(String(r.to_date));
                  }}
                >
                  {String(r.name)}
                </button>
                <button
                  type="button"
                  aria-label={`Delete report ${r.name}`}
                  className="text-link"
                  onClick={() =>
                    void api(`/advanced/saved-reports/${r.id}`, {
                      method: "DELETE",
                    })
                      .then(loadSaved)
                      .catch((e) => setError((e as Error).message))
                  }
                >
                  Delete
                </button>
              </div>
            ))}
          </div>
        )}
      </section>
      {error && (
        <p className="banner error" role="alert">
          {error}
        </p>
      )}
      {report && (
        <>
          <section className="card">
            <h2>Period summary · {currency}</h2>
            <dl className="advanced-metrics">
              {(
                [
                  ["income", "Income"],
                  ["spending", "Spending"],
                  ["surplus", "Cash surplus"],
                ] as const
              ).map(([key, label]) => (
                <div key={key}>
                  <dt>{label}</dt>
                  <dd>{money(String(totals[key] ?? "0"), currency)}</dd>
                </div>
              ))}
              <div>
                <dt>Savings rate</dt>
                <dd>
                  {totals.savingsRate === null ? "—" : totals.savingsRate + "%"}
                </dd>
              </div>
            </dl>
            <p className="tiny">{String(report.policy)}</p>
          </section>
          <Table
            title="Monthly financial summary"
            rows={rows("monthly")}
            columns={[
              ["month", "Month"],
              ["income", "Income"],
              ["spending", "Spending"],
            ]}
            currency={currency}
          />
          <Table
            title="Category report"
            rows={rows("categories")}
            columns={[
              ["name", "Category"],
              ["spending", "Spending"],
            ]}
            currency={currency}
          />
          <Table
            title="Merchant report"
            rows={rows("merchants")}
            columns={[
              ["merchant", "Merchant"],
              ["spending", "Spending"],
            ]}
            currency={currency}
          />
          {Boolean(report.historyTruncated) && (
            <p className="banner error">
              Balance history exceeds 50,000 observations. Narrow the report
              range; full history remains in Data &amp; reports export.
            </p>
          )}
          <Table
            title="Account balance history"
            rows={rows("balanceHistory")}
            columns={[
              ["as_of", "Observed at"],
              ["name", "Account"],
              ["type", "Type"],
              ["amount", "Balance"],
              ["credit_balance", "Credit balance"],
              ["source", "Source"],
            ]}
            currency={currency}
          />
          <p className="tiny">
            Household net worth below is frozen USD reporting and is not
            filtered by the selected native account.
          </p>
          <Table
            title="Household net worth history (USD)"
            rows={rows("netWorthHistory")}
            columns={[
              ["snapshot_date", "Date"],
              ["assets", "Assets"],
              ["liabilities", "Liabilities"],
              ["complete", "Complete"],
            ]}
            currency="USD"
          />
          <Table
            title={`Current savings goals · ${report.currentSectionsAsOf}`}
            rows={rows("currentGoals")}
            columns={[
              ["name", "Goal"],
              ["target", "Target"],
              ["allocated", "Allocated"],
            ]}
            currency={currency}
          />
          <Table
            title={`Current subscriptions · ${report.currentSectionsAsOf}`}
            rows={rows("currentSubscriptions")}
            columns={[
              ["merchant", "Merchant"],
              ["amount", "Amount"],
              ["frequency", "Frequency"],
              ["next_date", "Next planned"],
              ["status", "Status"],
            ]}
            currency={currency}
          />
        </>
      )}
    </div>
  );
}
type Plan = {
  id: string;
  name: string;
  account_id: string;
  account: string;
  currency: string;
  amount: string;
  cadence: string;
  next_date: string;
  enabled: boolean;
};
type ForecastData = {
  currency: string;
  asOf: string;
  openingBalance: string;
  allocatedToGoals: string;
  excludedConfirmedBills: number;
  overdueSchedules: number;
  policy: string;
  accounts: Row[];
  events: Row[];
  projection: {
    days: { date: string; income: string; outflow: string; balance: string }[];
    closingBalance: string;
    lowestBalance: string;
    firstNegativeDate: string | null;
  };
};
function Forecast({
  accounts,
  refresh,
}: {
  accounts: Account[];
  refresh: number;
}) {
  const [currency, setCurrency] = useState("USD"),
    [days, setDays] = useState(90),
    [selected, setSelected] = useState<string[] | null>(null),
    [result, setResult] = useState<ForecastData | null>(null),
    [plans, setPlans] = useState<Plan[]>([]),
    [revision, setRevision] = useState(0),
    [error, setError] = useState(""),
    [busy, setBusy] = useState(false),
    [edit, setEdit] = useState<Plan | null>(null);
  const cash = accounts.filter(
    (a) =>
      !a.archived &&
      a.currency === currency &&
      ["CHECKING", "SAVINGS", "CASH"].includes(a.type),
  );
  const ids = selected ?? cash.map((a) => a.id);
  const query = new URLSearchParams({
    currency,
    days: String(days),
    ...(ids.length ? { accounts: ids.join(",") } : {}),
  }).toString();
  useEffect(() => {
    let active = true;
    setError("");
    setResult(null);
    if (!ids.length) return;
    api<ForecastData>("/advanced/forecast?" + query, { background: true })
      .then((r) => {
        if (active) setResult(r);
      })
      .catch((e) => {
        if (active) setError((e as Error).message);
      });
    return () => {
      active = false;
    };
  }, [query, revision, ids.length, refresh]);
  useEffect(() => {
    let active = true;
    api<Plan[]>("/advanced/plans")
      .then((r) => {
        if (active) setPlans(r);
      })
      .catch((e) => {
        if (active) setError((e as Error).message);
      });
    return () => {
      active = false;
    };
  }, [revision, refresh]);
  async function save(form: HTMLFormElement) {
    const d = new FormData(form);
    setBusy(true);
    setError("");
    try {
      await api(`/advanced/plans/${edit?.id ?? crypto.randomUUID()}`, {
        method: "PUT",
        body: JSON.stringify({
          accountId: d.get("account"),
          name: d.get("name"),
          amount: d.get("amount"),
          cadence: d.get("cadence"),
          nextDate: d.get("nextDate"),
          enabled: d.get("enabled") === "on",
        }),
      });
      setEdit(null);
      form.reset();
      setRevision((v) => v + 1);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <div className="advanced-pages">
      <section className="card">
        <h2>Cash-flow forecast</h2>
        <p>
          Explore scheduled cash movements from saved balances. Variable
          spending is not automatically predicted. Today’s scheduled payments
          are outside this future window.
        </p>
        <div className="advanced-fields">
          <Currency
            value={currency}
            set={(v) => {
              setCurrency(v);
              setSelected(null);
              setEdit(null);
            }}
          />
          <Field name="Forecast days">
            {(id) => (
              <input
                id={id}
                type="number"
                min={1}
                max={365}
                value={days}
                onChange={(e) => {
                  const value = Number(e.target.value);
                  if (value >= 1 && value <= 365) setDays(value);
                }}
              />
            )}
          </Field>
        </div>
        <fieldset>
          <legend>Cash accounts included</legend>
          {cash.map((a) => (
            <label className="advanced-check" key={a.id}>
              <input
                type="checkbox"
                checked={ids.includes(a.id)}
                onChange={(e) =>
                  setSelected(
                    e.target.checked
                      ? [...ids, a.id]
                      : ids.filter((id) => id !== a.id),
                  )
                }
              />
              <span>
                {a.name} · {money(a.balance, currency)} · observed{" "}
                {new Date(a.balance_as_of).toLocaleString()}
              </span>
            </label>
          ))}
          {!cash.length && (
            <p>
              Add a checking, savings or cash account in this currency first.
            </p>
          )}
        </fieldset>
      </section>
      {error && (
        <p className="banner error" role="alert">
          {error}
        </p>
      )}
      {!ids.length && (
        <p className="banner">
          Select at least one cash account to see an estimate.
        </p>
      )}
      {result && (
        <>
          <section className="card">
            <h2>Projected cash balances</h2>
            <dl className="advanced-metrics">
              {[
                ["Opening observation", result.openingBalance],
                ["Closing estimate", result.projection.closingBalance],
                ["Lowest estimate", result.projection.lowestBalance],
                ["Allocated to goals (included)", result.allocatedToGoals],
              ].map(([name, amount]) => (
                <div key={name}>
                  <dt>{name}</dt>
                  <dd>{money(amount, currency)}</dd>
                </div>
              ))}
            </dl>
            <p>
              First negative balance:{" "}
              {result.projection.firstNegativeDate ??
                "None within this scenario"}
            </p>
            <p className="tiny">{result.policy}</p>
            {result.excludedConfirmedBills > 0 && (
              <p className="banner">
                {result.excludedConfirmedBills} confirmed bills are excluded
                because they do not belong to the selected cash
                accounts/currency.
              </p>
            )}
            {result.overdueSchedules > 0 && (
              <p className="banner">
                {result.overdueSchedules} schedules have an overdue anchor. Past
                payments are not assumed unpaid; only future occurrences appear.
              </p>
            )}
            <div
              className="advanced-chart"
              role="img"
              aria-label="Estimated cash balance"
            >
              <ResponsiveContainer width="100%" height={260}>
                <LineChart
                  data={result.projection.days.map((d) => ({
                    ...d,
                    plot: coordinate(d.balance),
                  }))}
                >
                  <CartesianGrid
                    stroke="var(--chart-grid)"
                    strokeDasharray="3 3"
                  />
                  <XAxis dataKey="date" tick={{ fontSize: 10 }} />
                  <YAxis
                    width={100}
                    tick={{ fontSize: 10 }}
                    tickFormatter={(v) => money(String(v), currency)}
                  />
                  <Tooltip
                    formatter={(_, __, item) =>
                      money(String(item.payload.balance), currency)
                    }
                  />
                  <Line
                    dataKey="plot"
                    name="Estimated balance"
                    isAnimationActive={false}
                    stroke="var(--green)"
                    dot={false}
                  />
                </LineChart>
              </ResponsiveContainer>
            </div>
            <Button onClick={() => download(result, "tyfi-forecast.json")}>
              Export forecast assumptions and results
            </Button>
          </section>
          <Table
            title="Projected cash movements"
            rows={result.events}
            columns={[
              ["date", "Date"],
              ["name", "Description"],
              ["source", "Basis"],
              ["amount", "Signed amount"],
            ]}
            currency={currency}
          />
          <Table
            title="Daily cash estimate"
            rows={result.projection.days}
            columns={[
              ["date", "Date"],
              ["income", "Planned inflow"],
              ["outflow", "Planned outflow"],
              ["balance", "Estimate"],
            ]}
            currency={currency}
          />
        </>
      )}
      <section className="card">
        <h2>
          {edit ? "Edit cash-flow plan" : "Add an income or outflow plan"}
        </h2>
        <p>
          Plans are estimates, not transactions. Enter positive income or
          negative outflow. Avoid adding a manual outflow for a charge already
          scheduled under Bills.
        </p>
        <form
          key={edit?.id ?? "new"}
          onSubmit={(e) => {
            e.preventDefault();
            void save(e.currentTarget);
          }}
        >
          <fieldset disabled={busy || !cash.length}>
            <div className="advanced-fields">
              <Field name="Plan name">
                {(id) => (
                  <input
                    id={id}
                    name="name"
                    required
                    maxLength={160}
                    defaultValue={edit?.name ?? ""}
                  />
                )}
              </Field>
              <Field name="Plan cash account">
                {(id) => (
                  <select
                    id={id}
                    name="account"
                    defaultValue={edit?.account_id ?? cash[0]?.id}
                  >
                    {cash.map((a) => (
                      <option key={a.id} value={a.id}>
                        {a.name}
                      </option>
                    ))}
                  </select>
                )}
              </Field>
              <Field name={`Signed plan amount (${currency})`}>
                {(id) => (
                  <input
                    id={id}
                    name="amount"
                    required
                    inputMode="decimal"
                    defaultValue={edit?.amount ?? ""}
                  />
                )}
              </Field>
              <Field name="Plan frequency">
                {(id) => (
                  <select
                    id={id}
                    name="cadence"
                    defaultValue={edit?.cadence ?? "MONTHLY"}
                  >
                    {[
                      "ONCE",
                      "WEEKLY",
                      "BIWEEKLY",
                      "MONTHLY",
                      "QUARTERLY",
                      "ANNUAL",
                    ].map((c) => (
                      <option key={c}>{c}</option>
                    ))}
                  </select>
                )}
              </Field>
              <Field name="Next planned date">
                {(id) => (
                  <input
                    id={id}
                    type="date"
                    name="nextDate"
                    required
                    defaultValue={
                      edit?.next_date ?? new Date().toLocaleDateString("en-CA")
                    }
                  />
                )}
              </Field>
            </div>
            <label className="advanced-check">
              <input
                type="checkbox"
                name="enabled"
                defaultChecked={edit?.enabled ?? true}
              />
              Enabled in forecasts
            </label>
            <Button>Save cash-flow plan</Button>
            {edit && (
              <Button
                type="button"
                variant="ghost"
                onClick={() => setEdit(null)}
              >
                Cancel edit
              </Button>
            )}
          </fieldset>
        </form>
      </section>
      <section className="card">
        <h2>Saved cash-flow plans</h2>
        {plans
          .filter((p) => p.currency === currency)
          .map((p) => (
            <div className="advanced-plan" key={p.id}>
              <strong>{p.name}</strong>
              <span>
                {p.account} · {money(p.amount, currency)} · {p.cadence} ·{" "}
                {p.enabled ? "Enabled" : "Disabled"}
              </span>
              <div>
                <Button variant="ghost" onClick={() => setEdit(p)}>
                  Edit {p.name}
                </Button>
                <Button
                  variant="ghost"
                  onClick={() => {
                    if (
                      window.confirm(
                        "Delete this forecast plan? Actual transactions are unchanged.",
                      )
                    )
                      void api(`/advanced/plans/${p.id}`, { method: "DELETE" })
                        .then(() => setRevision((v) => v + 1))
                        .catch((e) => setError((e as Error).message));
                  }}
                >
                  Delete {p.name}
                </Button>
              </div>
            </div>
          ))}
        {!plans.length && (
          <p>No manual plans yet. Confirmed Bills are included separately.</p>
        )}
      </section>
    </div>
  );
}
function Anomalies({ refresh }: { refresh: number }) {
  const [currency, setCurrency] = useState("USD"),
    [includeReviewed, setIncludeReviewed] = useState(false),
    [data, setData] = useState<{
      alerts: Row[];
      policy: string;
      truncated: boolean;
    } | null>(null),
    [revision, setRevision] = useState(0),
    [error, setError] = useState("");
  useEffect(() => {
    let active = true;
    setData(null);
    setError("");
    api<NonNullable<typeof data>>(
      `/advanced/anomalies?currency=${currency}&includeReviewed=${includeReviewed}`,
    )
      .then((r) => {
        if (active) setData(r);
      })
      .catch((e) => {
        if (active) setError((e as Error).message);
      });
    return () => {
      active = false;
    };
  }, [currency, includeReviewed, revision, refresh]);
  return (
    <div className="advanced-pages">
      <section className="card">
        <h2>Spending review</h2>
        <p>
          Large purchases compared with your own merchant history. These are
          review suggestions, not fraud alerts or automatic corrections. At
          least three earlier observations are required.
        </p>
        <Currency value={currency} set={setCurrency} />
        <label className="advanced-check">
          <input
            type="checkbox"
            checked={includeReviewed}
            onChange={(e) => setIncludeReviewed(e.target.checked)}
          />
          Include reviewed suggestions
        </label>
      </section>
      {error && (
        <p role="alert" className="banner error">
          {error}
        </p>
      )}
      {data?.truncated && (
        <p className="banner error">
          Analysis is limited to the first 50,000 purchases in this window.
          Results are incomplete.
        </p>
      )}
      {data && <p className="tiny">{data.policy}</p>}
      {data && !data.alerts.length && (
        <section className="card">
          <p>
            No unusual purchases found with enough comparable history in the
            last 90 days.
          </p>
        </section>
      )}
      {data?.alerts.map((a) => (
        <section className="card" key={String(a.id)}>
          <h2>{String(a.merchant)}</h2>
          <p>
            {String(a.account)} · {String(a.date)}
          </p>
          <p className="advanced-alert-amount">
            {money(String(a.amount), currency)}
          </p>
          <p>
            Previous median: {money(String(a.median), currency)} across{" "}
            {String(a.sampleCount)} purchases.
          </p>
          <p className="tiny">{String(a.explanation)}</p>
          {a.reviewed ? (
            <p>Reviewed for this observation.</p>
          ) : (
            <Button
              onClick={() =>
                void api(`/advanced/anomalies/${a.id}/review`, {
                  method: "POST",
                  body: JSON.stringify({ signature: a.signature }),
                })
                  .then(() => setRevision((v) => v + 1))
                  .catch((e) => setError((e as Error).message))
              }
            >
              Mark reviewed
            </Button>
          )}
        </section>
      ))}
    </div>
  );
}
