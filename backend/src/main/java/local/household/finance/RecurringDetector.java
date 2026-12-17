package local.household.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Component;

/** Pure recurrence inference. A match is evidence for review, never confirmation. */
@Component
public class RecurringDetector {
  public enum Frequency {
    WEEKLY,
    MONTHLY,
    QUARTERLY,
    ANNUAL;

    public int recencyDays() {
      return switch (this) {
        case WEEKLY -> 21;
        case MONTHLY -> 75;
        case QUARTERLY -> 120;
        case ANNUAL -> 425;
      };
    }

    public boolean recent(LocalDate last, LocalDate asOf) {
      return last != null && !last.isAfter(asOf) && !last.isBefore(asOf.minusDays(recencyDays()));
    }

    public LocalDate occurrence(LocalDate anchor, long index) {
      if (index < 0) throw new IllegalArgumentException("Negative occurrence");
      return switch (this) {
        case WEEKLY -> anchor.plusWeeks(index);
        case MONTHLY -> anchor.plusMonths(index);
        case QUARTERLY -> anchor.plusMonths(Math.multiplyExact(index, 3));
        case ANNUAL -> anchor.plusYears(index);
      };
    }

    public BigDecimal annualCost(BigDecimal amount) {
      return amount.multiply(
          switch (this) {
            case WEEKLY -> BigDecimal.valueOf(52);
            case MONTHLY -> BigDecimal.valueOf(12);
            case QUARTERLY -> BigDecimal.valueOf(4);
            case ANNUAL -> BigDecimal.ONE;
          });
    }

    public BigDecimal monthlyCost(BigDecimal amount) {
      return annualCost(amount).divide(BigDecimal.valueOf(12), 8, RoundingMode.HALF_UP);
    }

    public LocalDate onOrAfter(LocalDate anchor, LocalDate from) {
      if (!anchor.isBefore(from)) return anchor;
      long index =
          switch (this) {
            case WEEKLY -> ChronoUnit.DAYS.between(anchor, from) / 7;
            case MONTHLY ->
                ChronoUnit.MONTHS.between(anchor.withDayOfMonth(1), from.withDayOfMonth(1));
            case QUARTERLY ->
                ChronoUnit.MONTHS.between(anchor.withDayOfMonth(1), from.withDayOfMonth(1)) / 3;
            case ANNUAL -> (long) from.getYear() - anchor.getYear();
          };
      LocalDate result = occurrence(anchor, index);
      return result.isBefore(from) ? occurrence(anchor, index + 1) : result;
    }
  }

  public record Payment(
      UUID id,
      UUID accountId,
      String merchant,
      BigDecimal amount,
      String currency,
      LocalDate date) {}

  public record Candidate(
      String merchant,
      String merchantKey,
      UUID accountId,
      String currency,
      BigDecimal amount,
      Frequency frequency,
      LocalDate nextDate,
      List<Payment> payments) {}

  private record Key(String merchant, UUID accountId, String currency) {}

  public static String merchantKey(String merchant) {
    return merchant.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
  }

  public List<Candidate> detect(List<Payment> payments) {
    Map<Key, List<Payment>> groups = new LinkedHashMap<>();
    for (Payment p : payments) {
      if (p.merchant() == null || p.merchant().isBlank() || p.amount().signum() >= 0) continue;
      groups
          .computeIfAbsent(
              new Key(merchantKey(p.merchant()), p.accountId(), p.currency()),
              ignored -> new ArrayList<>())
          .add(p);
    }
    List<Candidate> result = new ArrayList<>();
    for (var entry : groups.entrySet()) {
      var rows = entry.getValue();
      rows.sort(Comparator.comparing(Payment::date).thenComparing(Payment::id));
      if (rows.size() < 3) continue;
      BigDecimal min =
          rows.stream().map(p -> p.amount().abs()).min(BigDecimal::compareTo).orElseThrow();
      BigDecimal max =
          rows.stream().map(p -> p.amount().abs()).max(BigDecimal::compareTo).orElseThrow();
      if (max.compareTo(min.multiply(new BigDecimal("1.20"))) > 0) continue;
      for (Frequency frequency : Frequency.values()) {
        boolean matches = true;
        for (int i = 1; i < rows.size(); i++) {
          LocalDate expected = frequency.occurrence(rows.get(i - 1).date(), 1);
          long tolerance =
              switch (frequency) {
                case WEEKLY -> 2;
                case MONTHLY -> 4;
                case QUARTERLY -> 7;
                case ANNUAL -> 10;
              };
          if (!rows.get(i).date().isAfter(rows.get(i - 1).date())
              || Math.abs(ChronoUnit.DAYS.between(expected, rows.get(i).date())) > tolerance) {
            matches = false;
            break;
          }
        }
        if (matches) {
          Payment last = rows.getLast();
          // Anchor to the first observation, not a clipped February date.
          LocalDate next = frequency.occurrence(rows.getFirst().date(), rows.size());
          if (!next.isAfter(last.date())) next = frequency.occurrence(last.date(), 1);
          result.add(
              new Candidate(
                  last.merchant(),
                  entry.getKey().merchant(),
                  last.accountId(),
                  last.currency(),
                  last.amount().abs(),
                  frequency,
                  next,
                  List.copyOf(rows)));
          break;
        }
      }
    }
    return List.copyOf(result);
  }
}
