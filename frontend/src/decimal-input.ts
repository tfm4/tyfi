import Decimal from "decimal.js";

/** Parse entered USD notation without converting money through JavaScript Number. */
export function decimalInput(value: string, dollars = true): string {
  const text = value.trim();
  const pattern = dollars
    ? /^[+-]?(?:\$\s*)?(?:(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d{0,8})?|\.\d{1,8})$/
    : /^[+-]?(?:\d+(?:\.\d{0,8})?|\.\d{1,8})$/;
  if (!pattern.test(text))
    throw new Error(
      dollars
        ? "Enter a dollar amount such as 1234.56 or $1,234.56, with at most eight decimal places."
        : "Enter a decimal number with at most eight decimal places.",
    );
  const normalized = text.replace(/[$,\s]/g, "");
  const amount = new Decimal(normalized);
  if (amount.abs().gte("10000000000000000"))
    throw new Error("Use fewer than 17 whole digits.");
  return amount.toFixed();
}
