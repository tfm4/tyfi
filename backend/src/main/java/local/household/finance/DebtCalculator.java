package local.household.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Pure, single-currency, fixed-rate monthly debt projection; no fees or new borrowing. */
public final class DebtCalculator {
  private DebtCalculator() {}

  public enum Strategy {
    AVALANCHE,
    SNOWBALL
  }

  public enum Status {
    PAID_OFF,
    NON_AMORTIZING,
    MAX_MONTHS
  }

  /** APR is an annual decimal fraction: 0.12 means 12%. Minimums are fixed amounts. */
  public record Debt(String id, BigDecimal balance, BigDecimal apr, BigDecimal minimumPayment) {
    public Debt {
      if (id == null || id.isBlank()) throw new IllegalArgumentException("Debt id is required");
      nonnegative(balance, "balance");
      nonnegative(apr, "apr");
      nonnegative(minimumPayment, "minimumPayment");
    }
  }

  /**
   * All debts must use one currency. Amounts must be exactly representable at moneyScale (0–8). The
   * constant monthly budget is extraMonthly + minimums of initially nonzero debts.
   */
  public record Request(
      List<Debt> debts, Strategy strategy, BigDecimal extraMonthly, int maxMonths, int moneyScale) {
    public Request(List<Debt> debts, Strategy strategy, BigDecimal extraMonthly, int maxMonths) {
      this(debts, strategy, extraMonthly, maxMonths, 2);
    }

    public Request {
      debts = List.copyOf(Objects.requireNonNull(debts, "debts"));
      Objects.requireNonNull(strategy, "strategy");
      nonnegative(extraMonthly, "extraMonthly");
      if (maxMonths <= 0) throw new IllegalArgumentException("maxMonths must be positive");
      if (moneyScale < 0 || moneyScale > 8)
        throw new IllegalArgumentException("moneyScale must be 0–8");
      amount(extraMonthly, moneyScale);
      var ids = new HashSet<String>();
      for (Debt debt : debts) {
        if (!ids.add(debt.id()))
          throw new IllegalArgumentException("Duplicate debt id: " + debt.id());
        amount(debt.balance(), moneyScale);
        amount(debt.minimumPayment(), moneyScale);
      }
    }
  }

  /** One row per active account per month, in input order; month numbering starts at one. */
  public record Payment(
      int month,
      String debtId,
      BigDecimal openingBalance,
      BigDecimal interest,
      BigDecimal payment,
      BigDecimal closingBalance) {
    /** May be negative when a payment does not cover interest. */
    public BigDecimal principalPaid() {
      return payment.subtract(interest);
    }
  }

  /** payoffMonth is zero for an initially paid debt, null when not paid within this projection. */
  public record AccountResult(String debtId, BigDecimal remainingBalance, Integer payoffMonth) {}

  public record Result(
      Status status,
      int months,
      BigDecimal totalInterest,
      BigDecimal totalPaid,
      BigDecimal remainingBalance,
      List<Payment> timeline,
      List<AccountResult> accounts) {
    public Result {
      timeline = List.copyOf(timeline);
      accounts = List.copyOf(accounts);
    }
  }

  /**
   * Interest = opening balance * APR / 12, rounded HALF_EVEN once per account/month. Pay minimums
   * first, then distribute the remaining budget in priority order, spilling over immediately.
   * Avalanche orders by descending APR; snowball by opening balance ascending. Ties use input
   * order. Non-amortizing means zero budget or an exact portfolio fixed point; other unfinished
   * projections (including growing balances) return MAX_MONTHS. A zero-budget projection stops at
   * month zero without accruing hypothetical interest.
   */
  public static Result calculate(Request request) {
    Objects.requireNonNull(request, "request");
    int scale = request.moneyScale();
    BigDecimal zero = BigDecimal.ZERO.setScale(scale);
    List<Debt> debts = request.debts();
    int count = debts.size();
    BigDecimal[] balances = new BigDecimal[count];
    Integer[] payoff = new Integer[count];
    BigDecimal budget = amount(request.extraMonthly(), scale);
    for (int i = 0; i < count; i++) {
      balances[i] = amount(debts.get(i).balance(), scale);
      if (balances[i].signum() == 0) payoff[i] = 0;
      else budget = budget.add(amount(debts.get(i).minimumPayment(), scale));
    }
    List<Payment> timeline = new ArrayList<>();
    BigDecimal totalInterest = zero;
    BigDecimal totalPaid = zero;
    int months = 0;
    Status status = budget.signum() == 0 ? Status.NON_AMORTIZING : Status.MAX_MONTHS;
    for (int month = 1; budget.signum() > 0 && month <= request.maxMonths(); month++) {
      List<Integer> active = new ArrayList<>();
      for (int i = 0; i < count; i++) if (balances[i].signum() > 0) active.add(i);
      if (active.isEmpty()) {
        status = Status.PAID_OFF;
        break;
      }
      Comparator<Integer> priority =
          request.strategy() == Strategy.AVALANCHE
              ? (a, b) -> debts.get(b).apr().compareTo(debts.get(a).apr())
              : (a, b) -> balances[a].compareTo(balances[b]);
      List<Integer> ordered = new ArrayList<>(active);
      ordered.sort(priority);
      BigDecimal[] interest = new BigDecimal[count];
      BigDecimal[] payments = new BigDecimal[count];
      BigDecimal available = budget;
      for (int i : active) {
        interest[i] =
            balances[i]
                .multiply(debts.get(i).apr())
                .divide(BigDecimal.valueOf(12), scale, RoundingMode.HALF_EVEN);
        payments[i] =
            balances[i].add(interest[i]).min(amount(debts.get(i).minimumPayment(), scale));
        available = available.subtract(payments[i]);
      }
      for (int i : ordered) {
        BigDecimal extra = balances[i].add(interest[i]).subtract(payments[i]).min(available);
        payments[i] = payments[i].add(extra);
        available = available.subtract(extra);
      }
      boolean unchanged = true;
      boolean paidOff = true;
      for (int i : active) {
        BigDecimal closing = balances[i].add(interest[i]).subtract(payments[i]);
        timeline.add(
            new Payment(month, debts.get(i).id(), balances[i], interest[i], payments[i], closing));
        unchanged &= closing.compareTo(balances[i]) == 0;
        paidOff &= closing.signum() == 0;
        balances[i] = closing;
        if (closing.signum() == 0) payoff[i] = month;
        totalInterest = totalInterest.add(interest[i]);
        totalPaid = totalPaid.add(payments[i]);
      }
      months = month;
      if (paidOff) {
        status = Status.PAID_OFF;
        break;
      }
      if (unchanged) {
        status = Status.NON_AMORTIZING;
        break;
      }
      // Avoid int wraparound even if the caller supplied Integer.MAX_VALUE.
      if (month == request.maxMonths()) break;
    }
    BigDecimal remaining = zero;
    List<AccountResult> accounts = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      remaining = remaining.add(balances[i]);
      accounts.add(new AccountResult(debts.get(i).id(), balances[i], payoff[i]));
    }
    if (remaining.signum() == 0) status = Status.PAID_OFF;
    return new Result(status, months, totalInterest, totalPaid, remaining, timeline, accounts);
  }

  private static void nonnegative(BigDecimal value, String name) {
    if (value == null || value.signum() < 0)
      throw new IllegalArgumentException(name + " must be nonnegative");
  }

  private static BigDecimal amount(BigDecimal value, int scale) {
    try {
      return value.setScale(scale, RoundingMode.UNNECESSARY);
    } catch (ArithmeticException e) {
      throw new IllegalArgumentException("Amount exceeds moneyScale", e);
    }
  }
}
