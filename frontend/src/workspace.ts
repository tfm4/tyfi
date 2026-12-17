export const featureNames = {
  budgets: "Budgets",
  goals: "Savings goals",
  debt: "Debt",
  bills: "Bills and subscriptions",
  insights: "Spending insights",
  investments: "Investments",
  retirement: "Retirement planning",
  reports: "Advanced reports",
  forecast: "Cash-flow forecasting",
  anomalies: "Spending review",
} as const;
export type Feature = keyof typeof featureNames;
export const widgetNames = {
  netWorth: "Net worth and history",
  monthly: "Monthly income and spending",
  spending: "Spending categories",
  groceries: "Grocery spending",
  connections: "Connection health",
  budgets: "Budget progress",
  goals: "Savings goals",
  bills: "Upcoming bills",
  recent: "Recent transactions",
} as const;
export type Widget = keyof typeof widgetNames;
export type Preferences = {
  revision: number;
  configured: boolean;
  features: Feature[];
  widgets: Widget[];
  theme: "dark";
};
export const presets: Record<
  string,
  { features: Feature[]; widgets: Widget[]; description: string }
> = {
  "Everyday finances": {
    features: ["bills", "insights"],
    widgets: ["netWorth", "monthly", "recent", "bills"],
    description: "Accounts, spending and upcoming bills.",
  },
  "Budget and debt": {
    features: ["budgets", "goals", "debt", "bills", "insights"],
    widgets: ["monthly", "budgets", "goals", "bills", "netWorth", "recent"],
    description: "Plan spending, build savings and pay down debt.",
  },
  "Full household": {
    features: Object.keys(featureNames) as Feature[],
    widgets: Object.keys(widgetNames) as Widget[],
    description:
      "All available planning tools, including investments and retirement.",
  },
};
export const viewFeature: Record<string, Feature> = {
  Budgets: "budgets",
  "Savings goals": "goals",
  Debt: "debt",
  Bills: "bills",
  Insights: "insights",
  Investments: "investments",
  Retirement: "retirement",
  Reports: "reports",
  Forecast: "forecast",
  Anomalies: "anomalies",
};
const widgetFeature: Partial<Record<Widget, Feature>> = {
  budgets: "budgets",
  goals: "goals",
  bills: "bills",
  spending: "insights",
  groceries: "insights",
};
export function widgetVisible(id: Widget, p: Preferences) {
  const feature = widgetFeature[id];
  return p.widgets.includes(id) && (!feature || p.features.includes(feature));
}
