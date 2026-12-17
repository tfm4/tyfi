import React, {
  useCallback,
  useEffect,
  useRef,
  useState,
  type FormEvent,
} from "react";
import Decimal from "decimal.js";
import { createRoot } from "react-dom/client";
import {
  AreaChart,
  Area,
  CartesianGrid,
  XAxis,
  YAxis,
  Tooltip,
  ResponsiveContainer,
  BarChart,
  Bar,
} from "recharts";
import {
  ArrowDownLeft,
  ArrowUpRight,
  ArrowRight,
  LayoutDashboard,
  Landmark,
  ArrowLeftRight,
  Plug,
  ShieldCheck,
  LogOut,
  Plus,
  RefreshCw,
  Upload,
  Download,
  Wallet,
  Search,
  Check,
  Flame,
  ChevronRight,
  AlertCircle,
  Target,
  CreditCard,
  CalendarDays,
  ChartNoAxesCombined,
  Settings,
} from "lucide-react";
import { Button } from "./components/ui/button";
import {
  api,
  ApiError,
  login,
  type Account,
  type Transaction,
  type Connection,
  type Dashboard,
} from "./api";
import { money, coordinate, percentage } from "./money";
import "./styles.css";
import { Review } from "./Review";
import { Customize } from "./Customize";
import { DashboardLayout } from "./DashboardLayout";
import { viewFeature, type Preferences } from "./workspace";
import { decimalInput } from "./decimal-input";
import { AdvancedPages } from "./AdvancedPages";
import { InvestmentPages } from "./InvestmentPages";
import { PlanningWidgets } from "./PlanningWidgets";
import { FinancePages, type FinanceView } from "./FinancePages";
import { LedgerEditor } from "./LedgerEditor";
import { CategoryCorrection } from "./CategoryCorrection";
import { ImportTools } from "./ImportTools";
import { PlaidConnections } from "./PlaidConnections";
import { SessionCountdown } from "./SessionCountdown";
import { MappedTransactionImport } from "./MappedTransactionImport";
type Category = { id: string; name: string };
type View =
  | "Overview"
  | "Accounts"
  | "Transactions"
  | "Connections"
  | "Data & reports"
  | "Reports"
  | "Forecast"
  | "Anomalies"
  | "Investments"
  | "Retirement"
  | FinanceView;
const date = (value: string | null) =>
  value
    ? new Date(value).toLocaleString(undefined, {
        dateStyle: "medium",
        timeStyle: "short",
      })
    : "Never synchronized";
