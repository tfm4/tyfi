import { clearSessionClock, observeSession } from "./session-clock";
let csrf: { token: string; headerName: string } | undefined;
export class ApiError extends Error {
  constructor(
    message: string,
    public status: number,
  ) {
    super(message);
  }
}
export async function refreshCsrf(background = false) {
  const requestedAt = Date.now();
  const response = await fetch("/api/csrf", {
    credentials: "same-origin",
    cache: "no-store",
    headers: background ? { "X-Tyfi-Background": "true" } : undefined,
  });
  if (!response.ok) throw new Error("Cannot reach the local server.");
  observeSession(response, requestedAt);
  csrf = await response.json();
}
export async function api<T = unknown>(
  path: string,
  options: RequestInit & { background?: boolean } = {},
): Promise<T> {
  const method = options.method ?? "GET";
  const headers = new Headers(options.headers);
  if (options.background) headers.set("X-Tyfi-Background", "true");
  if (method !== "GET") {
    if (!csrf) await refreshCsrf(options.background);
    headers.set(csrf!.headerName, csrf!.token);
  }
  if (
    options.body &&
    !(options.body instanceof FormData) &&
    !headers.has("Content-Type")
  )
    headers.set("Content-Type", "application/json");
  const requestedAt = Date.now();
  const response = await fetch("/api" + path, {
    ...options,
    headers,
    credentials: "same-origin",
    cache: "no-store",
  });
  observeSession(response, requestedAt);
  if (!response.ok) {
    if (response.status === 401) clearSessionClock();
    if (response.status === 401 && typeof window !== "undefined")
      window.dispatchEvent(new Event("tyfi-session-expired"));
    let message =
      response.status === 401
        ? path === "/login"
          ? "Username or password not recognized."
          : "Your session has ended. Please sign in again."
        : response.status === 429
          ? "Too many sign-in attempts. Try again in five minutes."
          : "The request could not be completed.";
    try {
      const data = await response.json();
      message = data.message ?? message;
    } catch {
      /* empty error response */
    }
    throw new ApiError(message, response.status);
  }
  if (path === "/logout") clearSessionClock();
  if (response.status === 204) return undefined as T;
  const content = await response.text();
  return content ? JSON.parse(content) : (undefined as T);
}
export async function login(username: string, password: string) {
  clearSessionClock();
  await refreshCsrf();
  await api("/login", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ username, password }),
  });
  await refreshCsrf();
}
export type Account = {
  id: string;
  name: string;
  type: string;
  currency: string;
  owner_label: string | null;
  balance: string;
  credit_balance?: string;
  available_balance: string | null;
  source: string;
  balance_source: string;
  included: boolean;
  archived: boolean;
  balance_as_of: string;
  institution: string | null;
  last_success_at: string | null;
  connection_status: string | null;
};
export type Transaction = {
  needs_review?: boolean;
  has_splits?: boolean;
  duplicate_of?: string | null;
  id: string;
  account_id: string;
  account: string;
  booked_on: string;
  description: string;
  amount: string;
  currency: string;
  status: string;
  kind: string;
  category_id: string;
  source: string;
  notes: string | null;
};
export type Connection = {
  id: string;
  provider: string;
  label: string;
  status: string;
  last_success_at: string | null;
  next_run_at: string;
  manual_after: string;
  last_error: string | null;
  cadence_hours: number;
};
export type Dashboard = {
  currency: string;
  asOf: string;
  assets: string;
  liabilities: string;
  netWorth: string;
  cash: string;
  income: string;
  spending: string;
  groceries: string;
  savingsRate: string | null;
  categories: { category: string; amount: string }[];
  history: {
    date: string;
    amount: string;
    complete?: boolean;
    policy?: string;
    createdAt?: string;
  }[];
  missingRates: string[];
  complete: boolean;
  monthly: { month: string; income: string; spending: string }[];
  staleAccounts: { id: string; name: string; balance_as_of: string }[];
};
