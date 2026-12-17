package local.household.finance;

import static local.household.finance.DebtCalculator.*;
import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DebtCalculatorTest {
  private static BigDecimal n(String value) {
    return new BigDecimal(value);
  }

  private static Debt debt(String id, String balance, String apr, String minimum) {
    return new Debt(id, n(balance), n(apr), n(minimum));
  }

  private static Result run(List<Debt> debts, Strategy strategy, String extra, int months) {
    return calculate(new Request(debts, strategy, n(extra), months));
  }

  private static void money(String expected, BigDecimal actual) {
    assertEquals(0, n(expected).compareTo(actual), () -> expected + " != " + actual);
  }

  @Test
  void exactInterestAndFinalPaymentAreCapped() {
    var result = run(List.of(debt("loan", "100", "0.12", "60")), Strategy.AVALANCHE, "0", 12);
    assertEquals(Status.PAID_OFF, result.status());
    assertEquals(2, result.months());
    money("1.41", result.totalInterest());
    money("101.41", result.totalPaid());
    money("41.41", result.timeline().get(1).payment());
    assertEquals(2, result.accounts().getFirst().payoffMonth());
  }

  @Test
  void strategiesChooseDifferentTargetsAfterAllMinimums() {
    var debts = List.of(debt("large", "1000", "0.24", "20"), debt("small", "100", "0.12", "10"));
    var avalanche = run(debts, Strategy.AVALANCHE, "50", 1);
    var snowball = run(debts, Strategy.SNOWBALL, "50", 1);
    money("70", avalanche.timeline().get(0).payment());
    money("10", avalanche.timeline().get(1).payment());
    money("20", snowball.timeline().get(0).payment());
    money("60", snowball.timeline().get(1).payment());
    assertEquals(Status.MAX_MONTHS, avalanche.status());
    assertNull(avalanche.accounts().getFirst().payoffMonth());
  }

  @Test
  void unusedMinimumsSpillOverAndPaidMinimumsRollForward() {
    var result =
        run(
            List.of(debt("small", "5", "0", "10"), debt("large", "100", "0", "10")),
            Strategy.SNOWBALL,
            "10",
            10);
    money("5", result.timeline().get(0).payment());
    money("25", result.timeline().get(1).payment());
    money("30", result.timeline().get(2).payment());
    assertEquals(4, result.months());
    money("15", result.timeline().getLast().payment());
    money("105", result.totalPaid());
  }

  @Test
  void extraSpillsAcrossSeveralAccountsInTheSameMonth() {
    var result =
        run(
            List.of(
                debt("a", "10", "0", "0"), debt("b", "20", "0", "0"), debt("c", "30", "0", "0")),
            Strategy.SNOWBALL,
            "100",
            1);
    assertEquals(Status.PAID_OFF, result.status());
    assertEquals(3, result.timeline().size());
    money("60", result.totalPaid());
  }

  @Test
  void zeroBudgetAndInterestOnlyAreExplicitNotInfiniteLoops() {
    var unpaid = run(List.of(debt("a", "100", "0.12", "0")), Strategy.AVALANCHE, "0", 7);
    assertEquals(Status.NON_AMORTIZING, unpaid.status());
    assertEquals(0, unpaid.months());
    assertTrue(unpaid.timeline().isEmpty());
    var fixed = run(List.of(debt("a", "100", "0.12", "1")), Strategy.SNOWBALL, "0", 100);
    assertEquals(Status.NON_AMORTIZING, fixed.status());
    assertEquals(1, fixed.months());
    money("100", fixed.remainingBalance());
  }

  @Test
  void negativeAmortizationIsBoundedAndNotClampedAway() {
    var result = run(List.of(debt("a", "100", "0.24", "1")), Strategy.AVALANCHE, "0", 3);
    assertEquals(Status.MAX_MONTHS, result.status());
    assertEquals(3, result.months());
    assertTrue(result.remainingBalance().compareTo(n("100")) > 0);
    money("-1", result.timeline().getFirst().principalPaid());
  }

  @Test
  void growingAccountCanRecoverWhenAnotherMinimumIsFreed() {
    var result =
        run(
            List.of(debt("growing", "100", "0.24", "1"), debt("short", "20", "0", "20")),
            Strategy.AVALANCHE,
            "0",
            20);
    assertEquals(Status.PAID_OFF, result.status());
    money("101", result.timeline().getFirst().closingBalance());
    money("21", result.timeline().get(2).payment());
  }

  @Test
  void halfEvenInterestAndEightDecimalAmountsAreExplicit() {
    var result = run(List.of(debt("a", "1", "0.06", "1")), Strategy.AVALANCHE, "0", 1);
    money("0.00", result.totalInterest()); // 0.005 is the half-even tie.
    var fine =
        calculate(
            new Request(
                List.of(debt("a", "0.00000003", "0", "0.00000001")),
                Strategy.SNOWBALL,
                n("0"),
                10,
                8));
    assertEquals(3, fine.months());
    money("0.00000003", fine.totalPaid());
  }

  @Test
  void emptyAndInitiallyPaidAccountsNeedNoMonthsOrBudget() {
    assertEquals(Status.PAID_OFF, run(List.of(), Strategy.SNOWBALL, "0", 1).status());
    var result =
        run(
            List.of(debt("paid", "0", "0.5", "999"), debt("live", "10", "0", "1")),
            Strategy.SNOWBALL,
            "0",
            1);
    assertEquals(0, result.accounts().getFirst().payoffMonth());
    assertEquals(1, result.timeline().size());
    money("1", result.totalPaid());
  }

  @Test
  void tiesAreStableAndInputsAndOutputsAreImmutable() {
    var source = new ArrayList<>(List.of(debt("z", "10", "0", "0"), debt("a", "10", "0", "0")));
    var request = new Request(source, Strategy.AVALANCHE, n("5"), 1);
    source.clear();
    var result = calculate(request);
    money("5", result.timeline().getFirst().payment());
    money("0", result.timeline().getLast().payment());
    assertEquals(result, calculate(request));
    assertThrows(UnsupportedOperationException.class, () -> result.timeline().clear());
    assertThrows(UnsupportedOperationException.class, () -> result.accounts().clear());
  }

  @Test
  void accountingConservationAndMonthlyBudgetHoldAcrossStrategies() {
    var debts =
        List.of(
            debt("a", "1534.89", "0.2799", "42.17"),
            debt("b", "379.11", "0.0475", "17.83"),
            debt("c", "45.67", "0", "0"));
    for (var strategy : Strategy.values()) {
      var result = run(debts, strategy, "80", 120);
      assertEquals(Status.PAID_OFF, result.status());
      BigDecimal interest = n("0"), paid = n("0");
      var prior = new java.util.HashMap<String, BigDecimal>();
      debts.forEach(d -> prior.put(d.id(), d.balance()));
      for (var row : result.timeline()) {
        assertEquals(0, prior.get(row.debtId()).compareTo(row.openingBalance()));
        assertEquals(
            0,
            row.openingBalance()
                .add(row.interest())
                .subtract(row.payment())
                .compareTo(row.closingBalance()));
        assertTrue(row.closingBalance().signum() >= 0);
        assertTrue(row.payment().signum() >= 0);
        prior.put(row.debtId(), row.closingBalance());
        interest = interest.add(row.interest());
        paid = paid.add(row.payment());
      }
      assertEquals(0, interest.compareTo(result.totalInterest()));
      assertEquals(0, paid.compareTo(result.totalPaid()));
      money("1959.67", paid.subtract(interest).add(result.remainingBalance()));
      for (int month = 1; month <= result.months(); month++) {
        int current = month;
        var payment =
            result.timeline().stream()
                .filter(p -> p.month() == current)
                .map(Payment::payment)
                .reduce(n("0"), BigDecimal::add);
        assertTrue(payment.compareTo(n("140")) <= 0);
        if (month < result.months()) money("140", payment);
      }
    }
  }

  @Test
  void alreadyPaidPortfoliosTakeZeroMonthsEvenWithAnExtraPool() {
    for (var debts : List.of(List.<Debt>of(), List.of(debt("a", "0", "0.12", "10")))) {
      var result = run(debts, Strategy.AVALANCHE, "100", 12);
      assertEquals(Status.PAID_OFF, result.status());
      assertEquals(0, result.months());
      assertTrue(result.timeline().isEmpty());
      money("0", result.totalInterest());
      money("0", result.totalPaid());
    }
  }

  @Test
  void invalidInputsAreRejectedInsteadOfSilentlyRounded() {
    assertThrows(IllegalArgumentException.class, () -> debt("a", "-1", "0", "0"));
    assertThrows(IllegalArgumentException.class, () -> debt("a", "1", "-0.1", "0"));
    assertThrows(IllegalArgumentException.class, () -> debt("a", "1", "0", "-1"));
    assertThrows(IllegalArgumentException.class, () -> debt(" ", "1", "0", "0"));
    var debts = List.of(debt("a", "1", "0", "0"));
    assertThrows(IllegalArgumentException.class, () -> run(debts, Strategy.SNOWBALL, "-1", 1));
    assertThrows(IllegalArgumentException.class, () -> run(debts, Strategy.SNOWBALL, "0", 0));
    assertThrows(IllegalArgumentException.class, () -> run(debts, Strategy.SNOWBALL, "0.001", 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> run(List.of(debt("a", "0.001", "0", "0")), Strategy.SNOWBALL, "0", 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> run(List.of(debts.getFirst(), debts.getFirst()), Strategy.SNOWBALL, "0", 1));
    assertThrows(
        IllegalArgumentException.class, () -> new Request(debts, Strategy.SNOWBALL, n("0"), 1, 9));
  }
}
