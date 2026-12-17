import { describe, it, expect } from "vitest";
import {
  presets,
  widgetVisible,
  viewFeature,
  type Preferences,
} from "./workspace";
describe("workspace presentation", () => {
  const p: Preferences = {
    revision: 0,
    configured: true,
    theme: "dark",
    features: [],
    widgets: ["netWorth", "budgets", "goals", "recent"],
  };
  it("hides feature widgets without hiding core balances", () => {
    expect(widgetVisible("budgets", p)).toBe(false);
    expect(widgetVisible("goals", p)).toBe(false);
    expect(widgetVisible("netWorth", p)).toBe(true);
  });
  it("hides advanced analytics widgets with their feature", () =>
    expect(widgetVisible("spending", { ...p, widgets: ["spending"] })).toBe(
      false,
    ));
  it("respects independent widget selection", () =>
    expect(widgetVisible("monthly", p)).toBe(false));
  it("offers simple presets without retirement", () => {
    expect(presets["Everyday finances"].features).not.toContain("retirement");
    expect(presets["Budget and debt"].features).toContain("debt");
    expect(presets["Full household"].features).toContain("retirement");
  });
  it("maps optional routes to the same switches", () => {
    expect(viewFeature.Retirement).toBe("retirement");
    expect(viewFeature.Accounts).toBeUndefined();
  });
});
