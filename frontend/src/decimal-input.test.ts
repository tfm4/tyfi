import { describe, expect, it } from "vitest";
import { decimalInput } from "./decimal-input";

describe("entered dollar amounts", () => {
  it("accepts pasted dollar amounts and preserves every supported decimal place", () => {
    expect(decimalInput("$1,234.56")).toBe("1234.56");
    expect(decimalInput(" 2500.75 ")).toBe("2500.75");
    expect(decimalInput("-$1,000.12345678")).toBe("-1000.12345678");
    expect(decimalInput("9,999,999,999,999,999.12345678")).toBe(
      "9999999999999999.12345678",
    );
    expect(decimalInput(".50")).toBe("0.5");
  });
  it("rejects ambiguous grouping, other currencies, exponents and unsupported precision", () => {
    for (const text of [
      "1,2",
      "12,34.56",
      "€1.00",
      "1.234,56",
      "NaN",
      "Infinity",
      "1e3",
      "0.000000001",
      "10000000000000000",
      "",
      "$",
    ])
      expect(() => decimalInput(text)).toThrow();
  });
  it("keeps percentage fields distinct from dollar fields", () => {
    expect(decimalInput("19.99", false)).toBe("19.99");
    expect(() => decimalInput("$19.99", false)).toThrow();
  });
});
