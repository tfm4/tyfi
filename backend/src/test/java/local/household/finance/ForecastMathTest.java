package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

class ForecastMathTest {
  @Test
  void forecastUsesExactSignedFlowsAndFindsFirstDeficit() {
    LocalDate start = LocalDate.of(2026, 1, 1);
    var id = UUID.randomUUID();
    var result =
        ForecastMath.project(
            start,
            3,
            new BigDecimal("0.1"),
            List.of(
                new ForecastMath.Event(
                    start.plusDays(1), "Income", id, "PLAN", new BigDecimal("0.2")),
                new ForecastMath.Event(
                    start.plusDays(2), "Bill", id, "BILL", new BigDecimal("-0.31"))));
    assertEquals("-0.01", result.closingBalance());
    assertEquals(start.plusDays(2), result.firstNegativeDate());
    assertEquals("0.3", result.days().getFirst().balance());
  }

  @Test
  void schedulePreservesMonthEndAndLeapYearAnchors() {
    assertEquals(
        List.of(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31)),
        ForecastMath.Cadence.MONTHLY.dates(
            LocalDate.of(2026, 1, 31), LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31)));
    assertEquals(
        List.of(LocalDate.of(2028, 2, 29)),
        ForecastMath.Cadence.ANNUAL.dates(
            LocalDate.of(2024, 2, 29), LocalDate.of(2028, 1, 1), LocalDate.of(2028, 12, 31)));
  }

  @Test
  void biweeklyAndOneTimeDoNotBecomeMonthly() {
    LocalDate d = LocalDate.of(2026, 1, 1);
    assertEquals(
        List.of(d, d.plusDays(14), d.plusDays(28)),
        ForecastMath.Cadence.BIWEEKLY.dates(d, d, d.plusDays(30)));
    assertEquals(List.of(), ForecastMath.Cadence.ONCE.dates(d, d.plusDays(1), d.plusDays(30)));
  }

  @Test
  void oldAnchorsAdvanceWithoutDuplicatingPastPayments() {
    var from = LocalDate.of(2026, 3, 1);
    assertEquals(
        List.of(LocalDate.of(2026, 3, 31)),
        ForecastMath.Cadence.MONTHLY.dates(LocalDate.of(2000, 1, 31), from, from.plusDays(30)));
  }

  @Test
  void invalidForecastHorizonAndOutOfRangeFlowsAreRejected() {
    LocalDate d = LocalDate.now();
    assertThrows(
        IllegalArgumentException.class,
        () -> ForecastMath.project(d, 366, BigDecimal.ZERO, List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ForecastMath.project(
                d,
                3,
                BigDecimal.ZERO,
                List.of(
                    new ForecastMath.Event(
                        d, "Today", UUID.randomUUID(), "PLAN", BigDecimal.ONE))));
  }

  @Test
  void negativeOpeningIsAlreadyAtRisk() {
    var d = LocalDate.now();
    assertEquals(
        d, ForecastMath.project(d, 1, new BigDecimal("-1"), List.of()).firstNegativeDate());
  }

  @Test
  void anomalyMedianIsPreciseAndNeedsThreeObservations() {
    var small = List.of(new BigDecimal("10.00000001"), new BigDecimal("10.00000002"));
    assertEquals(0, new BigDecimal("10.000000015").compareTo(ForecastMath.median(small)));
    assertFalse(ForecastMath.unusual(new BigDecimal("100"), small));
    assertTrue(
        ForecastMath.unusual(
            new BigDecimal("60"),
            List.of(new BigDecimal("10"), new BigDecimal("20"), new BigDecimal("30"))));
    assertFalse(
        ForecastMath.unusual(
            new BigDecimal("5"), List.of(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE)));
  }
}
