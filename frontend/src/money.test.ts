import { describe, it, expect } from "vitest";
import { money, sum, percentage } from "./money";
describe("exact monetary rendering", () => {
  it("renders exact ratios readably", () =>
    expect(percentage("61.606406")).toBe("61.6%"));
  it("adds decimal values without binary drift", () =>
    expect(sum(["0.1", "0.2", "-0.05"])).toBe("0.25"));
  it("preserves amounts beyond JS integer precision", () =>
    expect(money("9999999999999999.99")).toBe("$9,999,999,999,999,999.99"));
  it("uses half-even currency rounding", () => {
    expect(money("12.345")).toBe("$12.34");
    expect(money("12.355")).toBe("$12.36");
  });
  it("keeps native currency and signs", () =>
    expect(money("-1234.5", "EUR")).toBe("-€1,234.50"));
});
