package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import local.household.finance.RecurringDetector.*;
import org.junit.jupiter.api.Test;

class RecurringDetectorTest {
  private final RecurringDetector detector = new RecurringDetector();
  private final UUID account = UUID.randomUUID();

  private Payment payment(String date, String amount) {
    return new Payment(
        UUID.randomUUID(),
        account,
        " Stream  Service ",
        new BigDecimal(amount),
        "EUR",
        LocalDate.parse(date));
  }

  @Test
  void monthlyInferenceUsesActualPriceAndPreservesMonthEnd() {
    var rows =
        List.of(
            payment("2024-01-31", "-10"),
            payment("2024-02-29", "-10"),
            payment("2024-03-31", "-11"));
    Candidate c = detector.detect(rows).getFirst();
    assertEquals(Frequency.MONTHLY, c.frequency());
    assertEquals(LocalDate.parse("2024-04-30"), c.nextDate());
    assertEquals("stream service", c.merchantKey());
    assertEquals(new BigDecimal("11"), c.amount());
    assertEquals(rows, c.payments());
  }

  @Test
  void requiresThreeSimilarOutflowsAndRegularIntervals() {
    assertTrue(
        detector
            .detect(List.of(payment("2025-01-01", "-10"), payment("2025-02-01", "-10")))
            .isEmpty());
    assertTrue(
        detector
            .detect(
                List.of(
                    payment("2025-01-01", "-10"),
                    payment("2025-02-01", "-30"),
                    payment("2025-03-01", "-10")))
            .isEmpty());
    assertTrue(
        detector
            .detect(
                List.of(
                    payment("2025-01-01", "-10"),
                    payment("2025-02-01", "10"),
                    payment("2025-03-01", "-10")))
            .isEmpty());
    assertTrue(
        detector
            .detect(
                List.of(
                    payment("2025-01-01", "-10"),
                    payment("2025-01-01", "-10"),
                    payment("2025-02-01", "-10")))
            .isEmpty());
    assertTrue(
        detector
            .detect(
                List.of(
                    payment("2025-01-01", "-10"),
                    payment("2025-01-15", "-10"),
                    payment("2025-03-20", "-10")))
            .isEmpty());
  }

  @Test
  void separatesAccountCurrencyAndMerchant() {
    Payment first = payment("2025-01-01", "-10");
    Payment second = payment("2025-02-01", "-10");
    for (Payment third :
        List.of(
            new Payment(
                UUID.randomUUID(),
                UUID.randomUUID(),
                first.merchant(),
                first.amount(),
                "EUR",
                LocalDate.parse("2025-03-01")),
            new Payment(
                UUID.randomUUID(),
                account,
                first.merchant(),
                first.amount(),
                "USD",
                LocalDate.parse("2025-03-01")),
            new Payment(
                UUID.randomUUID(),
                account,
                "Different",
                first.amount(),
                "EUR",
                LocalDate.parse("2025-03-01")))) {
      assertTrue(detector.detect(List.of(first, second, third)).isEmpty());
    }
  }

  @Test
  void recognizesAllSupportedFrequencies() {
    for (Frequency frequency : Frequency.values()) {
      LocalDate anchor = LocalDate.parse("2020-01-31");
      List<Payment> payments = new ArrayList<>();
      for (int i = 0; i < 3; i++)
        payments.add(payment(frequency.occurrence(anchor, i).toString(), "-19.99999999"));
      assertEquals(frequency, detector.detect(payments).getFirst().frequency());
    }
  }

  @Test
  void calendarKeepsMonthEndAndLeapDayWithoutDrift() {
    LocalDate jan31 = LocalDate.parse("2024-01-31");
    assertEquals(LocalDate.parse("2024-03-31"), Frequency.MONTHLY.occurrence(jan31, 2));
    assertEquals(
        LocalDate.parse("2024-03-31"),
        Frequency.MONTHLY.onOrAfter(jan31, LocalDate.parse("2024-03-01")));
    assertEquals(
        LocalDate.parse("2024-04-30"),
        Frequency.MONTHLY.onOrAfter(jan31, LocalDate.parse("2024-04-01")));
    LocalDate leap = LocalDate.parse("2024-02-29");
    assertEquals(LocalDate.parse("2028-02-29"), Frequency.ANNUAL.occurrence(leap, 4));
    assertEquals(
        LocalDate.parse("2025-02-28"),
        Frequency.ANNUAL.onOrAfter(leap, LocalDate.parse("2025-01-01")));
    assertEquals(LocalDate.parse("2024-07-31"), Frequency.QUARTERLY.occurrence(jan31, 2));
  }

  @Test
  void costsUseDecimalArithmetic() {
    assertEquals(new BigDecimal("520.52"), Frequency.WEEKLY.annualCost(new BigDecimal("10.01")));
    assertEquals(
        new BigDecimal("43.37666667"), Frequency.WEEKLY.monthlyCost(new BigDecimal("10.01")));
    assertEquals(
        new BigDecimal("2.50250000"), Frequency.QUARTERLY.monthlyCost(new BigDecimal("7.5075")));
    assertEquals(
        new BigDecimal("0.00000001"), Frequency.ANNUAL.monthlyCost(new BigDecimal("0.00000012")));
  }

  @Test
  void recencyBoundariesDifferByCadenceAndDoNotAcceptFutureObservations() {
    LocalDate now = LocalDate.parse("2026-11-21");
    for (Frequency f : Frequency.values()) {
      assertTrue(f.recent(now.minusDays(f.recencyDays()), now));
      assertFalse(f.recent(now.minusDays(f.recencyDays() + 1), now));
      assertFalse(f.recent(now.plusDays(1), now));
      assertFalse(f.recent(null, now));
    }
    assertTrue(Frequency.ANNUAL.recent(now.minusMonths(13), now));
    assertFalse(Frequency.MONTHLY.recent(now.minusMonths(13), now));
  }
}
