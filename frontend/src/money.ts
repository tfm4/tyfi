import Decimal from "decimal.js";
Decimal.set({ precision: 48, rounding: Decimal.ROUND_HALF_EVEN });
export function money(amount: string, currency = "USD"): string {
  const d = new Decimal(amount);
  const [whole, fraction] = d.abs().toFixed(2).split(".");
  const symbol = currency === "EUR" ? "€" : "$";
  return `${d.isNegative() ? "-" : ""}${symbol}${whole.replace(/\B(?=(\d{3})+(?!\d))/g, ",")}.${fraction}`;
}
export function sum(values: string[]): string {
  return values.reduce((a, b) => a.plus(b), new Decimal(0)).toFixed();
}
// Only visualization coordinates use Number. All displayed values and calculations retain decimal strings.
export function coordinate(value: string): number {
  return new Decimal(value).toNumber();
}

export function percentage(value: string): string {
  return new Decimal(value).toFixed(1) + "%";
}
