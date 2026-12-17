package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class InvestmentMathTest {
  final LocalDate start = LocalDate.of(2026, 1, 1), end = start.plusDays(30);

  BigDecimal n(String s) {
    return new BigDecimal(s);
  }

  InvestmentMath.Assumptions assumptions(
      String balance,
      String contribution,
      String returns,
      String inflation,
      String spending,
      String pension,
      int pensionAge) {
    return new InvestmentMath.Assumptions(
        "USD",
        40,
        41,
        43,
        balance,
        contribution,
        returns,
        inflation,
        "4",
        spending,
        pension,
        pensionAge,
        "0",
        67);
  }

  @Test
  void depositsAreNotReturns() {
    var p =
        InvestmentMath.performance(
            start,
            end,
            n("1000"),
            n("1500"),
            List.of(new InvestmentMath.Flow(start.plusDays(15), n("500"))));
    assertEquals("0", p.gain());
    assertEquals("0", p.estimatedReturnPercent());
  }

  @Test
  void withdrawalsAndWeightedCapitalAreHandledExactly() {
    var p =
        InvestmentMath.performance(
            start,
            end,
            n("1000"),
            n("850"),
            List.of(new InvestmentMath.Flow(start.plusDays(15), n("-200"))));
    assertEquals("50", p.gain());
    assertEquals("5.55555556", p.estimatedReturnPercent());
  }

  @Test
  void retainedDividendIsOnlyCountedOnce() {
    var p = InvestmentMath.performance(start, end, n("1000"), n("1010"), List.of());
    assertEquals("10", p.gain());
    assertEquals("1", p.estimatedReturnPercent());
  }

  @Test
  void nonpositiveWeightedCapitalHasNoReturn() {
    var p =
        InvestmentMath.performance(
            start, end, n("0"), n("50"), List.of(new InvestmentMath.Flow(end, n("50"))));
    assertNull(p.estimatedReturnPercent());
    assertEquals("0", p.gain());
  }

  @Test
  void openingDateFlowIsExcludedAndInvalidPeriodsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            InvestmentMath.performance(
                start, end, n("1"), n("1"), List.of(new InvestmentMath.Flow(start, n("1")))));
    assertThrows(
        IllegalArgumentException.class,
        () -> InvestmentMath.performance(start, start, n("1"), n("1"), List.of()));
  }

  @Test
  void contributionsStopAtRetirementAndPointsAreUnique() {
    var p = InvestmentMath.project(assumptions("1000", "100", "0", "0", "0", "0", 65));
    assertEquals("2200", p.retirementBalance());
    assertEquals(4, p.points().size());
    assertEquals("1200", p.points().getLast().cumulativeContributions());
    assertEquals("2200", p.points().getLast().nominalBalance());
    assertNull(p.depletionAge());
  }

  @Test
  void preciseDecimalsNeverBecomeBinaryMoney() {
    var p = InvestmentMath.project(assumptions("0.00000001", "0.1", "0", "0", "0", "0", 65));
    assertEquals("1.20000001", p.retirementBalance());
  }

  @Test
  void inflationReducesRealPurchasingPower() {
    var p = InvestmentMath.project(assumptions("1000", "0", "0", "12", "0", "0", 65));
    assertTrue(n(p.retirementRealBalance()).compareTo(n("1000")) < 0);
    assertEquals("1000", p.retirementBalance());
  }

  @Test
  void pensionStartsAtEnteredAgeAndSpendingCanDeplete() {
    var p = InvestmentMath.project(assumptions("1200", "0", "0", "0", "100", "100", 42));
    assertEquals(41, p.depletionAge());
    assertEquals("0", p.points().getLast().nominalBalance());
  }

  @Test
  void pensionCanCoverSpendingWithoutDepletion() {
    var p = InvestmentMath.project(assumptions("1200", "0", "0", "0", "100", "100", 41));
    assertNull(p.depletionAge());
    assertEquals("30000", p.financialIndependenceTargetToday());
    assertEquals("48", p.retirementAnnualWithdrawalToday());
  }

  @Test
  void invalidAssumptionsAreRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> InvestmentMath.project(assumptions("1000", "-1", "0", "0", "0", "0", 65)));
    assertThrows(
        IllegalArgumentException.class,
        () -> InvestmentMath.project(assumptions("1000", "0", "51", "0", "0", "0", 65)));
    assertThrows(
        IllegalArgumentException.class,
        () -> InvestmentMath.project(assumptions("1000", "0", "0", "-1", "0", "0", 65)));
  }

  @Test
  void retirementNowUsesStartingBalance() {
    var a =
        new InvestmentMath.Assumptions(
            "EUR", 65, 65, 66, "1000", "1000", "0", "0", "4", "10", "0", 65, "0", 67);
    var p = InvestmentMath.project(a);
    assertEquals("1000", p.retirementBalance());
    assertEquals("880", p.points().getLast().nominalBalance());
    assertEquals("0", p.points().getLast().cumulativeContributions());
  }
}
