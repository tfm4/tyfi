import {
  useEffect,
  useId,
  useState,
  type ReactNode,
  type FormEvent,
} from "react";
import Decimal from "decimal.js";
import { api, type Account } from "./api";
import { money, percentage } from "./money";
import { Button } from "./components/ui/button";
import "./finance-pages.css";
import { decimalInput } from "./decimal-input";
import { GroceryCharts } from "./GroceryCharts";
import { budgetPeriodLabel } from "./budget-period";

export type FinanceView =
  "Budgets" | "Savings goals" | "Debt" | "Bills" | "Insights" | "Settings";
type Props = {
  view: FinanceView;
  accounts: Account[];
  categories: { id: string; name: string }[];
  refresh: number;
  onChanged: () => void | Promise<void>;
  onSignedOut: () => void | Promise<void>;
};
type Row = Record<string, unknown>;
type Budget = {
  id: string;
  category: string;
  categoryName: string;
  currency: string;
  planned: string;
  rollover: string;
  available: string;
  spent: string;
  remaining: string;
  rolloverEnabled: boolean;
};
type Budgets = {
  period: string;
  frequency: string;
  rows: Budget[];
  unbudgeted: { category: string; currency: string; spent: string }[];
  history: Row[];
};
type Goal = {
  id: string;
  name: string;
  target: string;
  currency: string;
  targetDate: string | null;
  allocated: string;
  requiredMonthly: string | null;
  progressPercent: string;
  estimatedCompletion: string | null;
  fundingShortfall: boolean;
  allocations: {
    id: string;
    accountId: string;
    accountName: string;
    amount: string;
  }[];
};
type Debt = {
  detailsConfigured?: boolean;
  accountId: string;
  name: string;
  balance: string;
  currency: string;
  apr: string | null;
  minimumPayment: string | null;
  dueDay: number | null;
  creditLimit: string | null;
  utilization: string | null;
  history: Row[];
};
type Bill = {
  id: string;
  merchant: string;
  accountId?: string;
  amount: string;
  currency: string;
  frequency: string;
  nextDate: string;
  status: string;
  isSubscription: boolean;
  monthlyCost: string;
  annualCost: string;
  priceHistory: Row[];
  lastObservedOn: string | null;
  activity: string;
  recencyDays: number;
};
type Insights = {
  byCategory: Row[];
  byMerchant: Row[];
  monthly: Row[];
  groceries: {
    currentFrom: string;
    current: Row[];
    previous: Row[];
    merchants: Row[];
    history: Row[];
    averages: Row[];
  };
};
type Projection = {
  payoffDate: string | null;
  months: number;
  totalInterest: string;
  totalPaid: string;
  paidOff: boolean;
  assumptions: unknown;
  debts: Row[];
};
type Field = {
  name: string;
  label: string;
  type?: string;
  decimal?: boolean;
  value?: string | number | boolean | null;
  options?: { value: string; label: string }[];
  optional?: boolean;
  min?: string;
  max?: string;
  step?: string;
  autoComplete?: string;
  hint?: string;
  autoFocus?: boolean;
};
const currencies = ["USD"].map((value) => ({ value, label: value }));
const frequencies = ["WEEKLY", "MONTHLY", "QUARTERLY", "ANNUAL"].map(
  (value) => ({ value, label: value.toLowerCase() }),
);
const today = () => {
  const date = new Date();
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;
};
const month = () =>
  `${new Date().getFullYear()}-${String(new Date().getMonth() + 1).padStart(2, "0")}`;