const label = (text: string) => text.replaceAll("_", " ").replaceAll("-", " ");
function Login({ onLogin }: { onLogin: () => void }) {
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setBusy(true);
    setError("");
    const data = new FormData(e.currentTarget);
    try {
      await login(String(data.get("username")), String(data.get("password")));
      onLogin();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <main className="login-shell">
      <div className="login-story">
        <div className="brand">
          <span className="brand-icon">
            <Flame />
          </span>{" "}
          tyfi<span className="brand-period">.</span>
        </div>
        <span className="eyebrow">A CLEARER PICTURE, CLOSER TO HOME</span>
        <h1>
          Your money.
          <br />
          Your home.
          <br />
          <em>Your peace of mind.</em>
        </h1>
        <p>
          A quiet place to bring your household finances together. Stored on
          your computer, always yours.
        </p>
        <div className="local-seal">
          <ShieldCheck size={18} /> Local storage. Shared perspective.
        </div>
      </div>
      <section className="login-card">
        <span className="eyebrow">WELCOME HOME</span>
        <h2>Sign in to your household</h2>
        <p>One shared view of the things you’re building.</p>
        <form onSubmit={submit}>
          <label>
            Username
            <input
              name="username"
              autoComplete="username"
              defaultValue="household"
              required
            />
          </label>
          <label>
            Password
            <input
              name="password"
              type="password"
              autoComplete="current-password"
              required
            />
          </label>
          {error && (
            <p role="alert" className="error">
              {error}
            </p>
          )}
          <Button disabled={busy}>
            {busy ? "Signing in…" : "Open my dashboard"}
            <ArrowRight size={16} />
          </Button>
        </form>
        <small>
          <ShieldCheck size={14} /> Your credentials stay on this computer.
        </small>
      </section>
    </main>
  );
}
function App() {
  const [authenticated, setAuthenticated] = useState<boolean | null>(null);
  const [preferences, setPreferences] = useState<Preferences | null>(null);
  const [view, setView] = useState<View>("Overview");

  useEffect(() => {
    const expired = () => setAuthenticated(false);
    window.addEventListener("tyfi-session-expired", expired);
    return () => window.removeEventListener("tyfi-session-expired", expired);
  }, []);
  const [accounts, setAccounts] = useState<Account[]>([]),
    [transactions, setTransactions] = useState<Transaction[]>([]),
    [connections, setConnections] = useState<Connection[]>([]),
    [categories, setCategories] = useState<Category[]>([]),
    [dashboard, setDashboard] = useState<Dashboard | null>(null);
  const [error, setError] = useState(""),
    [notice, setNotice] = useState(""),
    [busy, setBusy] = useState(false),
    [search, setSearch] = useState(""),
    [dialog, setDialog] = useState<"account" | "transaction" | null>(null);
  const [editing, setEditing] = useState<Transaction | null>(null);
  const createRequest = useRef<{ id: string; body?: string } | null>(null);
  const [manualKind, setManualKind] = useState("EXPENSE");
  const [categoryCorrection, setCategoryCorrection] = useState<{
    transaction: Transaction;
    category: string;
  } | null>(null);
  const [filters, setFilters] = useState({
    from: "",
    to: "",
    accountId: "",
    category: "",
    currency: "",
    state: "",
    tag: "",
  });
  const [uncategorizedCount, setUncategorizedCount] = useState(0);
  const [ledgerOffset, setLedgerOffset] = useState(0);
  const [ledgerPage, setLedgerPage] = useState<{
    query: string;
    rows?: Transaction[];
    error?: string;
  } | null>(null);
  const [ledgerRefresh, setLedgerRefresh] = useState(0);
  const [viewRefresh, setViewRefresh] = useState(0);
  const [readFailures, setReadFailures] = useState<string[]>([]);
  const [accountsLoaded, setAccountsLoaded] = useState(false);
  const ledgerQuery = new URLSearchParams({
    search,
    offset: String(ledgerOffset),
    ...Object.fromEntries(Object.entries(filters).filter(([, value]) => value)),
  }).toString();
  const currentPage = ledgerPage?.query === ledgerQuery ? ledgerPage : null;
  useEffect(() => {
    if (!authenticated || view !== "Transactions") return;
    let active = true;
    const timer = setTimeout(() => {
      api<Transaction[]>("/transactions?" + ledgerQuery, { background: true })
        .then((rows) => {
          if (active) setLedgerPage({ query: ledgerQuery, rows });
        })
        .catch((e) => {
          if (active)
            setLedgerPage((page) => ({
              query: ledgerQuery,
              rows: page?.query === ledgerQuery ? page.rows : undefined,
              error: (e as Error).message,
            }));
        });
    }, 200);
    return () => {
      active = false;
      clearTimeout(timer);
    };
  }, [authenticated, view, ledgerQuery, ledgerRefresh]);
  const reloadTicket = useRef(0);
  const reload = useCallback(async (background = false) => {
    const ticket = ++reloadTicket.current;
    const options = { background };
    const failures: string[] = [];
    async function read<T>(
      label: string,
      path: string,
      apply: (data: T) => void,
    ) {
      try {
        const data = await api<T>(path, options);
        if (ticket === reloadTicket.current) apply(data);
      } catch {
        failures.push(label);
      }
    }
    await Promise.all([
      read<Account[]>("accounts", "/accounts", (data) => {
        setAccounts(data);
        setAccountsLoaded(true);
      }),
      read<Transaction[]>(
        "recent transactions",
        "/transactions",
        setTransactions,
      ),
      read<Connection[]>("connections", "/connections", setConnections),
      read<Dashboard>("overview", "/dashboard", setDashboard),
      read<Category[]>("categories", "/categories", setCategories),
      read<Preferences>("workspace preferences", "/workspace", setPreferences),
      read<{ count: number }>(
        "uncategorized count",
        "/transactions/uncategorized-count",
        ({ count }) => setUncategorizedCount(count),
      ),
    ]);
    if (ticket !== reloadTicket.current) return;
    setReadFailures(failures);
    setLedgerRefresh((n) => n + 1);
  }, []);
  useEffect(() => {
    api("/session")
      .then(() => setAuthenticated(true))
      .catch((e) => {
        setAuthenticated(false);
        if (!(e instanceof ApiError && e.status === 401))
          setError("Start the local server to access your household.");
      });
  }, []);
  useEffect(() => {
    if (!authenticated) return;
    void reload();
    return () => {
      reloadTicket.current++;
      setPreferences(null);
      setAccounts([]);
      setAccountsLoaded(false);
      setTransactions([]);
      setConnections([]);
      setCategories([]);
      setDashboard(null);
      setLedgerPage(null);
      setUncategorizedCount(0);
      setReadFailures([]);
      setDialog(null);
      setEditing(null);
      setCategoryCorrection(null);
    };
  }, [authenticated, reload]);
  useEffect(() => {
    if (!authenticated) return;
    const refresh = () => {
      if (document.visibilityState === "visible") void reload(true);
    };
    const timer = setInterval(refresh, 30000);
    window.addEventListener("focus", refresh);
    return () => {
      clearInterval(timer);
      window.removeEventListener("focus", refresh);
    };
  }, [authenticated, reload]);
  async function action(work: () => Promise<unknown>, message: string) {
    setBusy(true);
    setError("");
    setNotice("");
    try {
      await work();
      setNotice(message);
      await reload();
      return true;
    } catch (e) {
      setError((e as Error).message);
      if (e instanceof ApiError && e.status === 401) setAuthenticated(false);
      return false;
    } finally {
      setBusy(false);
    }
  }
  async function refreshView() {
    setBusy(true);
    setNotice("");
    setError("");
    setViewRefresh((value) => value + 1);
    try {
      await reload();
    } finally {
      setBusy(false);
    }
  }
  useEffect(() => {
    if (
      preferences &&
      viewFeature[view] &&
      !preferences.features.includes(viewFeature[view])
    )
      setView("Overview");
  }, [preferences, view]);
  if (authenticated === null)
    return <div className="loading">Opening your household…</div>;
  if (!authenticated)
    return (
      <>
        <Login onLogin={() => setAuthenticated(true)} />
        {error && (
          <p className="connection-error" role="alert">
            {error}
          </p>
        )}
      </>
    );
  const nav = [
    { name: "Overview", icon: LayoutDashboard },
    { name: "Accounts", icon: Landmark },
    { name: "Transactions", icon: ArrowLeftRight },
    { name: "Budgets", icon: Wallet },
    { name: "Savings goals", icon: Target },
    { name: "Debt", icon: CreditCard },
    { name: "Bills", icon: CalendarDays },
    { name: "Insights", icon: ChartNoAxesCombined },
    { name: "Investments", icon: ChartNoAxesCombined },
    { name: "Retirement", icon: Target },
    { name: "Connections", icon: Plug },
    { name: "Reports", icon: Download },
    { name: "Forecast", icon: ChartNoAxesCombined },
    { name: "Anomalies", icon: AlertCircle },
    { name: "Settings", icon: Settings },
    { name: "Data & reports", icon: Download },
  ] as const;
  const completeHistory =
    dashboard?.history.filter((p) => p.complete !== false) ?? [];
  const activeAccounts = accounts.filter((a) => !a.archived);
  function openCreate(kind: "account" | "transaction") {
    createRequest.current = { id: crypto.randomUUID() };
    setManualKind("EXPENSE");
    setDialog(kind);
  }

  async function create(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const request = createRequest.current;
    if (!request || !dialog || busy) return;
    const data = Object.fromEntries(new FormData(e.currentTarget).entries());
    await action(
      async () => {
        const body = JSON.stringify(
          dialog === "account"
            ? {
                ...data,
                currency: "USD",
                balance: decimalInput(String(data.balance)),
                included: true,
                requestId: request.id,
              }
            : {
                ...data,
                amount: decimalInput(String(data.amount)),
                externalId: request.id,
              },
        );
        if (request.body && request.body !== body)
          throw new Error(
            "The previous save may have gone through. Retry with the original values and check your records before entering a new one.",
          );
        request.body = body;
        try {
          await api(dialog === "account" ? "/accounts" : "/transactions", {
            method: "POST",
            body,
          });
        } catch (error) {
          if (error instanceof ApiError && error.status < 500)
            request.body = undefined;
          throw error;
        }
        setDialog(null);
      },
      dialog === "account" ? "Account added." : "Transaction recorded.",
    );
  }
  return (
    <div className="app-shell">
      <aside className="sidebar">
        <div className="brand">
          <span className="brand-icon">
            <Flame size={23} />
          </span>{" "}
          tyfi<span className="brand-period">.</span>
        </div>
        <div className="household-label">
          <span className="avatar">H</span>
          <div>
            Our household<small>Personal workspace</small>
          </div>
          <ChevronRight size={15} />
        </div>
        <div className="nav-label">YOUR FINANCES</div>
        <nav>
          {nav
            .filter(
              (n) =>
                !viewFeature[n.name] ||
                preferences?.features.includes(viewFeature[n.name]),
            )
            .map((n) => (
              <button
                key={n.name}
                aria-label={n.name}
                className={view === n.name ? "nav-active" : ""}
                onClick={() => setView(n.name)}
              >
                <n.icon size={18} />
                {n.name}
                {n.name === "Connections" && (
                  <span className="nav-count">{connections.length}</span>
                )}
              </button>
            ))}
        </nav>
        <div className="sidebar-bottom">
          <div className="privacy-note">
            <ShieldCheck size={20} />
            <strong>Right where it belongs.</strong>
            <p>Your financial life stays on your computer.</p>
            <span>
              <i /> Local & private
            </span>
          </div>
          <button
            className="logout"
            onClick={() =>
              void action(async () => {
                await api("/logout", { method: "POST" });
                setAuthenticated(false);
              }, "")
            }
          >
            <LogOut size={17} /> Sign out
          </button>
        </div>
      </aside>
      <div className="main-shell">
        <header className="topbar">
          <span>
            Our household <ChevronRight size={14} /> <strong>{view}</strong>
          </span>
          <div>
            <SessionCountdown />
            <span className="local-chip">
              <i /> Local workspace
            </span>
            <span className="avatar">H</span>
          </div>
        </header>
        <main className="content">
          <div className="page-heading">
            <div>
              <span className="eyebrow">YOUR MONEY, IN PERSPECTIVE</span>
              <h1>
                {view === "Overview"
                  ? "A little clarity for your everyday."
                  : view}
              </h1>
              <p>
                {view === "Overview"
                  ? "Everything you have. Everything you’re working toward."
                  : view === "Accounts"
                    ? "Your balances, in one place. Original currencies, always preserved."
                    : view === "Transactions"
                      ? "Follow the details behind your financial picture."
                      : view === "Investments"
                        ? "Track positions and contributions while keeping balances authoritative."
                        : view === "Retirement"
                          ? "Explore your future with assumptions you can see and change."
                          : view === "Settings"
                            ? "Make Tyfi fit your household and keep your workspace secure."
                            : view === "Connections"
                              ? "See where your data comes from and when it was last updated."
                              : "Your history belongs to you. Take it with you whenever you need."}
              </p>
            </div>
            <Button
              variant="outline"
              disabled={busy}
              onClick={() => void refreshView()}
            >
              <RefreshCw size={15} className={busy ? "spin" : ""} /> Refresh
              view
            </Button>
          </div>
          {error && (
            <div className="banner error" role="alert">
              <AlertCircle size={17} />
              {error}
            </div>
          )}
          {notice && (
            <div className="banner success" role="status">
              <Check size={16} />
              {notice}
            </div>
          )}
          {readFailures.length > 0 && (
            <div className="banner error" role="alert">
              Could not load {readFailures.join(", ")}. Previously loaded values
              may be out of date.
            </div>
          )}
          <div hidden={view !== "Connections"}>
            <PlaidConnections
              connections={connections}
              refresh={viewRefresh}
              onChanged={reload}
              onManualSetup={() => setView("Data & reports")}
            />
          </div>
          {preferences && !preferences.configured && (
            <Customize initial value={preferences} onSaved={setPreferences} />
          )}
          {view === "Settings" && preferences?.configured && (
            <Customize
              key={preferences.revision}
              value={preferences}
              onSaved={(p) => {
                setPreferences(p);
                if (
                  viewFeature[view] &&
                  !p.features.includes(viewFeature[view])
                )
                  setView("Overview");
              }}
            />
          )}
          {(view === "Reports" ||
            view === "Forecast" ||
            view === "Anomalies") && (
            <AdvancedPages
              view={view}
              accounts={accounts}
              refresh={viewRefresh}
            />
          )}
          {(view === "Investments" || view === "Retirement") && (
            <InvestmentPages
              view={view}
              accounts={accounts}
              refresh={viewRefresh}
              onChanged={reload}
            />
          )}
          {dashboard && !dashboard.complete && (
            <div className="banner error">
              Reporting is incomplete: missing exchange rates for{" "}
              {dashboard.missingRates.join(", ")}. Native account balances
              remain available.
            </div>
          )}
          {dashboard && dashboard.staleAccounts?.length > 0 && (
            <div className="observation-banner">
              <span>OLDER BALANCES</span>
              {dashboard.staleAccounts.length} account balance observations
              exceed their refresh interval. Review Accounts for observation
              dates.
            </div>
          )}
          {view === "Overview" &&
            dashboard?.history.some((p) => p.complete === false) && (
              <div className="banner error">
                Historical observations with missing balances or exchange rates
                are excluded from the chart. Their original snapshots remain in
                your export.
              </div>
            )}
          {view === "Overview" &&
            dashboard?.history.some(
              (p) => p.policy === "LEGACY_CURRENT_MEMBERSHIP_RECONSTRUCTION",
            ) && (
              <p className="tiny">
                History before Phase 2 was reconstructed using account
                membership at upgrade. New daily snapshots preserve the
                membership and rates recorded when captured.
              </p>
            )}
          {view === "Overview" && !dashboard && (
            <section className="card">
              <p>
                {readFailures.includes("overview")
                  ? "The overview is unavailable."
                  : "Loading overview…"}
              </p>
              {accountsLoaded && (
                <Button variant="outline" onClick={() => setView("Accounts")}>
                  Open accounts
                </Button>
              )}
            </section>
          )}
          {view === "Overview" && dashboard && preferences && (
            <DashboardLayout preferences={preferences}>
              <div className="overview-grid">
                <section data-widget="netWorth" className="card networth">
                  <div className="section-top">
                    <span className="eyebrow">HOUSEHOLD NET WORTH</span>
                    <span className="subtle">USD · {dashboard.asOf}</span>
                  </div>
                  <div className="networth-value">
                    {money(dashboard.netWorth)}
                  </div>
                  <div className="networth-caption">
                    <span className="dot" /> Assets minus liabilities
                    {!dashboard.complete ? " · Partial total" : ""}
                  </div>
                  <div className="networth-split">
                    <div>
                      <span>Total assets</span>
                      <strong>{money(dashboard.assets)}</strong>
                    </div>
                    <span className="divider" />
                    <div>
                      <span>Total liabilities</span>
                      <strong>{money(dashboard.liabilities)}</strong>
                    </div>
                  </div>
                  <div
                    className="chart-wrap"
                    aria-label="Historical net worth from saved balance observations"
                  >
                    {completeHistory.length > 1 ? (
                      <ResponsiveContainer width="100%" height={190}>
                        <AreaChart
                          data={completeHistory.map((p) => ({
                            ...p,
                            plot: coordinate(p.amount),
                          }))}
                        >
                          <defs>
                            <linearGradient
                              id="balance-fill"
                              x1="0"
                              y1="0"
                              x2="0"
                              y2="1"
                            >
                              <stop
                                offset="0%"
                                stopColor="var(--green)"
                                stopOpacity={0.2}
                              />
                              <stop
                                offset="100%"
                                stopColor="var(--green)"
                                stopOpacity={0}
                              />
                            </linearGradient>
                          </defs>
                          <CartesianGrid
                            vertical={false}
                            stroke="var(--chart-grid)"
                          />
                          <XAxis
                            dataKey="date"
                            tickLine={false}
                            axisLine={false}
                            tick={{ fontSize: 10 }}
                          />
                          <YAxis hide domain={["auto", "auto"]} />
                          <Tooltip
                            formatter={(_, __, item) =>
                              money(String(item.payload.amount))
                            }
                          />
                          <Area
                            isAnimationActive={false}
                            type="monotone"
                            dataKey="plot"
                            name="Net worth"
                            stroke="var(--green)"
                            fill="url(#balance-fill)"
                            strokeWidth={2.5}
                          />
                        </AreaChart>
                      </ResponsiveContainer>
                    ) : (
                      <div className="chart-empty">
                        <span className="mini-line" />
                        <p>
                          {completeHistory.length
                            ? "Your first balance observation is saved."
                            : "Your financial story starts here."}
                          <small>
                            History grows as you record new balances.
                          </small>
                        </p>
                      </div>
                    )}
                  </div>
                  <div className="card-foot">
                    <ShieldCheck size={13} /> Frozen daily snapshots · first
                    observation of each day <span>All recorded history</span>
                  </div>
                </section>
                <section data-widget="monthly" className="card month-card">
                  <div className="section-top">
                    <h2>This month, at a glance</h2>
                    <span className="subtle">
                      {new Date(
                        dashboard.asOf + "T12:00:00",
                      ).toLocaleDateString(undefined, {
                        month: "short",
                        year: "numeric",
                      })}
                    </span>
                  </div>
                  <div className="month-metric">
                    <span className="metric-icon green">
                      <ArrowDownLeft />
                    </span>
                    <div>
                      <span>Money in</span>
                      <strong>{money(dashboard.income)}</strong>
                    </div>
                    <span className="subtle">Income</span>
                  </div>
                  <div className="month-metric">
                    <span className="metric-icon peach">
                      <ArrowUpRight />
                    </span>
                    <div>
                      <span>Money out</span>
                      <strong>{money(dashboard.spending)}</strong>
                    </div>
                    <span className="subtle">Spending</span>
                  </div>
                  <div className="savings-row">
                    <span>Savings rate</span>
                    <strong>
                      {dashboard.savingsRate === null
                        ? "—"
                        : percentage(dashboard.savingsRate)}
                    </strong>
                  </div>
                  <p className="tiny">
                    Posted income minus spending, divided by income. Confirmed
                    transfers are excluded.
                  </p>
                  <div className="cash-row">
                    <Wallet size={18} />
                    <div>
                      Cash balances<strong>{money(dashboard.cash)}</strong>
                    </div>
                  </div>
                </section>
              </div>
              <div className="detail-grid">
                <section data-widget="spending" className="card spending-card">
                  <div className="section-top">
                    <h2>Where it went</h2>
                    <span className="subtle">This month</span>
                  </div>
                  {dashboard.categories.length ? (
                    <>
                      <div className="spending-total">
                        {money(dashboard.spending)}
                        <span>total spending</span>
                      </div>
                      <div className="category-list">
                        {dashboard.categories.map((c, i) => (
                          <div key={c.category}>
                            <span
                              className="category-dot"
                              style={{
                                background: [
                                  "var(--green)",
                                  "#82a48a",
                                  "#c3cdb2",
                                  "#d5b898",
                                  "#a59a86",
                                ][i % 5],
                              }}
                            />
                            <span className="capitalize">
                              {label(c.category)}
                            </span>
                            <strong>{money(c.amount)}</strong>
                          </div>
                        ))}
                      </div>
                    </>
                  ) : (
                    <Empty text="Spending categories appear as you add transactions." />
                  )}
                </section>
                <section data-widget="groceries" className="card grocery-card">
                  <div className="section-top">
                    <h2>The grocery basket</h2>
                    <span className="grocery-symbol">↗</span>
                  </div>
                  <p>A closer look at an everyday essential.</p>
                  <div className="grocery-value">
                    {money(dashboard.groceries)}
                  </div>
                  <span className="subtle">
                    Posted grocery spending this month
                  </span>
                  <div className="grocery-note">
                    Mixed basket? Split your purchase in the ledger so only
                    groceries count toward this total.
                  </div>
                  <button
                    className="text-link"
                    onClick={() => {
                      setView("Transactions");
                      setSearch("");
                    }}
                  >
                    Explore transactions <ArrowRight size={15} />
                  </button>
                </section>
                <section
                  data-widget="connections"
                  className="card connection-card"
                >
                  <div className="section-top">
                    <h2>Connection health</h2>
                    <Plug size={17} />
                  </div>
                  {connections.length ? (
                    connections.map((c) => (
                      <div className="connection-summary" key={c.id}>
                        <span
                          className={
                            "status-dot " +
                            (c.status === "CONNECTED" ? "ok" : "bad")
                          }
                        />
                        <div>
                          <strong>{c.label}</strong>
                          <small>{date(c.last_success_at)}</small>
                        </div>
                      </div>
                    ))
                  ) : (
                    <Empty text="Add your accounts manually or import a CSV to get started." />
                  )}
                  <button
                    className="text-link"
                    onClick={() => setView("Connections")}
                  >
                    Manage connections <ArrowRight size={15} />
                  </button>
                </section>
              </div>
              {(["budgets", "goals", "bills"] as const).map((widget) => (
                <PlanningWidgets
                  key={widget}
                  data-widget={widget}
                  widget={widget}
                  date={dashboard.asOf}
                  revision={ledgerRefresh}
                  navigate={setView}
                />
              ))}
              <section data-widget="recent" className="card">
                <div className="section-top">
                  <div>
                    <h2>Recent activity</h2>
                    <p className="subtle">
                      The little things that make up the bigger picture.
                    </p>
                  </div>
                  <button
                    className="text-link"
                    onClick={() => setView("Transactions")}
                  >
                    View all transactions <ArrowRight size={15} />
                  </button>
                </div>
                <TransactionTable
                  onEdit={setEditing}
                  transactions={transactions.slice(0, 5)}
                  categories={categories}
                  onCategory={(transaction, category) =>
                    setCategoryCorrection({ transaction, category })
                  }
                />
              </section>
            </DashboardLayout>
          )}
          {view === "Accounts" && (
            <>
              <div className="section-top">
                <h2>
                  {accountsLoaded
                    ? `${activeAccounts.length} active accounts`
                    : readFailures.includes("accounts")
                      ? "Accounts unavailable"
                      : "Loading accounts…"}
                </h2>
                <Button onClick={() => openCreate("account")}>
                  <Plus size={16} /> Add account
                </Button>
              </div>
              <div className="account-grid">
                {accounts.map((a) => (
                  <section
                    className={
                      "card account-card " +
                      (a.archived ? "archived " : "") +
                      ([
                        "CREDIT_CARD",
                        "PERSONAL_LOAN",
                        "AUTO_LOAN",
                        "MORTGAGE",
                        "OTHER_DEBT",
                      ].includes(a.type)
                        ? new Decimal(a.balance).gt(0)
                          ? "liability-owed"
                          : "liability-clear"
                        : "")
                    }
                    key={a.id}
                  >
                    <div className="section-top">
                      <span className="account-icon">
                        <Landmark size={20} />
                      </span>
                      <span className="source-badge">
                        {a.source === "MOCK" ? "SYNTHETIC" : a.source}
                      </span>
                    </div>
                    <h2>{a.name}</h2>
                    <p className="subtle">
                      {a.institution ?? "Institution not specified"} ·{" "}
                      {label(a.type)}
                      {a.owner_label ? ` · ${a.owner_label}` : ""}
                    </p>
                    {[
                      "CREDIT_CARD",
                      "PERSONAL_LOAN",
                      "AUTO_LOAN",
                      "MORTGAGE",
                      "OTHER_DEBT",
                    ].includes(a.type) && (
                      <small className="owed-label">
                        {new Decimal(a.credit_balance ?? 0).gt(0)
                          ? "Credit balance"
                          : "Amount owed"}
                      </small>
                    )}
                    <div className="account-balance">
                      {money(
                        a.credit_balance && new Decimal(a.credit_balance).gt(0)
                          ? a.credit_balance
                          : a.balance,
                        a.currency,
                      )}
                    </div>
                    <small>
                      {a.balance_source === "MANUAL"
                        ? "Manually estimated balance"
                        : a.balance_source === "MOCK"
                          ? "Synthetic balance"
                          : "Reported balance"}{" "}
                      · {date(a.balance_as_of)}
                    </small>
                    {a.last_success_at && (
                      <small>
                        Last successful sync {date(a.last_success_at)}
                      </small>
                    )}
                    <label className="checkbox-label">
                      <input
                        type="checkbox"
                        checked={a.included}
                        disabled={busy}
                        onChange={(e) =>
                          void action(
                            () =>
                              api(`/accounts/${a.id}/included`, {
                                method: "PUT",
                                body: JSON.stringify({
                                  included: e.target.checked,
                                }),
                              }),
                            "Net worth inclusion updated.",
                          )
                        }
                      />{" "}
                      Include in net worth
                    </label>
                    <div className="account-actions">
                      <Button
                        size="sm"
                        variant="outline"
                        disabled={busy}
                        onClick={() => {
                          const value = window.prompt(
                            "New native-currency balance (debts: positive amount owed)",
                            a.balance,
                          );
                          if (value !== null)
                            void action(
                              () =>
                                api(`/accounts/${a.id}/balance`, {
                                  method: "PUT",
                                  body: JSON.stringify({
                                    balance: decimalInput(value),
                                    asOf: new Date().toISOString(),
                                  }),
                                }),
                              "Balance observation saved.",
                            );
                        }}
                      >
                        Update balance
                      </Button>
                      <Button
                        size="sm"
                        variant="ghost"
                        disabled={busy}
                        onClick={() =>
                          void action(
                            () =>
                              api(`/accounts/${a.id}/archive`, {
                                method: "PUT",
                                body: JSON.stringify({ archived: !a.archived }),
                              }),
                            "Account updated.",
                          )
                        }
                      >
                        {a.archived ? "Unarchive" : "Archive"}
                      </Button>
                    </div>
                  </section>
                ))}
              </div>
              {accountsLoaded && !accounts.length && (
                <section className="card">
                  <Empty text="Add your first account to begin. You can import or enter transactions afterward." />
                </section>
              )}
            </>
          )}
          {view === "Transactions" && (
            <>
              <section className="card">
                <div className="section-top">
                  <div className="search">
                    <Search size={16} />
                    <input
                      aria-label="Search transactions"
                      placeholder="Search descriptions and notes…"
                      value={search}
                      onChange={(e) => {
                        setSearch(e.target.value);
                        setLedgerOffset(0);
                      }}
                    />
                  </div>
                  <Button
                    onClick={() => openCreate("transaction")}
                    disabled={!activeAccounts.length}
                  >
                    <Plus size={16} /> Add transaction
                  </Button>
                </div>
                <div className="cleanup-toolbar">
                  <Button
                    variant={
                      filters.category === "uncategorized"
                        ? "default"
                        : "outline"
                    }
                    aria-pressed={filters.category === "uncategorized"}
                    onClick={() => {
                      setSearch("");
                      setFilters({
                        from: "",
                        to: "",
                        accountId: "",
                        category:
                          filters.category === "uncategorized"
                            ? ""
                            : "uncategorized",
                        currency: "",
                        state: "",
                        tag: "",
                      });
                      setLedgerOffset(0);
                    }}
                  >
                    Uncategorized ({uncategorizedCount})
                  </Button>
                  <small>
                    Across all accounts and dates, including pending records.
                    Split categories count too; edit splits to classify those.
                  </small>
                </div>
                <div className="ledger-filters">
                  <label>
                    From
                    <input
                      type="date"
                      value={filters.from}
                      onChange={(e) => {
                        setFilters({ ...filters, from: e.target.value });
                        setLedgerOffset(0);
                      }}
                    />
                  </label>
                  <label>
                    Through
                    <input
                      type="date"
                      value={filters.to}
                      onChange={(e) => {
                        setFilters({ ...filters, to: e.target.value });
                        setLedgerOffset(0);
                      }}
                    />
                  </label>
                  <label>
                    Filter account
                    <select
                      value={filters.accountId}
                      onChange={(e) => {
                        setFilters({ ...filters, accountId: e.target.value });
                        setLedgerOffset(0);
                      }}
                    >
                      <option value="">All accounts</option>
                      {accounts.map((a) => (
                        <option key={a.id} value={a.id}>
                          {a.name}
                        </option>
                      ))}
                    </select>
                  </label>
                  <label>
                    Filter category
                    <select
                      value={filters.category}
                      onChange={(e) => {
                        setFilters({ ...filters, category: e.target.value });
                        setLedgerOffset(0);
                      }}
                    >
                      <option value="">All categories</option>
                      {categories.map((c) => (
                        <option key={c.id} value={c.id}>
                          {c.name}
                        </option>
                      ))}
                    </select>
                  </label>
                  <label>
                    Filter currency
                    <select
                      value={filters.currency}
                      onChange={(e) => {
                        setFilters({ ...filters, currency: e.target.value });
                        setLedgerOffset(0);
                      }}
                    >
                      <option value="">All currencies</option>
                      <option>USD</option>
                    </select>
                  </label>
                  <label>
                    State
                    <select
                      value={filters.state}
                      onChange={(e) => {
                        setFilters({ ...filters, state: e.target.value });
                        setLedgerOffset(0);
                      }}
                    >
                      <option value="">Posted and pending</option>
                      <option value="POSTED">Posted</option>
                      <option value="PENDING">Pending</option>
                    </select>
                  </label>
                  <label>
                    Tag
                    <input
                      value={filters.tag}
                      onChange={(e) => {
                        setFilters({ ...filters, tag: e.target.value });
                        setLedgerOffset(0);
                      }}
                      placeholder="Filter by tag"
                    />
                  </label>
                </div>
                {currentPage?.error && (
                  <p className="banner error" role="alert">
                    Could not load transactions.{" "}
                    {currentPage.rows
                      ? "Showing previously loaded records."
                      : currentPage.error}
                  </p>
                )}
                {currentPage?.rows ? (
                  <TransactionTable
                    onEdit={setEditing}
                    transactions={currentPage.rows}
                    categories={categories}
                    onCategory={(transaction, category) =>
                      setCategoryCorrection({ transaction, category })
                    }
                  />
                ) : (
                  !currentPage?.error && (
                    <p className="subtle">Loading transactions…</p>
                  )
                )}
                <p className="tiny">
                  Latest 100 ledger records. Use a full export for your complete
                  history. Pending records do not count toward spending.
                </p>
              </section>
              <div className="account-actions">
                <Button
                  variant="outline"
                  disabled={ledgerOffset === 0}
                  onClick={() =>
                    setLedgerOffset(Math.max(0, ledgerOffset - 100))
                  }
                >
                  Previous page
                </Button>
                <Button
                  variant="outline"
                  disabled={(currentPage?.rows?.length ?? 0) < 100}
                  onClick={() => setLedgerOffset(ledgerOffset + 100)}
                >
                  Next page
                </Button>
              </div>
              <Review
                categories={categories}
                refresh={viewRefresh}
                changed={reload}
              />
            </>
          )}
          {view === "Connections" && (
            <>
              <section className="card">
                <div className="section-top">
                  <div>
                    <h2>Your data connections</h2>
                    <p className="subtle">
                      Automatic schedules run while the app is running.
                    </p>
                  </div>
                </div>
                {connections.map((c) => (
                  <div className="connection-row" key={c.id}>
                    <span className="account-icon">
                      <Plug size={20} />
                    </span>
                    <div>
                      <h3>{c.label}</h3>
                      <p className="subtle">
                        {c.provider} · Every {c.cadence_hours} hours ·{" "}
                        {label(c.status)}
                      </p>
                      <small>Last success: {date(c.last_success_at)}</small>
                      <small>
                        {["DISCONNECTING", "DISCONNECTED"].includes(c.status)
                          ? "Sync stopped. Stored accounts and history are retained."
                          : c.status === "PAUSED"
                            ? "Synchronization is paused."
                            : `Next scheduled attempt: ${date(c.next_run_at)}`}
                      </small>
                      {c.last_error && <p className="error">{c.last_error}</p>}
                    </div>
                    <Button
                      variant="outline"
                      disabled={
                        busy ||
                        ["PAUSED", "DISCONNECTING", "DISCONNECTED"].includes(
                          c.status,
                        ) ||
                        c.status === "REAUTH_REQUIRED" ||
                        new Date(c.manual_after) > new Date()
                      }
                      onClick={() =>
                        void action(
                          () =>
                            api(`/connections/${c.id}/sync`, {
                              method: "POST",
                            }),
                          "Synchronization complete.",
                        )
                      }
                    >
                      <RefreshCw size={15} /> Sync now
                    </Button>
                  </div>
                ))}
                {!connections.length &&
                  !readFailures.includes("connections") && (
                    <Empty text="No automatic connections yet. Your manual records remain fully available offline." />
                  )}
              </section>
            </>
          )}
          {(
            [
              "Budgets",
              "Savings goals",
              "Debt",
              "Bills",
              "Insights",
              "Settings",
            ] as string[]
          ).includes(view) && (
            <FinancePages
              key={view}
              view={view as FinanceView}
              accounts={accounts}
              categories={categories}
              refresh={viewRefresh}
              onChanged={reload}
              onSignedOut={async () => {
                try {
                  await api("/logout", { method: "POST" });
                } catch {
                  /* Epoch filter also revokes the old session. */
                }
                setAuthenticated(false);
                setNotice("Household password changed. Sign in again.");
              }}
            />
          )}
          {view === "Data & reports" && (
            <>
              <ImportTools accounts={activeAccounts} onChanged={reload} />
              <MappedTransactionImport
                accounts={activeAccounts}
                onChanged={reload}
              />
              <div className="report-grid">
                <section className="card">
                  <h2>Take your records with you</h2>
                  <p>
                    Export all financial records as JSON, or the full
                    transaction ledger as CSV. Provider tokens and password
                    hashes are excluded.
                  </p>
                  <div className="account-actions">
                    <Button
                      variant="outline"
                      onClick={() =>
                        void action(async () => {
                          const data = await api("/export");
                          download(
                            JSON.stringify(data, null, 2),
                            "household-finance.json",
                            "application/json",
                          );
                        }, "Financial history exported.")
                      }
                    >
                      <Download size={16} /> Full JSON export
                    </Button>
                    <Button variant="outline" asChild>
                      <a href="/api/export/transactions.csv" download>
                        <Download size={16} /> Transactions CSV
                      </a>
                    </Button>
                  </div>
                </section>
                <section
                  className="card"
                  aria-label="Standard transaction CSV import"
                >
                  <h2>Import transactions</h2>
                  <p>
                    Use stable identifiers to safely repeat an import. Different
                    sources need duplicate review; matching amounts alone never
                    erase purchases.
                  </p>
                  <form
                    onSubmit={(e) => {
                      e.preventDefault();
                      const form = e.currentTarget;
                      const data = new FormData(form);
                      const account = String(data.get("account"));
                      data.delete("account");
                      void action(
                        () =>
                          api(`/accounts/${account}/import`, {
                            method: "POST",
                            body: data,
                          }),
                        "CSV processed. Repeated files are safely ignored.",
                      );
                    }}
                  >
                    <label>
                      Account
                      <select name="account" required>
                        {activeAccounts.map((a) => (
                          <option key={a.id} value={a.id}>
                            {a.name} ({a.currency})
                          </option>
                        ))}
                      </select>
                    </label>
                    <label>
                      CSV file
                      <input
                        name="file"
                        type="file"
                        accept=".csv,text/csv"
                        required
                      />
                    </label>
                    <Button disabled={busy || !activeAccounts.length}>
                      <Upload size={16} /> Import CSV
                    </Button>
                  </form>
                  <p className="tiny">
                    Headers: external_id, date, description, amount, currency,
                    kind, category. Use ISO dates and signed decimal amounts.
                    Empty categories use basic merchant rules.
                  </p>
                </section>
              </div>
              {dashboard && (
                <section className="card">
                  <h2>Income & spending</h2>
                  {dashboard.monthly?.length ? (
                    <ResponsiveContainer width="100%" height={260}>
                      <BarChart
                        data={dashboard.monthly.map((p) => ({
                          ...p,
                          incomePlot: coordinate(p.income),
                          spendingPlot: coordinate(p.spending),
                        }))}
                      >
                        <CartesianGrid
                          vertical={false}
                          stroke="var(--chart-grid)"
                        />
                        <XAxis dataKey="month" />
                        <YAxis />
                        <Tooltip
                          formatter={(_, name, item) =>
                            money(
                              String(
                                item.payload[
                                  name === "Income" ? "income" : "spending"
                                ],
                              ),
                            )
                          }
                        />
                        <Bar
                          isAnimationActive={false}
                          name="Income"
                          dataKey="incomePlot"
                          fill="var(--green)"
                          radius={[4, 4, 0, 0]}
                        />
                        <Bar
                          isAnimationActive={false}
                          name="Spending"
                          dataKey="spendingPlot"
                          fill="var(--warm)"
                          radius={[4, 4, 0, 0]}
                        />
                      </BarChart>
                    </ResponsiveContainer>
                  ) : (
                    <Empty text="Monthly comparisons grow from your posted records." />
                  )}
                </section>
              )}
              <section className="card delete-panel">
                <h2>Clear financial records</h2>
                <p className="tiny">
                  Permanently removes stored financial records. Your login and
                  separately stored backup files remain. Disconnect banks in
                  Connections first: deleting local records does not revoke
                  provider access.
                </p>
                <Button
                  variant="outline"
                  disabled={busy}
                  onClick={() => {
                    const confirmation = window.prompt(
                      "To permanently clear financial records, type DELETE ALL FINANCIAL DATA",
                    );
                    if (confirmation === "DELETE ALL FINANCIAL DATA")
                      void action(
                        () =>
                          api("/data", {
                            method: "DELETE",
                            body: JSON.stringify({ confirmation }),
                          }),
                        "Financial records deleted. Backup files were retained.",
                      );
                  }}
                >
                  Clear financial records
                </Button>
              </section>
            </>
          )}
          <footer>
            <span>
              <ShieldCheck size={14} /> Stored locally. Made for your household.
            </span>
            <span>Tyfi · Local finance</span>
          </footer>
        </main>
      </div>
      {categoryCorrection && (
        <CategoryCorrection
          key={`${categoryCorrection.transaction.id}-${categoryCorrection.category}`}
          transaction={categoryCorrection.transaction}
          initialCategory={categoryCorrection.category}
          categories={categories}
          onClose={() => setCategoryCorrection(null)}
          onSaved={async (ruleSaved) => {
            await reload();
            setCategoryCorrection(null);
            setNotice(
              ruleSaved
                ? "Category updated and merchant rule saved."
                : "Category updated.",
            );
          }}
        />
      )}
      {editing && (
        <LedgerEditor
          transaction={editing}
          categories={categories}
          transactions={transactions}
          onClose={() => setEditing(null)}
          onSaved={async () => {
            await reload();
            setEditing(null);
          }}
        />
      )}
      {dialog && (
        <div className="modal-overlay" onClick={() => !busy && setDialog(null)}>
          <section
            role="dialog"
            aria-modal="true"
            aria-labelledby="dialog-title"
            className="modal card"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="section-top">
              <h2 id="dialog-title">
                {dialog === "account"
                  ? "Add an account"
                  : "Record a transaction"}
              </h2>
              <Button
                variant="ghost"
                disabled={busy}
                onClick={() => setDialog(null)}
              >
                Close
              </Button>
            </div>
            <form onSubmit={create}>
              {dialog === "account" ? (
                <>
                  <label>
                    Account name
                    <input name="name" required maxLength={160} autoFocus />
                  </label>
                  <label>
                    Financial institution
                    <input name="institution" required maxLength={160} />
                  </label>
                  <div className="form-row">
                    <label>
                      Type
                      <select name="type">
                        {[
                          "CHECKING",
                          "SAVINGS",
                          "CREDIT_CARD",
                          "TSP",
                          "BROKERAGE",
                          "RETIREMENT",
                          "PERSONAL_LOAN",
                          "AUTO_LOAN",
                          "MORTGAGE",
                          "OTHER_DEBT",
                          "CASH",
                          "MANUAL_ASSET",
                        ].map((t) => (
                          <option key={t}>{t}</option>
                        ))}
                      </select>
                    </label>
                    <label>
                      Currency
                      <select name="currency">
                        <option>USD</option>
                      </select>
                    </label>
                  </div>
                  <label>
                    Owner label (optional)
                    <input name="ownerLabel" maxLength={80} />
                  </label>
                  <label>
                    Current balance
                    <input
                      name="balance"
                      inputMode="decimal"
                      required
                      placeholder="0.00"
                    />
                  </label>
                  <p className="tiny">
                    Enter debt balances as positive amounts owed. Manual
                    balances are estimates until updated.
                  </p>
                </>
              ) : (
                <>
                  <label>
                    Account
                    <select name="accountId">
                      {activeAccounts.map((a) => (
                        <option value={a.id} key={a.id}>
                          {a.name}
                        </option>
                      ))}
                    </select>
                  </label>
                  <label>
                    Date
                    <input
                      name="date"
                      type="date"
                      required
                      defaultValue={new Date().toISOString().slice(0, 10)}
                    />
                  </label>
                  <label>
                    Description
                    <input name="description" required maxLength={500} />
                  </label>
                  <label>
                    {manualKind === "EXPENSE"
                      ? "Amount (negative for outflows)"
                      : manualKind === "TRANSFER"
                        ? "Amount (negative outflow, positive inflow)"
                        : "Amount (positive inflow)"}
                    <input
                      name="amount"
                      inputMode="decimal"
                      required
                      placeholder={
                        manualKind === "EXPENSE" ? "-25.00" : "25.00"
                      }
                    />
                  </label>
                  <div className="form-row">
                    <label>
                      Kind
                      <select
                        name="kind"
                        value={manualKind}
                        onChange={(e) => setManualKind(e.target.value)}
                      >
                        {["EXPENSE", "INCOME", "REFUND", "TRANSFER"].map(
                          (t) => (
                            <option key={t}>{t}</option>
                          ),
                        )}
                      </select>
                    </label>
                    <label>
                      Category
                      <select name="category" defaultValue="uncategorized">
                        <option value="uncategorized">Uncategorized</option>
                        {categories
                          .filter((category) => category.id !== "uncategorized")
                          .map((category) => (
                            <option key={category.id} value={category.id}>
                              {category.name}
                            </option>
                          ))}
                      </select>
                    </label>
                  </div>
                </>
              )}
              {error && (
                <p className="error" role="alert">
                  {error}
                </p>
              )}
              <Button disabled={busy}>
                {busy ? "Saving…" : "Save record"}
              </Button>
            </form>
          </section>
        </div>
      )}
    </div>
  );
}
function Empty({ text }: { text: string }) {
  return (
    <div className="empty">
      <Wallet size={25} />
      <p>{text}</p>
    </div>
  );
}
function TransactionTable({
  transactions,
  categories,
  onCategory,
  onEdit,
}: {
  transactions: Transaction[];
  categories: Category[];
  onEdit: (transaction: Transaction) => void;
  onCategory: (transaction: Transaction, category: string) => void;
}) {
  return transactions.length ? (
    <div className="table-scroll">
      <table>
        <thead>
          <tr>
            <th>Transaction</th>
            <th>Category</th>
            <th>Account</th>
            <th className="align-right">Amount</th>
            <th>Edit</th>
          </tr>
        </thead>
        <tbody>
          {transactions.map((t) => (
            <tr key={t.id}>
              <td>
                <div className="transaction-name">
                  <span
                    className={
                      "transaction-icon " + (t.kind === "INCOME" ? "green" : "")
                    }
                  >
                    {t.kind === "INCOME" ? (
                      <ArrowDownLeft size={17} />
                    ) : (
                      <ArrowUpRight size={17} />
                    )}
                  </span>
                  <div>
                    <strong>{t.description}</strong>
                    <small>
                      {t.booked_on.slice(0, 10)} ·{" "}
                      {t.status === "PENDING" ? "Pending" : label(t.kind)}
                      {t.source === "MOCK" ? " · Synthetic" : ""}
                    </small>
                  </div>
                </div>
              </td>
              <td>
                <select
                  aria-label={`Category for ${t.description}`}
                  className="category-select"
                  value={t.category_id}
                  onChange={(e) => onCategory(t, e.target.value)}
                >
                  {categories.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name}
                    </option>
                  ))}
                </select>
              </td>
              <td className="subtle">{t.account}</td>
              <td
                className={
                  "amount align-right " +
                  (t.kind === "INCOME" ? "positive" : "")
                }
              >
                {money(t.amount, t.currency)}
              </td>
              <td>
                <Button
                  size="sm"
                  variant="ghost"
                  aria-label={"Edit " + t.description}
                  onClick={() => onEdit(t)}
                >
                  Edit{t.needs_review ? " · Review" : ""}
                  {t.has_splits ? " · Split" : ""}
                  {t.duplicate_of ? " · Duplicate" : ""}
                </Button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  ) : (
    <Empty text="No transactions yet. Add a record or import a CSV to start your ledger." />
  );
}
function download(content: string, filename: string, type: string) {
  const url = URL.createObjectURL(new Blob([content], { type }));
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}
createRoot(document.getElementById("root")!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);
