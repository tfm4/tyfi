import { useEffect, useId, useState, type ReactNode } from "react";
import Decimal from "decimal.js";
import {
  ResponsiveContainer,
  LineChart,
  Line,
  CartesianGrid,
  XAxis,
  YAxis,
  Tooltip,
  Legend,
} from "recharts";
import { api, type Account } from "./api";
import { money, coordinate } from "./money";
import { Button } from "./components/ui/button";
import "./investment-pages.css";

type Holding = {
  symbol: string;
  name: string;
  assetClass: string;
  quantity: string;
  marketValue: string;
  costBasis: string;
};
type Activity = {
  id: string;
  external_id: string;
  booked_on: string;
  kind: string;
  amount: string;
  description: string;
};
type Portfolio = {
  currency: string;
  balance: string;
  balanceAsOf: string;
  holdingsValue: string;
  holdingsDifference: string;
  holdingSets: { id: string; as_of: string; source: string }[];
  holdings: {
    symbol: string;
    name: string;
    asset_class: string;
    quantity: string;
    market_value: string;
    cost_basis: string | null;
  }[];
  allocation: Record<string, string>;
  activities: Activity[];
  activityCount: number;
  history: { as_of: string; amount: string; source: string }[];
  contributionPlan: { monthly_amount: string; description: string }[];
};
type Assumptions = {
  currency: string;
  currentAge: number;
  retirementAge: number;
  endAge: number;
  startingBalance: string;
  monthlyContribution: string;
  annualReturnPercent: string;
  inflationPercent: string;
  withdrawalPercent: string;
  monthlySpending: string;
  monthlyPension: string;
  pensionAge: number;
  monthlySocialSecurity: string;
  socialSecurityAge: number;
};
type Projection = {
  points: {
    age: number;
    nominalBalance: string;
    realBalance: string;
    cumulativeContributions: string;
  }[];
  retirementBalance: string;
  retirementRealBalance: string;
  retirementAnnualWithdrawalToday: string;
  financialIndependenceTargetToday: string;
  depletionAge: number | null;
  method: string;
};
type Scenario = { id: string; name: string; assumptions: Assumptions };
const today = () => new Date().toLocaleDateString("en-CA");
const blankHolding = (): Holding => ({
  symbol: "",
  name: "",
  assetClass: "STOCK",
  quantity: "",
  marketValue: "",
  costBasis: "",
});
function Field({
  label,
  children,
}: {
  label: string;
  children: (id: string) => ReactNode;
}) {
  const id = useId();
  return (
    <div className="investment-field">
      <label htmlFor={id}>{label}</label>
      {children(id)}
    </div>
  );
}
function Chart({
  rows,
  x,
  lines,
  currency,
}: {
  rows: Record<string, unknown>[];
  x: string;
  lines: { key: string; name: string; color: string }[];
  currency: string;
}) {
  return (
    <div
      className="investment-chart"
      role="img"
      aria-label={lines.map((l) => l.name).join(" and ") + " history"}
    >
      <ResponsiveContainer width="100%" height={260}>
        <LineChart data={rows}>
          <CartesianGrid strokeDasharray="3 3" stroke="var(--chart-grid)" />
          <XAxis dataKey={x} />
          <YAxis
            width={110}
            tick={{ fontSize: 11 }}
            tickFormatter={(v) => money(String(v), currency)}
          />
          <Tooltip formatter={(v) => money(String(v), currency)} />
          <Legend />
          {lines.map((l) => (
            <Line
              key={l.key}
              type="linear"
              dataKey={l.key}
              name={l.name}
              stroke={l.color}
              isAnimationActive={false}
              dot={false}
            />
          ))}
        </LineChart>
      </ResponsiveContainer>
    </div>
  );
}
export function InvestmentPages({
  view,
  accounts,
  onChanged,
  refresh,
}: {
  view: "Investments" | "Retirement";
  accounts: Account[];
  onChanged: () => Promise<void>;
  refresh: number;
}) {
  return view === "Retirement" ? (
    <Retirement accounts={accounts} refresh={refresh} />
  ) : (
    <Investments accounts={accounts} onChanged={onChanged} refresh={refresh} />
  );
}
function Investments({
  accounts,
  onChanged,
  refresh,
}: {
  accounts: Account[];
  onChanged: () => Promise<void>;
  refresh: number;
}) {
  const eligible = accounts.filter(
    (a) => !a.archived && ["TSP", "BROKERAGE", "RETIREMENT"].includes(a.type),
  );
  const [accountId, setAccountId] = useState(""),
    [portfolio, setPortfolio] = useState<Portfolio | null>(null),
    [error, setError] = useState(""),
    [notice, setNotice] = useState(""),
    [busy, setBusy] = useState(false),
    [revision, setRevision] = useState(0);
  const selected = eligible.find((a) => a.id === accountId) ?? eligible[0],
    id = selected?.id,
    currency = selected?.currency ?? "USD";
  const [holdingDate, setHoldingDate] = useState(today()),
    [holdings, setHoldings] = useState<Holding[]>([blankHolding()]),
    [replace, setReplace] = useState(false);
  const [activity, setActivity] = useState({
      externalId: "",
      date: today(),
      kind: "CONTRIBUTION",
      amount: "",
      description: "",
    }),
    [editing, setEditing] = useState<string | null>(null);
  const [start, setStart] = useState(`${new Date().getFullYear()}-01-01`),
    [end, setEnd] = useState(today()),
    [complete, setComplete] = useState(false),
    [performance, setPerformance] = useState<{
      unavailable?: string;
      openingBalance?: string;
      closingBalance?: string;
      result?: {
        gain: string;
        externalFlows: string;
        estimatedReturnPercent: string | null;
        method: string;
      };
    } | null>(null);
  useEffect(() => {
    let active = true;
    setPortfolio(null);
    setPerformance(null);
    setComplete(false);
    setError("");
    if (id)
      void api<Portfolio>(`/investments/accounts/${id}`, { background: true })
        .then((p) => {
          if (active) setPortfolio(p);
        })
        .catch((e) => {
          if (active) setError((e as Error).message);
        });
    return () => {
      active = false;
    };
  }, [id, revision, refresh]);
  async function work(task: () => Promise<unknown>, message: string) {
    setBusy(true);
    setError("");
    setNotice("");
    try {
      await task();
      setNotice(message);
      setRevision((r) => r + 1);
      await onChanged();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  if (!selected)
    return (
      <section className="card customize">
        <h2>Start with an investment account</h2>
        <p>
          Add a TSP, brokerage or retirement account in Accounts. Manual entry
          and CSV work without a provider connection.
        </p>
      </section>
    );
  const patchHolding = (i: number, patch: Partial<Holding>) =>
    setHoldings((rows) =>
      rows.map((r, j) => (i === j ? { ...r, ...patch } : r)),
    );
  return (
    <div className="investment-pages">
      <section className="card">
        <Field label="Investment account">
          {(field) => (
            <select
              id={field}
              disabled={busy}
              value={selected.id}
              onChange={(e) => {
                setAccountId(e.target.value);
                setHoldings([blankHolding()]);
                setReplace(false);
                setEditing(null);
              }}
            >
              {eligible.map((a) => (
                <option key={a.id} value={a.id}>
                  {a.name} · {a.currency}
                </option>
              ))}
            </select>
          )}
        </Field>
        <p>
          Manual / CSV investment records. Live TSP and brokerage access is not
          connected. All values are native {currency}; holdings and activity
          never add a second balance to net worth.
        </p>
      </section>
      {error && (
        <p className="banner error" role="alert">
          {error}
        </p>
      )}
      {notice && (
        <p className="banner" role="status">
          {notice}
        </p>
      )}
      {portfolio && (
        <>
          <section className="card">
            <h2>Investment balances</h2>
            <div className="investment-stats">
              <div>
                Reported / entered balance
                <strong>{money(portfolio.balance, currency)}</strong>
                <small>
                  Observed {new Date(portfolio.balanceAsOf).toLocaleString()}
                </small>
              </div>
              <div>
                Entered holdings value
                <strong>{money(portfolio.holdingsValue, currency)}</strong>
                <small>
                  {portfolio.holdingSets[0]
                    ? `Holding set ${portfolio.holdingSets[0].as_of} · ${portfolio.holdingSets[0].source}`
                    : "No holding observations yet"}
                </small>
              </div>
            </div>
            <p className="tiny">
              Holdings allocation covers entered positions only. Comparing
              observations from different dates may show a difference. Enter
              cash positions too when available.
            </p>
            {!new Decimal(portfolio.holdingsDifference).isZero() && (
              <p className="banner">
                Holdings differ from account balance by{" "}
                {money(portfolio.holdingsDifference, currency)}. Balances remain
                unchanged.
              </p>
            )}
            {portfolio.history.length > 1 && (
              <Chart
                x="date"
                currency={currency}
                rows={portfolio.history.map((r) => ({
                  date: r.as_of.slice(0, 10),
                  balance: coordinate(r.amount),
                }))}
                lines={[
                  {
                    key: "balance",
                    name: "Observed balance",
                    color: "var(--green)",
                  },
                ]}
              />
            )}
            <div className="finance-table-wrap">
              <table aria-label="Investment holdings">
                <thead>
                  <tr>
                    {[
                      "Symbol",
                      "Holding",
                      "Asset class",
                      "Quantity",
                      "Value",
                      "Cost basis",
                    ].map((h) => (
                      <th key={h}>{h}</th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {portfolio.holdings.map((h) => (
                    <tr key={h.symbol}>
                      <th scope="row">{h.symbol}</th>
                      <td>{h.name}</td>
                      <td>{h.asset_class}</td>
                      <td>{h.quantity}</td>
                      <td>{money(h.market_value, currency)}</td>
                      <td>
                        {h.cost_basis === null
                          ? "Unknown"
                          : money(h.cost_basis, currency)}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <h3>Allocation of entered holdings</h3>
            {Object.entries(portfolio.allocation).map(([asset, value]) => (
              <p key={asset}>
                {asset} · {money(value, currency)} ·{" "}
                {new Decimal(portfolio.holdingsValue).gt(0)
                  ? new Decimal(value)
                      .div(portfolio.holdingsValue)
                      .mul(100)
                      .toFixed(1)
                  : "0"}
                %
              </p>
            ))}
          </section>
          <section className="card">
            <h2>Contribution plan</h2>
            <p>
              A planning amount, not an actual contribution or automatic
              payment.
            </p>
            <form
              key={id + revision}
              onSubmit={(e) => {
                e.preventDefault();
                const d = new FormData(e.currentTarget);
                void work(
                  () =>
                    api(`/investments/accounts/${id}/plan`, {
                      method: "PUT",
                      body: JSON.stringify({
                        monthlyAmount: d.get("monthly"),
                        description: d.get("description"),
                      }),
                    }),
                  "Contribution plan saved.",
                );
              }}
            >
              <fieldset disabled={busy}>
                <Field label={`Planned monthly contribution (${currency})`}>
                  {(field) => (
                    <input
                      id={field}
                      name="monthly"
                      inputMode="decimal"
                      required
                      defaultValue={
                        portfolio.contributionPlan[0]?.monthly_amount ?? "0"
                      }
                    />
                  )}
                </Field>
                <Field label="Plan description">
                  {(field) => (
                    <input
                      id={field}
                      name="description"
                      maxLength={200}
                      defaultValue={
                        portfolio.contributionPlan[0]?.description ?? ""
                      }
                    />
                  )}
                </Field>
                <Button>Save contribution plan</Button>
              </fieldset>
            </form>
          </section>
        </>
      )}
      <section className="card">
        <h2>Record a holding set</h2>
        <p>
          Enter every position for this date. Values include each position’s
          full native market value, not its unit price. Historical sets and
          correction revisions remain saved.
        </p>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void work(
              () =>
                api(`/investments/accounts/${id}/holdings`, {
                  method: "POST",
                  body: JSON.stringify({
                    asOf: holdingDate,
                    holdings,
                    replace,
                  }),
                }),
              "Holding observation saved.",
            );
          }}
        >
          <fieldset disabled={busy}>
            <Field label="Holdings observation date">
              {(field) => (
                <input
                  id={field}
                  type="date"
                  max={today()}
                  value={holdingDate}
                  onChange={(e) => setHoldingDate(e.target.value)}
                  required
                />
              )}
            </Field>
            {holdings.map((h, i) => (
              <fieldset key={i}>
                <legend>Holding {i + 1}</legend>
                <div className="investment-fields">
                  {(
                    [
                      ["symbol", "Symbol / fund code"],
                      ["name", "Holding name"],
                      ["quantity", "Quantity"],
                      ["marketValue", `Market value (${currency})`],
                      ["costBasis", `Cost basis (${currency}, optional)`],
                    ] as [keyof Holding, string][]
                  ).map(([key, label]) => (
                    <Field key={key} label={label}>
                      {(field) => (
                        <input
                          id={field}
                          value={h[key]}
                          required={key !== "costBasis"}
                          maxLength={
                            key === "name" ? 160 : key === "symbol" ? 60 : 40
                          }
                          onChange={(e) =>
                            patchHolding(i, { [key]: e.target.value })
                          }
                        />
                      )}
                    </Field>
                  ))}
                  <Field label="Asset class">
                    {(field) => (
                      <select
                        id={field}
                        value={h.assetClass}
                        onChange={(e) =>
                          patchHolding(i, { assetClass: e.target.value })
                        }
                      >
                        {[
                          "STOCK",
                          "BOND",
                          "CASH",
                          "REAL_ESTATE",
                          "MIXED",
                          "OTHER",
                        ].map((c) => (
                          <option key={c}>{c}</option>
                        ))}
                      </select>
                    )}
                  </Field>
                </div>
                <button
                  type="button"
                  className="text-link"
                  disabled={holdings.length === 1}
                  onClick={() =>
                    setHoldings((rows) => rows.filter((_, j) => j !== i))
                  }
                >
                  Remove holding {i + 1}
                </button>
              </fieldset>
            ))}
            <div className="investment-actions">
              <Button
                type="button"
                variant="ghost"
                onClick={() => setHoldings((rows) => [...rows, blankHolding()])}
              >
                Add holding
              </Button>
              {portfolio && portfolio.holdings.length > 0 && (
                <Button
                  type="button"
                  variant="ghost"
                  onClick={() => {
                    setHoldingDate(portfolio.holdingSets[0].as_of);
                    setHoldings(
                      portfolio.holdings.map((h) => ({
                        symbol: h.symbol,
                        name: h.name,
                        assetClass: h.asset_class,
                        quantity: h.quantity,
                        marketValue: h.market_value,
                        costBasis: h.cost_basis ?? "",
                      })),
                    );
                    setReplace(true);
                  }}
                >
                  Load latest set for correction
                </Button>
              )}
            </div>
            <label className="investment-check">
              <input
                type="checkbox"
                checked={replace}
                onChange={(e) => setReplace(e.target.checked)}
              />
              Replace an existing set for this date, preserving its revision
            </label>
            <Button>Save holding set</Button>
          </fieldset>
        </form>
      </section>
      <section className="card">
        <h2>
          {editing
            ? "Correct investment activity"
            : "Record investment activity"}
        </h2>
        <p>
          Use positive amounts. Contributions / withdrawals are external cash
          flows; trades and retained dividends are not. Record the associated
          cash-account transfer in Transactions separately when applicable.
        </p>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void work(async () => {
              await api(
                editing
                  ? `/investments/activity/${editing}`
                  : `/investments/accounts/${id}/activity`,
                {
                  method: editing ? "PUT" : "POST",
                  body: JSON.stringify(editing ? activity : [activity]),
                },
              );
              setEditing(null);
              setActivity({
                ...activity,
                externalId: "",
                amount: "",
                description: "",
              });
            }, "Investment activity saved.");
          }}
        >
          <fieldset disabled={busy}>
            <div className="investment-fields">
              {(
                [
                  ["externalId", "Stable activity identifier"],
                  ["date", "Activity date"],
                  ["amount", `Activity amount (${currency})`],
                  ["description", "Activity description"],
                ] as const
              ).map(([key, label]) => (
                <Field key={key} label={label}>
                  {(field) => (
                    <input
                      id={field}
                      type={key === "date" ? "date" : "text"}
                      max={key === "date" ? today() : undefined}
                      readOnly={key === "externalId" && !!editing}
                      required
                      value={activity[key]}
                      onChange={(e) =>
                        setActivity({ ...activity, [key]: e.target.value })
                      }
                    />
                  )}
                </Field>
              ))}
              <Field label="Activity type">
                {(field) => (
                  <select
                    id={field}
                    value={activity.kind}
                    onChange={(e) =>
                      setActivity({ ...activity, kind: e.target.value })
                    }
                  >
                    {[
                      "CONTRIBUTION",
                      "WITHDRAWAL",
                      "DIVIDEND",
                      "INTEREST",
                      "FEE",
                      "BUY",
                      "SELL",
                    ].map((k) => (
                      <option key={k}>{k}</option>
                    ))}
                  </select>
                )}
              </Field>
            </div>
            <Button>
              {editing ? "Save activity correction" : "Save activity"}
            </Button>
            {editing && (
              <Button
                type="button"
                variant="ghost"
                onClick={() => setEditing(null)}
              >
                Cancel correction
              </Button>
            )}
          </fieldset>
        </form>
        {portfolio && (
          <>
            <p className="tiny">
              Showing latest {portfolio.activities.length} of{" "}
              {portfolio.activityCount} activities. Full history is included in
              JSON export.
            </p>
            <div className="finance-table-wrap">
              <table aria-label="Investment activity">
                <thead>
                  <tr>
                    <th>Date</th>
                    <th>Description</th>
                    <th>Type</th>
                    <th>Amount</th>
                    <th>Actions</th>
                  </tr>
                </thead>
                <tbody>
                  {portfolio.activities.map((a) => (
                    <tr key={a.id}>
                      <td>{a.booked_on}</td>
                      <th scope="row">{a.description}</th>
                      <td>{a.kind}</td>
                      <td>{money(a.amount, currency)}</td>
                      <td>
                        <button
                          type="button"
                          className="text-link"
                          onClick={() => {
                            setEditing(a.id);
                            setActivity({
                              externalId: a.external_id,
                              date: a.booked_on,
                              kind: a.kind,
                              amount: a.amount,
                              description: a.description,
                            });
                          }}
                        >
                          Edit {a.description}
                        </button>
                        <button
                          type="button"
                          className="text-link"
                          onClick={() => {
                            if (
                              window.confirm(
                                "Remove this investment activity from calculations? Its revisions remain saved.",
                              )
                            )
                              void work(
                                () =>
                                  api(`/investments/activity/${a.id}`, {
                                    method: "DELETE",
                                  }),
                                "Activity removed; history retained.",
                              );
                          }}
                        >
                          Remove {a.description}
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </>
        )}
      </section>
      <section className="card">
        <h2>Investment CSV import</h2>
        <p>
          Native {currency} only; ISO dates, dot decimals, positive values.
          Importing positions never changes reported balances.
        </p>
        <p className="tiny">
          Holdings headers: symbol, name, asset_class, quantity, market_value,
          cost_basis (optional). Activity headers: external_id, date, kind,
          amount, description. Repeated activity IDs are idempotent; conflicting
          values require an explicit correction.
        </p>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            const form = e.currentTarget;
            const data = new FormData(form);
            void work(
              () =>
                api(`/investments/accounts/${id}/csv`, {
                  method: "POST",
                  body: data,
                }),
              "Investment CSV imported.",
            );
          }}
        >
          <fieldset disabled={busy}>
            <Field label="Investment CSV type">
              {(field) => (
                <select id={field} name="kind">
                  <option value="activity">Activity</option>
                  <option value="holdings">Holdings</option>
                </select>
              )}
            </Field>
            <Field label="CSV holdings date">
              {(field) => (
                <input
                  id={field}
                  name="asOf"
                  type="date"
                  max={today()}
                  defaultValue={today()}
                />
              )}
            </Field>
            <Field label="Investment CSV file">
              {(field) => (
                <input
                  id={field}
                  type="file"
                  name="file"
                  accept=".csv,text/csv"
                  required
                />
              )}
            </Field>
            <label className="investment-check">
              <input type="checkbox" name="replace" value="true" />
              Replace holdings on this date (retain revisions)
            </label>
            <Button>Import investment CSV</Button>
          </fieldset>
        </form>
      </section>
      <section className="card">
        <h2>Contribution-adjusted performance</h2>
        <p>
          Both boundary dates need a saved balance observation. End-of-day flows
          are included after the opening date through the closing date. Modified
          Dietz is an estimate, not a true time-weighted return.
        </p>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            setError("");
            setBusy(true);
            void api<NonNullable<typeof performance>>(
              `/investments/accounts/${id}/performance?start=${start}&end=${end}&flowsComplete=${complete}`,
            )
              .then(setPerformance)
              .catch((e) => setError((e as Error).message))
              .finally(() => setBusy(false));
          }}
        >
          <fieldset disabled={busy}>
            <Field label="Performance start date">
              {(field) => (
                <input
                  id={field}
                  type="date"
                  value={start}
                  max={end}
                  onChange={(e) => {
                    setStart(e.target.value);
                    setPerformance(null);
                    setComplete(false);
                  }}
                  required
                />
              )}
            </Field>
            <Field label="Performance end date">
              {(field) => (
                <input
                  id={field}
                  type="date"
                  value={end}
                  max={today()}
                  onChange={(e) => {
                    setEnd(e.target.value);
                    setPerformance(null);
                    setComplete(false);
                  }}
                  required
                />
              )}
            </Field>
            <label className="investment-check">
              <input
                type="checkbox"
                checked={complete}
                onChange={(e) => {
                  setComplete(e.target.checked);
                  setPerformance(null);
                }}
              />
              I have recorded all external contributions and withdrawals for
              this period.
            </label>
            <Button>Calculate performance</Button>
          </fieldset>
        </form>
        {performance?.unavailable && (
          <p role="status">{performance.unavailable}</p>
        )}
        {performance?.result && (
          <dl className="investment-results">
            <dt>Contribution-adjusted gain</dt>
            <dd>{money(performance.result.gain, currency)}</dd>
            <dt>Net external contributions</dt>
            <dd>{money(performance.result.externalFlows, currency)}</dd>
            <dt>Estimated period return</dt>
            <dd>
              {performance.result.estimatedReturnPercent === null
                ? "Unavailable: nonpositive weighted capital"
                : performance.result.estimatedReturnPercent + "%"}
            </dd>
            <dt>Method</dt>
            <dd>
              {performance.result.method}. Retained dividends and fees are
              already reflected in the balance change.
            </dd>
          </dl>
        )}
      </section>
    </div>
  );
}
const defaults: Assumptions = {
  currency: "USD",
  currentAge: 35,
  retirementAge: 65,
  endAge: 95,
  startingBalance: "0",
  monthlyContribution: "0",
  annualReturnPercent: "5",
  inflationPercent: "2",
  withdrawalPercent: "4",
  monthlySpending: "3000",
  monthlyPension: "0",
  pensionAge: 65,
  monthlySocialSecurity: "0",
  socialSecurityAge: 67,
};
function Retirement({
  accounts,
  refresh,
}: {
  accounts: Account[];
  refresh: number;
}) {
  const [a, setA] = useState<Assumptions>(defaults),
    [name, setName] = useState("My retirement scenario"),
    [id, setId] = useState(""),
    [scenarios, setScenarios] = useState<Scenario[]>([]),
    [result, setResult] = useState<Projection | null>(null),
    [error, setError] = useState(""),
    [busy, setBusy] = useState(false),
    [notice, setNotice] = useState("");
  async function load() {
    setScenarios(await api<Scenario[]>("/investments/retirement/scenarios"));
  }
  useEffect(() => {
    void load().catch((e) => setError((e as Error).message));
  }, [refresh]);
  async function run(save: boolean) {
    setBusy(true);
    setError("");
    setNotice("");
    try {
      const projection = await api<Projection>(
        "/investments/retirement/project",
        { method: "POST", body: JSON.stringify(a) },
      );
      setResult(projection);
      if (save) {
        const saved = await api<{ id: string }>(
          `/investments/retirement/scenarios${id ? "/" + id : ""}`,
          {
            method: id ? "PUT" : "POST",
            body: JSON.stringify({ name, assumptions: a }),
          },
        );
        setId(saved.id);
        await load();
        setNotice("Scenario saved locally.");
      }
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  const numeric = new Set([
    "currentAge",
    "retirementAge",
    "endAge",
    "pensionAge",
    "socialSecurityAge",
  ]);
  const fields: [keyof Assumptions, string][] = [
    ["currentAge", "Current age"],
    ["retirementAge", "Retirement age"],
    ["endAge", "Projection through age"],
    ["startingBalance", "Starting retirement balance"],
    ["monthlyContribution", "Monthly contribution until retirement"],
    ["annualReturnPercent", "Nominal annual return (%)"],
    ["inflationPercent", "Annual inflation (%)"],
    ["withdrawalPercent", "Annual withdrawal rate (%)"],
    ["monthlySpending", "Monthly retirement spending (today’s money)"],
    ["monthlyPension", "Monthly military / other pension (today’s money)"],
    ["pensionAge", "Pension start age"],
    ["monthlySocialSecurity", "Monthly Social Security (today’s money)"],
    ["socialSecurityAge", "Social Security start age"],
  ];
  return (
    <div className="investment-pages">
      <section className="card">
        <h2>Retirement and financial independence</h2>
        <p>
          Explore editable assumptions in one native currency. This is a
          planning estimate; pension and Social Security amounts are yours to
          enter, not an entitlement estimate. Defaults are examples, not
          recommendations.
        </p>
        <Field label="Saved retirement scenario">
          {(field) => (
            <select
              id={field}
              value={id}
              onChange={(e) => {
                const s = scenarios.find((s) => s.id === e.target.value);
                setId(e.target.value);
                setResult(null);
                if (s) {
                  setName(s.name);
                  setA(s.assumptions);
                } else {
                  setName("My retirement scenario");
                  setA(defaults);
                }
              }}
            >
              <option value="">New scenario</option>
              {scenarios.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.name}
                </option>
              ))}
            </select>
          )}
        </Field>
        {error && (
          <p role="alert" className="banner error">
            {error}
          </p>
        )}
        {notice && <p role="status">{notice}</p>}
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void run(false);
          }}
        >
          <fieldset disabled={busy}>
            <Field label="Scenario name">
              {(field) => (
                <input
                  id={field}
                  required
                  maxLength={160}
                  value={name}
                  onChange={(e) => setName(e.target.value)}
                />
              )}
            </Field>
            <Field label="Projection currency">
              {(field) => (
                <select
                  id={field}
                  value={a.currency}
                  onChange={(e) => {
                    setA({
                      ...a,
                      currency: e.target.value,
                      startingBalance: "0",
                      monthlyContribution: "0",
                    });
                    setResult(null);
                  }}
                >
                  <option>USD</option>
                </select>
              )}
            </Field>
            <div className="investment-fields">
              {fields.map(([key, label]) => (
                <Field label={label} key={key}>
                  {(field) => (
                    <input
                      id={field}
                      required
                      type={numeric.has(key) ? "number" : "text"}
                      inputMode={numeric.has(key) ? "numeric" : "decimal"}
                      min={numeric.has(key) ? 18 : undefined}
                      max={numeric.has(key) ? 110 : undefined}
                      value={a[key]}
                      onChange={(e) => {
                        setA({
                          ...a,
                          [key]: numeric.has(key)
                            ? Number(e.target.value)
                            : e.target.value,
                        });
                        setResult(null);
                      }}
                    />
                  )}
                </Field>
              ))}
            </div>
            <Button
              type="button"
              variant="ghost"
              onClick={() => {
                const chosen = accounts.filter(
                  (x) =>
                    !x.archived &&
                    ["TSP", "RETIREMENT"].includes(x.type) &&
                    x.currency === a.currency,
                );
                setA({
                  ...a,
                  startingBalance: chosen
                    .reduce((sum, x) => sum.plus(x.balance), new Decimal(0))
                    .toFixed(),
                });
                setResult(null);
                setNotice(
                  chosen.length
                    ? `Loaded ${chosen.map((x) => x.name).join(", ")}. Review observation dates in Accounts. Brokerage accounts are excluded from this shortcut.`
                    : "No retirement/TSP accounts in this currency; enter a balance manually.",
                );
              }}
            >
              Use stored TSP / retirement balances
            </Button>
            <div className="investment-actions">
              <Button>Calculate projection</Button>
              <Button type="button" onClick={() => void run(true)}>
                Save scenario
              </Button>
              {id && (
                <Button
                  type="button"
                  variant="ghost"
                  onClick={() => {
                    if (
                      window.confirm(
                        "Delete this saved scenario? Financial records remain unchanged.",
                      )
                    ) {
                      setBusy(true);
                      void api(`/investments/retirement/scenarios/${id}`, {
                        method: "DELETE",
                      })
                        .then(async () => {
                          setId("");
                          await load();
                          setResult(null);
                        })
                        .catch((e) => setError((e as Error).message))
                        .finally(() => setBusy(false));
                    }
                  }}
                >
                  Delete scenario
                </Button>
              )}
            </div>
          </fieldset>
        </form>
      </section>
      {result && (
        <section className="card" aria-label="Retirement projection results">
          <h2>Your projection</h2>
          <dl className="investment-results">
            <dt>Balance at retirement (nominal)</dt>
            <dd>{money(result.retirementBalance, a.currency)}</dd>
            <dt>Balance at retirement (today’s money)</dt>
            <dd>{money(result.retirementRealBalance, a.currency)}</dd>
            <dt>
              Annual portfolio income at selected withdrawal rate (today’s
              money)
            </dt>
            <dd>{money(result.retirementAnnualWithdrawalToday, a.currency)}</dd>
            <dt>Financial independence target (today’s money)</dt>
            <dd>
              {money(result.financialIndependenceTargetToday, a.currency)}
            </dd>
            <dt>Projected depletion</dt>
            <dd>
              {result.depletionAge === null
                ? "Not reached within the projection"
                : `Around age ${result.depletionAge}`}
            </dd>
          </dl>
          <p className="tiny">
            {result.method} Contributions are fixed nominal amounts; expenses
            and optional benefits grow with inflation. Both return and inflation
            use the entered annual percentage divided by 12 for monthly
            compounding. The withdrawal rate sets the income illustration and FI
            target; balances follow your spending plan. Monthly surplus after
            retirement remains invested. The FI target uses gross spending
            before benefits.
          </p>
          <Chart
            x="age"
            currency={a.currency}
            rows={result.points.map((p) => ({
              age: p.age,
              nominal: coordinate(p.nominalBalance),
              real: coordinate(p.realBalance),
            }))}
            lines={[
              {
                key: "nominal",
                name: "Nominal balance",
                color: "var(--green)",
              },
              {
                key: "real",
                name: "Balance in today’s money",
                color: "#b78d64",
              },
            ]}
          />
          <div className="finance-table-wrap">
            <table aria-label="Annual retirement projection">
              <thead>
                <tr>
                  <th>Age</th>
                  <th>Nominal balance</th>
                  <th>Today’s money</th>
                  <th>New contributions</th>
                </tr>
              </thead>
              <tbody>
                {result.points.map((p) => (
                  <tr key={p.age}>
                    <th scope="row">{p.age}</th>
                    <td>{money(p.nominalBalance, a.currency)}</td>
                    <td>{money(p.realBalance, a.currency)}</td>
                    <td>{money(p.cumulativeContributions, a.currency)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}
    </div>
  );
}