const amount = (
  name: string,
  label: string,
  value?: string | null,
  optional = false,
): Field => ({
  name,
  label,
  value,
  optional,
  type: "text",
  decimal: true,
  min: "0",
});
const currencyField: Field = {
  name: "currency",
  label: "Currency",
  options: currencies,
};
const pathId = (id: string) => encodeURIComponent(id);
function display(value: unknown): string {
  if (value == null) return "—";
  if (typeof value === "boolean") return value ? "Yes" : "No";
  if (typeof value === "object") return JSON.stringify(value);
  return String(value);
}
function Table({ title, rows }: { title: string; rows: Row[] }) {
  const keys = [...new Set(rows.flatMap((row) => Object.keys(row)))];
  const monetary =
    /^(amount|spent|spending|income|planned|remaining|balance|totalInterest|totalPaid|payment|principal|interest|price|monthlyCost|annualCost)$/;
  return (
    <section className="card finance-section">
      <h2>{title}</h2>
      {!rows.length ? (
        <p className="finance-empty">No records for this period.</p>
      ) : (
        <div
          className="table-scroll"
          role="region"
          aria-label={title}
          tabIndex={0}
        >
          <table>
            <caption className="finance-sr">{title}</caption>
            <thead>
              <tr>
                {keys.map((key) => (
                  <th scope="col" key={key}>
                    {key.replace(/([A-Z])/g, " $1")}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {rows.map((row, index) => (
                <tr key={index}>
                  {keys.map((key) => (
                    <td key={key}>
                      {monetary.test(key) &&
                      row[key] != null &&
                      typeof row.currency === "string" &&
                      new Decimal(String(row[key])).isFinite()
                        ? money(String(row[key]), row.currency)
                        : display(row[key])}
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
function Form({
  title,
  fields,
  submit,
  busy,
  onSubmit,
  children,
  id,
  onCancel,
}: {
  id?: string;
  onCancel?: () => void;
  title: string;
  fields: Field[];
  submit: string;
  busy: boolean;
  onSubmit: (data: FormData, form: HTMLFormElement) => Promise<void>;
  children?: ReactNode;
}) {
  const formId = useId();
  const [validation, setValidation] = useState("");
  const formFields = fields.map((field) =>
    field.name === "currency" && field.value && field.value !== "USD"
      ? {
          ...field,
          options: [{ value: String(field.value), label: String(field.value) }],
        }
      : field,
  );
  return (
    <section className="card finance-section" id={id}>
      <h2>{title}</h2>
      <form
        onSubmit={(event: FormEvent<HTMLFormElement>) => {
          event.preventDefault();
          const form = event.currentTarget;
          const data = new FormData(form);
          setValidation("");
          for (const field of fields) {
            if (!field.decimal || !String(data.get(field.name) ?? "").trim())
              continue;
            try {
              const value = decimalInput(
                String(data.get(field.name)),
                field.name !== "apr",
              );
              const decimal = new Decimal(value);
              if (
                (field.min && decimal.lt(field.min)) ||
                (field.max && decimal.gt(field.max))
              )
                throw new Error(
                  `Enter a value between ${field.min ?? "the minimum"} and ${field.max ?? "the supported maximum"}.`,
                );
              data.set(field.name, value);
            } catch (error) {
              setValidation(`${field.label}: ${(error as Error).message}`);
              (
                form.elements.namedItem(field.name) as HTMLInputElement | null
              )?.focus();
              return;
            }
          }
          void onSubmit(data, form);
        }}
      >
        <fieldset disabled={busy}>
          <div className="finance-fields">
            {formFields.map((field) => (
              <label
                key={field.name}
                className={field.type === "checkbox" ? "finance-check" : ""}
              >
                <span id={`${formId}-${field.name}-label`}>{field.label}</span>
                {field.optional && <small>(optional)</small>}
                {field.options ? (
                  <select
                    name={field.name}
                    aria-labelledby={`${formId}-${field.name}-label`}
                    aria-describedby={
                      field.hint ? `${formId}-${field.name}-hint` : undefined
                    }
                    defaultValue={String(
                      field.value ?? field.options[0]?.value ?? "",
                    )}
                    required={!field.optional}
                  >
                    {field.options.map((option) => (
                      <option value={option.value} key={option.value}>
                        {option.label}
                      </option>
                    ))}
                  </select>
                ) : field.type === "checkbox" ? (
                  <input
                    type="checkbox"
                    name={field.name}
                    aria-labelledby={`${formId}-${field.name}-label`}
                    aria-describedby={
                      field.hint ? `${formId}-${field.name}-hint` : undefined
                    }
                    defaultChecked={Boolean(field.value)}
                  />
                ) : (
                  <input
                    name={field.name}
                    aria-labelledby={`${formId}-${field.name}-label`}
                    aria-describedby={
                      field.hint ? `${formId}-${field.name}-hint` : undefined
                    }
                    type={field.type ?? "text"}
                    inputMode={field.decimal ? "decimal" : undefined}
                    defaultValue={String(field.value ?? "")}
                    required={!field.optional}
                    min={field.min}
                    max={field.max}
                    step={field.step}
                    autoComplete={field.autoComplete}
                    autoFocus={field.autoFocus}
                  />
                )}
                {field.hint && (
                  <small id={`${formId}-${field.name}-hint`}>
                    {field.hint}
                  </small>
                )}
              </label>
            ))}
          </div>
          {children}
          {validation && (
            <p className="banner error" role="alert">
              {validation}
            </p>
          )}
          <div className="finance-actions">
            <Button type="submit" disabled={busy}>
              {submit}
            </Button>
            {onCancel && (
              <Button type="button" variant="outline" onClick={onCancel}>
                Cancel editing
              </Button>
            )}
          </div>
        </fieldset>
      </form>
    </section>
  );
}
function values(
  data: FormData,
  decimals: string[] = [],
  booleans: string[] = [],
): Record<string, unknown> {
  const result: Record<string, unknown> = {};
  for (const [key, value] of data) {
    const text = String(value).trim();
    if (text)
      result[key] = decimals.includes(key)
        ? decimalInput(text, key !== "apr")
        : text;
  }
  for (const key of booleans) result[key] = data.has(key);
  return result;
}
export function FinancePages(props: Props) {
  return <FinancePage key={props.view} {...props} />;
}
function FinancePage({
  view,
  accounts,
  categories,
  refresh,
  onChanged,
  onSignedOut,
}: Props) {
  const [period, setPeriod] = useState(month());
  const [frequency, setFrequency] = useState("MONTHLY");
  const [from, setFrom] = useState(`${month()}-01`),
    [to, setTo] = useState(today());
  const [revision, setRevision] = useState(0),
    [loading, setLoading] = useState(true),
    [busy, setBusy] = useState(false);
  const [error, setError] = useState(""),
    [success, setSuccess] = useState("");
  const [loadError, setLoadError] = useState("");
  const [loadedSelection, setLoadedSelection] = useState<string>();
  const selection = [view, period, frequency, from, to].join(":");
  const hasCurrentData = loadedSelection === selection;
  const [editingBudget, setEditingBudget] = useState<Budget | null>(null);
  useEffect(() => {
    setEditingBudget(null);
  }, [period, frequency]);
  const [budgets, setBudgets] = useState<Budgets | null>(null),
    [goals, setGoals] = useState<Goal[]>([]),
    [debts, setDebts] = useState<Debt[]>([]),
    [bills, setBills] = useState<Bill[]>([]),
    [calendar, setCalendar] = useState<Row[]>([]),
    [insights, setInsights] = useState<Insights | null>(null);

  const [projection, setProjection] = useState<{
    result: Projection;
    currency: string;
  } | null>(null);
  const [editingGoal, setEditingGoal] = useState<Goal | null>(null);
  const [editingBill, setEditingBill] = useState<Bill | null>(null),
    [confirmation, setConfirmation] = useState<{
      label: string;
      path: string;
    } | null>(null);
  useEffect(() => {
    const controller = new AbortController();
    let active = true;
    async function load() {
      setLoading(true);
      setLoadError("");
      try {
        const get = <T,>(path: string) =>
          api<T>(path, { signal: controller.signal, background: true });
        if (
          (view === "Insights" || view === "Bills") &&
          (!from || !to || from > to)
        )
          throw new Error("Choose a valid date range.");
        if (view === "Budgets") {
          const data = await get<Budgets>(
            `/planning/budgets?period=${encodeURIComponent(period)}&frequency=${frequency}`,
          );
          if (active) setBudgets(data);
        }
        if (view === "Savings goals") {
          const data = await get<Goal[]>("/planning/goals");
          if (active) setGoals(data);
        }
        if (view === "Debt") {
          const data = await get<Debt[]>("/planning/debts");
          if (active) setDebts(data);
        }
        if (view === "Bills") {
          const [items, dates] = await Promise.all([
            get<Bill[]>("/recurring"),
            get<Row[]>(`/recurring/calendar?from=${from}&to=${to}`),
          ]);
          if (active) {
            setBills(items);
            setCalendar(dates);
          }
        }
        if (view === "Insights") {
          const data = await get<Insights>(
            `/analytics/spending?from=${from}&to=${to}`,
          );
          if (active) setInsights(data);
        }
        if (active) setLoadedSelection(selection);
      } catch (cause) {
        if (active)
          setLoadError(
            cause instanceof Error
              ? cause.message
              : "Unable to load this page.",
          );
      } finally {
        if (active) setLoading(false);
      }
    }
    void load();
    return () => {
      active = false;
      controller.abort();
    };
  }, [view, period, frequency, from, to, selection, revision, refresh]);
  async function act(work: () => Promise<unknown>, message = "Changes saved.") {
    setBusy(true);
    setError("");
    setSuccess("");
    try {
      await work();
      if (message) setSuccess(message);
      setRevision((value) => value + 1);
      await onChanged();
    } catch (cause) {
      setError(
        cause instanceof Error
          ? cause.message
          : "The request could not be completed.",
      );
    } finally {
      setBusy(false);
    }
  }
  const save = (path: string, body: unknown, method = "POST") =>
    api(path, { method, body: JSON.stringify(body) });
  const remove = (label: string, path: string) =>
    setConfirmation({ label, path });
  const accountOptions = (currency?: string) =>
    accounts
      .filter(
        (account) =>
          !account.archived && (!currency || account.currency === currency),
      )
      .map((account) => ({
        value: account.id,
        label: `${account.name} · ${account.currency}`,
      }));
  const [showPastBills, setShowPastBills] = useState(false);
  const categoryName = (id: string) =>
    categories.find((category) => category.id === id)?.name ?? id;
  const billFields: Field[] = [
    { name: "merchant", label: "Merchant", value: editingBill?.merchant },
    {
      name: "accountId",
      label: "Account",
      optional: !editingBill,
      value: editingBill?.accountId ?? "",
      hint:
        editingBill && !editingBill.accountId
          ? "The API does not supply the saved account. Explicitly choose an account or No account before saving."
          : undefined,
      options: [
        {
          value: "",
          label: editingBill ? "Choose account association" : "No account",
        },
        ...(editingBill
          ? [{ value: "__none__", label: "No account (clear association)" }]
          : []),
        ...accountOptions(),
      ],
    },
    amount("amount", "Amount", editingBill?.amount),
    { ...currencyField, value: editingBill?.currency },
    {
      name: "frequency",
      label: "Frequency",
      options: frequencies,
      value: editingBill?.frequency ?? "MONTHLY",
    },
    {
      name: "nextDate",
      label: "Next date",
      type: "date",
      value: editingBill?.nextDate ?? today(),
    },
    {
      name: "isSubscription",
      label: "Subscription",
      type: "checkbox",
      value: editingBill?.isSubscription,
    },
    ...(editingBill
      ? [
          {
            name: "status",
            label: "Status",
            options: ["ACTIVE", "CANCELED", "UNCERTAIN", "DISMISSED"].map(
              (value) => ({
                value,
                label: value.toLowerCase(),
              }),
            ),
            value: editingBill.status,
          },
        ]
      : []),
  ];
  return (
    <div className="finance-pages">
      <div className="page-heading">
        <div>
          <span className="eyebrow">YOUR HOUSEHOLD · PLANNING</span>
          <p className="finance-kicker">Household planning</p>
          <p>
            Make room for what matters. All amounts stay in their original
            currency.
          </p>
        </div>
        <Button
          variant="outline"
          disabled={loading || busy}
          onClick={() => setRevision((value) => value + 1)}
        >
          Refresh
        </Button>
      </div>
      {error && (
        <div className="banner error" role="alert">
          {error}
        </div>
      )}
      {loadError && (
        <div className="banner error" role="alert">
          {loadError} {hasCurrentData && "Showing previously loaded records."}
        </div>
      )}
      {success && (
        <div className="banner success" role="status">
          {success}
        </div>
      )}
      {confirmation && (
        <section className="card finance-confirm" aria-label="Confirm deletion">
          <p>
            Delete {confirmation.label}? This removes the saved planning record.
          </p>
          <div className="finance-actions">
            <Button
              disabled={busy}
              onClick={() =>
                void act(async () => {
                  await api(confirmation.path, { method: "DELETE" });
                  setConfirmation(null);
                }, "Record deleted.")
              }
            >
              Delete record
            </Button>
            <Button
              variant="outline"
              disabled={busy}
              onClick={() => setConfirmation(null)}
            >
              Keep record
            </Button>
          </div>
        </section>
      )}
      {view === "Budgets" && (
        <section className="card finance-filters" aria-label="Budget period">
          <label>
            Frequency
            <select
              value={frequency}
              onChange={(event) => {
                const value = event.target.value;
                setFrequency(value);
                setPeriod(
                  value === "ANNUAL"
                    ? period.slice(0, 4)
                    : `${period.slice(0, 4)}-${month().slice(5)}`,
                );
              }}
            >
              <option value="MONTHLY">Monthly</option>
              <option value="ANNUAL">Annual</option>
            </select>
          </label>
          <label>
            Period
            <input
              type={frequency === "MONTHLY" ? "month" : "number"}
              min={frequency === "ANNUAL" ? "1900" : undefined}
              max={frequency === "ANNUAL" ? "9999" : undefined}
              value={period}
              onChange={(event) => setPeriod(event.target.value)}
            />
          </label>
        </section>
      )}
      {(view === "Bills" || view === "Insights") && (
        <section className="card finance-filters" aria-label="Date range">
          <label>
            From
            <input
              type="date"
              value={from}
              onChange={(event) => setFrom(event.target.value)}
            />
          </label>
          <label>
            Through
            <input
              type="date"
              min={from}
              value={to}
              onChange={(event) => setTo(event.target.value)}
            />
          </label>
        </section>
      )}
      {loading && !hasCurrentData ? (
        <p className="finance-empty" role="status">
          Loading {view.toLowerCase()}…
        </p>
      ) : hasCurrentData ? (
        <>
          {view === "Budgets" && (
            <>
              <Form
                id="budget-form"
                key={editingBudget?.id ?? "new-budget"}
                title={
                  editingBudget ? "Edit category budget" : "Plan a category"
                }
                fields={[
                  ...(!editingBudget
                    ? [
                        {
                          name: "category",
                          label: "Category",
                          options: [
                            { value: "", label: "Choose a category" },
                            ...categories.map((category) => ({
                              value: category.id,
                              label: category.name,
                            })),
                          ],
                        },
                        currencyField,
                      ]
                    : []),
                  {
                    ...amount(
                      "amount",
                      "Planned amount",
                      editingBudget?.planned,
                    ),
                    autoFocus: !!editingBudget,
                  },
                  ...(frequency === "MONTHLY"
                    ? [
                        {
                          name: "rollover",
                          label: "Carry remaining funds forward",
                          type: "checkbox",
                          value: editingBudget?.rolloverEnabled,
                        },
                      ]
                    : []),
                ]}
                submit={editingBudget ? "Save budget changes" : "Save budget"}
                busy={busy}
                onCancel={
                  editingBudget ? () => setEditingBudget(null) : undefined
                }
                onSubmit={(data) =>
                  act(
                    async () => {
                      await save(
                        editingBudget
                          ? `/planning/budgets/${pathId(editingBudget.id)}`
                          : "/planning/budgets",
                        editingBudget
                          ? {
                              amount: String(data.get("amount")),
                              rollover: data.has("rollover"),
                            }
                          : {
                              ...values(data, ["amount"], ["rollover"]),
                              period,
                              frequency,
                            },
                        editingBudget ? "PUT" : "POST",
                      );
                      setEditingBudget(null);
                    },
                    editingBudget ? "Budget updated." : "Budget saved.",
                  )
                }
              >
                {editingBudget && (
                  <p className="finance-note">
                    {editingBudget.categoryName ||
                      categoryName(editingBudget.category)}{" "}
                    · {budgetPeriodLabel(period)} · {editingBudget.currency}.
                    This edits the saved amount and carry-forward setting for
                    this period.
                  </p>
                )}
              </Form>
              <section className="card finance-section">
                <h2>Category budgets</h2>
                {!budgets?.rows.length ? (
                  <p className="finance-empty">
                    No budgets yet. Choose a category and set its planned amount
                    above.
                  </p>
                ) : (
                  <div className="table-scroll">
                    <table>
                      <caption className="finance-sr">Category budgets</caption>
                      <thead>
                        <tr>
                          {[
                            "Category",
                            "Currency",
                            "Planned",
                            "Rollover",
                            "Available",
                            "Spent",
                            "Remaining",
                            "Carry forward",
                            "Actions",
                          ].map((label) => (
                            <th scope="col" key={label}>
                              {label}
                            </th>
                          ))}
                        </tr>
                      </thead>
                      <tbody>
                        {budgets.rows.map((row) => (
                          <tr key={row.id}>
                            <th scope="row">
                              {row.categoryName || categoryName(row.category)}
                            </th>
                            <td>{row.currency}</td>
                            {[
                              row.planned,
                              row.rollover,
                              row.available,
                              row.spent,
                              row.remaining,
                            ].map((value, index) => (
                              <td key={index} className="amount">
                                {money(value, row.currency)}
                              </td>
                            ))}
                            <td>{row.rolloverEnabled ? "On" : "Off"}</td>
                            <td className="budget-actions">
                              <Button
                                variant="ghost"
                                disabled={busy}
                                onClick={() =>
                                  remove(
                                    `${row.categoryName} budget`,
                                    `/planning/budgets/${pathId(row.id)}`,
                                  )
                                }
                              >
                                Delete
                              </Button>
                              <Button
                                variant="outline"
                                size="sm"
                                disabled={busy}
                                aria-label={`Edit ${row.categoryName || categoryName(row.category)} budget`}
                                onClick={() => {
                                  setEditingBudget(row);
                                  requestAnimationFrame(() =>
                                    document
                                      .getElementById("budget-form")
                                      ?.scrollIntoView({
                                        behavior: "smooth",
                                        block: "start",
                                      }),
                                  );
                                }}
                              >
                                Edit
                              </Button>
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                )}
              </section>
              <Table
                title="Unbudgeted spending"
                rows={(budgets?.unbudgeted ?? []).map((row) => ({
                  ...row,
                  category: categoryName(row.category),
                }))}
              />
              <Table
                title="Budget history · USD"
                rows={(budgets?.history ?? [])
                  .filter((row) => row.currency === "USD")
                  .map((row) => ({
                    period: budgetPeriodLabel(String(row.period)),
                    currency: row.currency,
                    planned: row.planned,
                    spent: row.spent,
                  }))}
              />
            </>
          )}
          {view === "Savings goals" && (
            <>
              <Form
                key={editingGoal?.id ?? "new-goal"}
                title={
                  editingGoal ? "Edit savings goal" : "Create a savings goal"
                }
                fields={[
                  {
                    name: "name",
                    label: "Goal name",
                    value: editingGoal?.name,
                  },
                  amount("target", "Target amount", editingGoal?.target),
                  { ...currencyField, value: editingGoal?.currency ?? "USD" },
                  {
                    name: "targetDate",
                    label: "Target date",
                    type: "date",
                    value: editingGoal?.targetDate,
                  },
                ]}
                submit={editingGoal ? "Save goal changes" : "Create goal"}
                busy={busy}
                onSubmit={(data, form) =>
                  act(async () => {
                    await save(
                      editingGoal
                        ? `/planning/goals/${editingGoal.id}`
                        : "/planning/goals",
                      values(data, ["target"]),
                      editingGoal ? "PUT" : "POST",
                    );
                    setEditingGoal(null);
                    form.reset();
                  })
                }
              />
              {!goals.length && (
                <p className="finance-empty">
                  No savings goals yet. Give your next milestone a name above.
                </p>
              )}
              <div className="finance-grid">
                {goals.map((goal) => (
                  <section className="card finance-section" key={goal.id}>
                    <div className="finance-title">
                      <h2>{goal.name}</h2>
                      <Button
                        variant="outline"
                        disabled={busy}
                        onClick={() => setEditingGoal(goal)}
                      >
                        Edit goal
                      </Button>
                      <Button
                        variant="ghost"
                        disabled={busy}
                        onClick={() =>
                          remove(
                            goal.name,
                            `/planning/goals/${pathId(goal.id)}`,
                          )
                        }
                      >
                        Delete goal
                      </Button>
                    </div>
                    <p className="finance-value">
                      {money(goal.allocated, goal.currency)}{" "}
                      <small>
                        of {money(goal.target, goal.currency)} · {goal.currency}
                      </small>
                    </p>
                    <p>{percentage(String(goal.progressPercent))} funded</p>
                    <progress
                      max="100"
                      value={Decimal.max(
                        0,
                        Decimal.min(100, goal.progressPercent),
                      ).toNumber()}
                      aria-label={`${goal.name} funding progress`}
                    />
                    <dl className="finance-facts">
                      <dt>Target date</dt>
                      <dd>{goal.targetDate ?? "Not set"}</dd>
                      <dt>Needed each month</dt>
                      <dd>
                        {goal.requiredMonthly == null
                          ? "Not available"
                          : money(goal.requiredMonthly, goal.currency)}
                      </dd>
                      <dt>Estimated completion</dt>
                      <dd>{goal.estimatedCompletion ?? "Not available"}</dd>
                    </dl>
                    {goal.fundingShortfall && (
                      <p className="banner error">
                        Allocated funds exceed currently available funding.
                        Review your accounts.
                      </p>
                    )}
                    <h3>Account allocations</h3>
                    {!goal.allocations.length && (
                      <p className="finance-empty">No funds allocated yet.</p>
                    )}
                    {goal.allocations.map((allocation) => (
                      <div className="finance-allocation" key={allocation.id}>
                        <span>
                          {allocation.accountName}
                          <strong>
                            {money(allocation.amount, goal.currency)}
                          </strong>
                        </span>
                        <Button
                          variant="ghost"
                          disabled={busy}
                          onClick={() =>
                            remove(
                              `allocation from ${allocation.accountName}`,
                              `/planning/goals/${pathId(goal.id)}/allocations/${pathId(allocation.id)}`,
                            )
                          }
                        >
                          Remove
                        </Button>
                      </div>
                    ))}
                    <Form
                      title={`Set allocation for ${goal.name}`}
                      fields={[
                        {
                          name: "accountId",
                          label: "Funding account",
                          options: [
                            { value: "", label: "Choose an account" },
                            ...accountOptions(goal.currency).filter((option) =>
                              accounts.some(
                                (a) =>
                                  a.id === option.value &&
                                  ["CHECKING", "SAVINGS", "CASH"].includes(
                                    a.type,
                                  ),
                              ),
                            ),
                          ],
                        },
                        amount("amount", `Total allocation (${goal.currency})`),
                      ]}
                      submit="Set allocation"
                      busy={busy}
                      onSubmit={(data) =>
                        act(() =>
                          save(
                            `/planning/goals/${pathId(goal.id)}/allocations`,
                            values(data, ["amount"]),
                          ),
                        )
                      }
                    >
                      <p className="subtle">
                        Replaces this account’s allocation, rather than adding
                        to it. Funds stay in the account.
                      </p>
                    </Form>
                  </section>
                ))}
              </div>
            </>
          )}
          {view === "Debt" && (
            <>
              {!debts.length && (
                <p className="finance-empty">
                  No debt accounts found. Add a liability account in Accounts to
                  start planning.
                </p>
              )}
              <div className="finance-grid">
                {debts.map((debt) => (
                  <section
                    className={
                      "card finance-section " +
                      (new Decimal(debt.balance).gt(0)
                        ? "liability-owed"
                        : "liability-clear")
                    }
                    key={debt.accountId}
                  >
                    <h2>{debt.name}</h2>
                    <p className="finance-value">
                      {money(debt.balance, debt.currency)}{" "}
                      <small>Amount owed · {debt.currency}</small>
                    </p>
                    <p className="subtle">
                      Utilization:{" "}
                      {debt.utilization == null
                        ? "Not available"
                        : percentage(String(debt.utilization))}
                    </p>
                    {debt.detailsConfigured === false && (
                      <p className="tiny">
                        Set this account’s APR and minimum payment before
                        projecting payoff. No interest rate is inferred from the
                        balance.
                      </p>
                    )}
                    <Form
                      title="Payment details"
                      fields={[
                        { ...amount("apr", "APR (%)", debt.apr), max: "1000" },
                        amount(
                          "minimumPayment",
                          `Minimum payment (${debt.currency})`,
                          debt.minimumPayment,
                        ),
                        {
                          name: "dueDay",
                          label: "Due day of month",
                          type: "number",
                          min: "1",
                          max: "31",
                          step: "1",
                          value: debt.dueDay,
                        },
                        amount(
                          "creditLimit",
                          `Credit limit (${debt.currency})`,
                          debt.creditLimit,
                          true,
                        ),
                      ]}
                      submit="Save debt details"
                      busy={busy}
                      onSubmit={(data) =>
                        act(() =>
                          save(
                            `/planning/debts/${pathId(debt.accountId)}`,
                            {
                              ...values(data, [
                                "apr",
                                "minimumPayment",
                                "creditLimit",
                              ]),
                              dueDay: Number(data.get("dueDay")),
                            },
                            "PUT",
                          ),
                        )
                      }
                    />
                    <Table
                      title={`${debt.name} balance history`}
                      rows={(debt.history ?? []).map((row) => ({
                        ...row,
                        currency: debt.currency,
                      }))}
                    />
                  </section>
                ))}
              </div>
              <Form
                title="Explore a payoff plan"
                fields={[
                  {
                    name: "strategy",
                    label: "Strategy",
                    options: [
                      {
                        value: "AVALANCHE",
                        label: "Avalanche · highest APR first",
                      },
                      {
                        value: "SNOWBALL",
                        label: "Snowball · smallest balance first",
                      },
                    ],
                  },
                  amount("extraPayment", "Extra monthly payment", "0"),
                  currencyField,
                ]}
                submit="Calculate payoff"
                busy={busy}
                onSubmit={(data) =>
                  act(async () => {
                    setProjection(null);
                    const body = values(data, ["extraPayment"]);
                    const result = await api<Projection>(
                      "/planning/debts/project",
                      { method: "POST", body: JSON.stringify(body) },
                    );
                    setProjection({ result, currency: String(body.currency) });
                  }, "Payoff projection updated.")
                }
              />
              {projection && (
                <section className="card finance-section">
                  <h2>Payoff projection · {projection.currency}</h2>
                  <dl className="finance-facts">
                    <dt>Payoff date</dt>
                    <dd>{projection.result.payoffDate ?? "Not reached"}</dd>
                    <dt>Months</dt>
                    <dd>{projection.result.months}</dd>
                    <dt>Total interest</dt>
                    <dd>
                      {money(
                        projection.result.totalInterest,
                        projection.currency,
                      )}
                    </dd>
                    <dt>Total paid</dt>
                    <dd>
                      {money(projection.result.totalPaid, projection.currency)}
                    </dd>
                    <dt>Fully paid off</dt>
                    <dd>{projection.result.paidOff ? "Yes" : "No"}</dd>
                  </dl>
                  <h3>Assumptions</h3>
                  <p className="finance-assumptions">
                    {Array.isArray(projection.result.assumptions)
                      ? projection.result.assumptions.map(display).join("\n")
                      : display(projection.result.assumptions)}
                  </p>
                  <Table
                    title="Debt payoff breakdown"
                    rows={(projection.result.debts ?? []).map((row) => ({
                      ...row,
                      currency: projection.currency,
                    }))}
                  />
                </section>
              )}
            </>
          )}
          {view === "Bills" && (
            <>
              <section className="card finance-section">
                <h2>Find recurring charges</h2>
                <p className="finance-note">
                  Detection finds candidates in your ledger. Review uncertain
                  charges before marking them active.
                </p>
                <Button
                  disabled={busy}
                  onClick={() =>
                    void act(
                      () => api("/recurring/detect", { method: "POST" }),
                      "Recurring-charge detection completed.",
                    )
                  }
                >
                  Detect recurring charges
                </Button>
              </section>
              <Form
                key={editingBill?.id ?? "new"}
                title={
                  editingBill
                    ? `Edit ${editingBill.merchant}`
                    : "Add a bill or subscription"
                }
                fields={billFields}
                submit={editingBill ? "Save changes" : "Add recurring charge"}
                busy={busy}
                onSubmit={(data, form) =>
                  act(async () => {
                    const body = values(data, ["amount"], ["isSubscription"]);
                    if (body.accountId === "__none__") body.accountId = null;
                    await save(
                      editingBill
                        ? `/recurring/${pathId(editingBill.id)}`
                        : "/recurring",
                      body,
                      editingBill ? "PUT" : "POST",
                    );
                    setEditingBill(null);
                    form.reset();
                  })
                }
              >
                {editingBill && (
                  <Button
                    type="button"
                    variant="outline"
                    onClick={() => setEditingBill(null)}
                  >
                    Cancel editing
                  </Button>
                )}
              </Form>
              {!bills.length && (
                <p className="finance-empty">
                  No recurring charges yet. Add one manually or detect
                  candidates above.
                </p>
              )}
              <label className="checkbox-label">
                <input
                  type="checkbox"
                  checked={showPastBills}
                  onChange={(e) => setShowPastBills(e.target.checked)}
                />{" "}
                Show ended, dismissed and old suggestions (
                {
                  bills.filter(
                    (b) =>
                      ["CANCELED", "DISMISSED"].includes(b.status) ||
                      (b.status === "UNCERTAIN" && b.activity !== "RECENT"),
                  ).length
                }
                )
              </label>
              <div className="bills-grid">
                {bills
                  .filter(
                    (b) =>
                      showPastBills ||
                      !(
                        ["CANCELED", "DISMISSED"].includes(b.status) ||
                        (b.status === "UNCERTAIN" && b.activity !== "RECENT")
                      ),
                  )
                  .map((bill) => (
                    <section className="card bill-card" key={bill.id}>
                      <div className="finance-title">
                        <h2>{bill.merchant}</h2>
                        <span className="source-badge">
                          {bill.status === "CANCELED"
                            ? "ENDED"
                            : bill.status === "UNCERTAIN"
                              ? "SUGGESTED"
                              : bill.status}
                        </span>
                      </div>
                      <p className="bill-amount">
                        {money(bill.amount, bill.currency)}{" "}
                        <small>· {bill.frequency.toLowerCase()}</small>
                      </p>
                      <p className="tiny">
                        Next expected: {bill.nextDate} · Last observed:{" "}
                        {bill.lastObservedOn ?? "None"}
                      </p>
                      {bill.activity === "STALE" && (
                        <p className="bill-warning">
                          No payment observed within {bill.recencyDays} days.
                          Review activity; this does not mean canceled.
                        </p>
                      )}
                      {bill.activity === "FUTURE_OBSERVATION" && (
                        <p className="bill-warning">
                          A payment is future-dated. Review the imported date.
                        </p>
                      )}
                      {bill.status === "ACTIVE" &&
                        bill.nextDate <
                          new Date().toISOString().slice(0, 10) && (
                          <p className="tiny">
                            Planned date has passed. Check payments and update
                            the schedule if needed.
                          </p>
                        )}
                      <ul
                        className="bill-payments"
                        aria-label={`${bill.merchant} recent payments`}
                      >
                        {bill.priceHistory
                          .slice(-3)
                          .reverse()
                          .map((row) => (
                            <li key={String(row.transactionId)}>
                              <span>{String(row.date)}</span>
                              <span>
                                {money(String(row.amount), bill.currency)}
                              </span>
                            </li>
                          ))}
                      </ul>
                      {!bill.priceHistory.length && (
                        <p className="tiny">No observed payments yet.</p>
                      )}
                      <div className="button-row">
                        <Button
                          variant="outline"
                          size="sm"
                          disabled={busy}
                          onClick={() => setEditingBill(bill)}
                        >
                          Edit charge
                        </Button>
                        {["ACTIVE", "UNCERTAIN"].includes(bill.status) && (
                          <Button
                            variant="outline"
                            size="sm"
                            disabled={busy}
                            onClick={() =>
                              void act(
                                () =>
                                  api(`/recurring/${pathId(bill.id)}/review`, {
                                    method: "POST",
                                    body: JSON.stringify({
                                      action:
                                        bill.status === "UNCERTAIN"
                                          ? "DISMISS"
                                          : "END",
                                    }),
                                  }),
                                bill.status === "UNCERTAIN"
                                  ? "Suggestion dismissed. Transactions are retained; this merchant will not be suggested again on this account."
                                  : "Charge marked ended. Transactions are retained.",
                              )
                            }
                          >
                            {bill.status === "UNCERTAIN"
                              ? "Dismiss suggestion"
                              : "Mark ended"}
                          </Button>
                        )}
                      </div>
                      <details className="bill-details">
                        <summary>
                          Details and all {bill.priceHistory.length} payments
                        </summary>
                        <p className="tiny">
                          {bill.isSubscription
                            ? "Subscription"
                            : "Recurring bill"}{" "}
                          · Monthly equivalent{" "}
                          {money(bill.monthlyCost, bill.currency)} · Annual
                          equivalent {money(bill.annualCost, bill.currency)}
                        </p>
                        {bill.priceHistory.length > 0 &&
                          new Decimal(
                            String(
                              bill.priceHistory[bill.priceHistory.length - 1]
                                .amount,
                            ),
                          ).cmp(bill.amount) !== 0 && (
                            <p className="tiny">
                              The latest payment differs from the planned
                              amount. Review before changing the plan.
                            </p>
                          )}
                        <Table
                          title={`${bill.merchant} price history`}
                          rows={bill.priceHistory.map((row) => ({
                            ...row,
                            currency: bill.currency,
                          }))}
                        />
                      </details>
                    </section>
                  ))}
              </div>
              <Table title="Bill calendar · selected dates" rows={calendar} />
            </>
          )}
          {view === "Insights" && insights && (
            <>
              <GroceryCharts
                history={insights.groceries.history}
                month={insights.groceries.currentFrom.slice(0, 7)}
              />
              <Table
                title="Spending by category"
                rows={insights.byCategory.map((row) => ({
                  ...row,
                  category: categoryName(String(row.category)),
                }))}
              />
              <Table title="Spending by merchant" rows={insights.byMerchant} />
              <Table
                title="Monthly income and spending"
                rows={insights.monthly}
              />
              <div className="finance-grid">
                <Table
                  title="Groceries · current period"
                  rows={insights.groceries.current}
                />
                <Table
                  title="Groceries · previous period"
                  rows={insights.groceries.previous}
                />
              </div>
              <Table
                title="Grocery merchant breakdown"
                rows={insights.groceries.merchants}
              />
              <Table
                title="Grocery history"
                rows={insights.groceries.history}
              />
              <Table
                title="Grocery monthly averages · 3, 6 and 12 months"
                rows={insights.groceries.averages}
              />
            </>
          )}
          {view === "Settings" && (
            <>
              <Form
                title="Change household password"
                fields={[
                  {
                    name: "currentPassword",
                    label: "Current password",
                    type: "password",
                    autoComplete: "current-password",
                  },
                  {
                    name: "newPassword",
                    label: "New password",
                    type: "password",
                    autoComplete: "new-password",
                  },
                  {
                    name: "confirmPassword",
                    label: "Confirm new password",
                    type: "password",
                    autoComplete: "new-password",
                  },
                ]}
                submit="Change password and sign out"
                busy={busy}
                onSubmit={(data, form) =>
                  act(async () => {
                    if (data.get("newPassword") !== data.get("confirmPassword"))
                      throw new Error("The new passwords do not match.");
                    await save("/settings/password", {
                      currentPassword: data.get("currentPassword"),
                      newPassword: data.get("newPassword"),
                    });
                    form.reset();
                    await onSignedOut();
                  }, "Password changed. Please sign in again.")
                }
              />
              <Form
                title="Rotate provider-token data key"
                fields={[
                  {
                    name: "confirmed",
                    label: "Rotate the key protecting stored provider tokens",
                    type: "checkbox",
                  },
                ]}
                submit="Rotate token key"
                busy={busy}
                onSubmit={(data) =>
                  act(async () => {
                    if (!data.has("confirmed"))
                      throw new Error(
                        "Select the confirmation to rotate the token key.",
                      );
                    const result = await api<{ rotatedConnections: number }>(
                      "/settings/token-key/rotate",
                      { method: "POST" },
                    );
                    setSuccess(
                      `Token key rotated for ${result.rotatedConnections} connections.`,
                    );
                  }, "")
                }
              >
                <p className="subtle">
                  Re-encrypts stored provider connections without exposing their
                  tokens. The protected root key stays unchanged; keep it with
                  your recovery material.
                </p>
              </Form>
              <Form
                title="Add a category or subcategory"
                fields={[
                  { name: "name", label: "Category name" },
                  {
                    name: "parentId",
                    label: "Parent category",
                    optional: true,
                    options: [
                      { value: "", label: "No parent" },
                      ...categories.map((c) => ({
                        value: c.id,
                        label: c.name,
                      })),
                    ],
                  },
                ]}
                submit="Add category"
                busy={busy}
                onSubmit={(data, form) =>
                  act(async () => {
                    await save("/categories", {
                      id: "custom-" + crypto.randomUUID(),
                      name: String(data.get("name")).trim(),
                      parentId: data.get("parentId") || null,
                    });
                    form.reset();
                  }, "Category added.")
                }
              />
              <h2 className="finance-group-title">Account metadata</h2>
              {!accounts.length && (
                <p className="finance-empty">
                  No accounts to edit. Create an account from Accounts first.
                </p>
              )}
              <div className="finance-grid">
                {accounts.map((account) => (
                  <Form
                    key={`${account.id}-${account.name}-${account.institution}-${account.owner_label}-${account.included}`}
                    title={`${account.name} · ${account.currency}${account.archived ? " · archived" : ""}`}
                    fields={[
                      {
                        name: "name",
                        label: "Account name",
                        value: account.name,
                      },
                      {
                        name: "institution",
                        label: "Institution",
                        value: account.institution,
                        optional: true,
                      },
                      {
                        name: "ownerLabel",
                        label: "Owner label",
                        value: account.owner_label,
                        optional: true,
                      },
                      {
                        name: "included",
                        label: "Include in household totals",
                        type: "checkbox",
                        value: account.included,
                      },
                    ]}
                    submit="Save account metadata"
                    busy={busy}
                    onSubmit={(data) =>
                      act(() =>
                        save(
                          `/planning/accounts/${pathId(account.id)}`,
                          {
                            name: String(data.get("name")).trim(),
                            institution: String(
                              data.get("institution") ?? "",
                            ).trim(),
                            ownerLabel: String(
                              data.get("ownerLabel") ?? "",
                            ).trim(),
                            included: data.has("included"),
                          },
                          "PUT",
                        ),
                      )
                    }
                  />
                ))}
              </div>
            </>
          )}
        </>
      ) : null}
    </div>
  );
}
