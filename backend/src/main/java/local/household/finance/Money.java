package local.household.finance;

import java.math.*;
import java.util.Set;

public final class Money {
  private Money() {}

  public static final Set<String> LIABILITIES =
      Set.of("CREDIT_CARD", "PERSONAL_LOAN", "AUTO_LOAN", "MORTGAGE", "OTHER_DEBT");

  public static BigDecimal parse(String value) {
    BigDecimal n = new BigDecimal(value);
    if (n.scale() > 8 || n.precision() - n.scale() > 16)
      throw new IllegalArgumentException("Amount must fit 16 whole and 8 decimal digits");
    return n;
  }

  public static BigDecimal contribution(String type, BigDecimal balance) {
    if (LIABILITIES.contains(type) && balance.signum() < 0)
      throw new IllegalArgumentException("Debt must be an amount owed");
    return LIABILITIES.contains(type) ? balance.negate() : balance;
  }

  record ReportedBalance(BigDecimal amount, BigDecimal credit) {}

  static ReportedBalance reportedBalance(String type, BigDecimal value) {
    BigDecimal amount = parse(value.toPlainString());
    if (LIABILITIES.contains(type) && amount.signum() < 0)
      return new ReportedBalance(BigDecimal.ZERO, amount.negate());
    return new ReportedBalance(amount, BigDecimal.ZERO);
  }

  public static String text(BigDecimal amount) {
    return amount.stripTrailingZeros().toPlainString();
  }
}
