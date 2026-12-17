package local.household.finance;

import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

public final class InvestmentMath {
  private InvestmentMath() {}

  static final MathContext MC = MathContext.DECIMAL128;

  public record Flow(
      LocalDate date, BigDecimal amount) {} // positive contribution; negative withdrawal

  public record Performance(
      String gain, String externalFlows, String estimatedReturnPercent, String method) {}

  public static Performance performance(
      LocalDate start, LocalDate end, BigDecimal opening, BigDecimal closing, List<Flow> flows) {
    long days = ChronoUnit.DAYS.between(start, end);
    if (days <= 0 || opening.signum() < 0 || closing.signum() < 0)
      throw new IllegalArgumentException("Choose ordered nonnegative observations");
    BigDecimal net = BigDecimal.ZERO, weighted = BigDecimal.ZERO;
    for (Flow f : flows) {
      if (!f.date().isAfter(start) || f.date().isAfter(end))
        throw new IllegalArgumentException("Flow outside end-of-day period");
      net = net.add(f.amount());
      weighted =
          weighted.add(
              f.amount()
                  .multiply(
                      BigDecimal.valueOf(ChronoUnit.DAYS.between(f.date(), end))
                          .divide(BigDecimal.valueOf(days), MC),
                      MC));
    }
    BigDecimal gain = closing.subtract(opening).subtract(net), denominator = opening.add(weighted);
    return new Performance(
        Money.text(gain),
        Money.text(net),
        denominator.signum() > 0
            ? gain.divide(denominator, MC)
                .multiply(new BigDecimal("100"))
                .setScale(8, RoundingMode.HALF_EVEN)
                .stripTrailingZeros()
                .toPlainString()
            : null,
        "Modified Dietz estimate; end-of-day cash flows");
  }

  public record Assumptions(
      String currency,
      int currentAge,
      int retirementAge,
      int endAge,
      String startingBalance,
      String monthlyContribution,
      String annualReturnPercent,
      String inflationPercent,
      String withdrawalPercent,
      String monthlySpending,
      String monthlyPension,
      int pensionAge,
      String monthlySocialSecurity,
      int socialSecurityAge) {}

  public record Point(
      int age, String nominalBalance, String realBalance, String cumulativeContributions) {}

  public record Projection(
      List<Point> points,
      String retirementBalance,
      String retirementRealBalance,
      String retirementAnnualWithdrawalToday,
      String financialIndependenceTargetToday,
      Integer depletionAge,
      String method) {}

  static BigDecimal nonnegative(String s) {
    if (s == null) throw new IllegalArgumentException("Amount required");
    BigDecimal v = Money.parse(s);
    if (v.signum() < 0) throw new IllegalArgumentException("Amounts must be nonnegative");
    return v;
  }

  static BigDecimal rate(String s, String min, String max) {
    if (s == null) throw new IllegalArgumentException("Rate required");
    BigDecimal n = Money.parse(s);
    if (n.compareTo(new BigDecimal(min)) < 0 || n.compareTo(new BigDecimal(max)) > 0)
      throw new IllegalArgumentException("Rate outside supported range");
    return n;
  }

  public static Projection project(Assumptions a) {
    if (a == null
        || a.currency() == null
        || !Set.of("USD", "EUR").contains(a.currency())
        || a.currentAge() < 18
        || a.retirementAge() < a.currentAge()
        || a.endAge() <= a.retirementAge()
        || a.endAge() > 110
        || a.pensionAge() < 18
        || a.pensionAge() > 110
        || a.socialSecurityAge() < 18
        || a.socialSecurityAge() > 110)
      throw new IllegalArgumentException("Choose ages 18–110 in chronological order");
    BigDecimal balance = nonnegative(a.startingBalance()),
        contribution = nonnegative(a.monthlyContribution()),
        spending = nonnegative(a.monthlySpending()),
        pension = nonnegative(a.monthlyPension()),
        social = nonnegative(a.monthlySocialSecurity());
    BigDecimal
        monthlyReturn =
            rate(a.annualReturnPercent(), "-50", "50").divide(new BigDecimal("1200"), MC),
        monthlyInflation = rate(a.inflationPercent(), "0", "20").divide(new BigDecimal("1200"), MC),
        withdrawal = rate(a.withdrawalPercent(), "0.1", "20").divide(new BigDecimal("100"), MC);
    BigDecimal inflation = BigDecimal.ONE,
        totalContributions = BigDecimal.ZERO,
        retirement = balance,
        retirementReal = balance;
    Integer depletion = null;
    var points = new ArrayList<Point>();
    points.add(new Point(a.currentAge(), Money.text(balance), Money.text(balance), "0"));
    int retireMonth = (a.retirementAge() - a.currentAge()) * 12;
    for (int month = 1; month <= (a.endAge() - a.currentAge()) * 12; month++) {
      inflation = inflation.multiply(BigDecimal.ONE.add(monthlyInflation), MC);
      balance = balance.multiply(BigDecimal.ONE.add(monthlyReturn), MC);
      if (month <= retireMonth) {
        balance = balance.add(contribution);
        totalContributions = totalContributions.add(contribution);
      } else {
        int age = a.currentAge() + (month - 1) / 12;
        BigDecimal income =
            (age >= a.pensionAge() ? pension : BigDecimal.ZERO)
                .add(age >= a.socialSecurityAge() ? social : BigDecimal.ZERO);
        balance = balance.add(income.subtract(spending).multiply(inflation, MC));
        if (balance.signum() < 0 || (balance.signum() == 0 && spending.compareTo(income) > 0)) {
          if (depletion == null) depletion = age;
          balance = BigDecimal.ZERO;
        }
      }
      if (balance.precision() - balance.scale() > 16)
        throw new IllegalArgumentException(
            "Projected balance exceeds supported range; lower assumptions");
      if (month == retireMonth) {
        retirement = balance;
        retirementReal = balance.divide(inflation, MC);
      }
      if (month % 12 == 0)
        points.add(
            new Point(
                a.currentAge() + month / 12,
                text(balance),
                text(balance.divide(inflation, MC)),
                text(totalContributions)));
    }
    return new Projection(
        points,
        text(retirement),
        text(retirementReal),
        text(retirementReal.multiply(withdrawal, MC)),
        text(spending.multiply(new BigDecimal("12")).divide(withdrawal, MC)),
        depletion,
        "Monthly nominal return / 12; end-of-month contributions; spending and benefits in today's"
            + " money. Fixed assumptions exclude taxes, fees and variable returns. FI target uses"
            + " gross spending, before optional benefits.");
  }

  private static String text(BigDecimal n) {
    return Money.text(n.setScale(8, RoundingMode.HALF_EVEN));
  }
}
