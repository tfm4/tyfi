package local.household.finance;

import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

public final class ForecastMath {
  private ForecastMath() {}

  public enum Cadence {
    ONCE,
    WEEKLY,
    BIWEEKLY,
    MONTHLY,
    QUARTERLY,
    ANNUAL;

    LocalDate occurrence(LocalDate anchor, long n) {
      return switch (this) {
        case ONCE -> anchor;
        case WEEKLY -> anchor.plusWeeks(n);
        case BIWEEKLY -> anchor.plusWeeks(n * 2);
        case MONTHLY -> anchor.plusMonths(n);
        case QUARTERLY -> anchor.plusMonths(n * 3);
        case ANNUAL -> anchor.plusYears(n);
      };
    }

    public List<LocalDate> dates(LocalDate anchor, LocalDate from, LocalDate to) {
      if (anchor == null
          || from == null
          || to == null
          || to.isBefore(from)
          || ChronoUnit.DAYS.between(from, to) > 365)
        throw new IllegalArgumentException("Schedule range must be ordered and at most 366 days");
      if (this == ONCE)
        return !anchor.isBefore(from) && !anchor.isAfter(to) ? List.of(anchor) : List.of();
      long index =
          Math.max(
              0,
              switch (this) {
                case WEEKLY -> ChronoUnit.DAYS.between(anchor, from) / 7;
                case BIWEEKLY -> ChronoUnit.DAYS.between(anchor, from) / 14;
                case MONTHLY ->
                    ChronoUnit.MONTHS.between(anchor.withDayOfMonth(1), from.withDayOfMonth(1));
                case QUARTERLY ->
                    ChronoUnit.MONTHS.between(anchor.withDayOfMonth(1), from.withDayOfMonth(1)) / 3;
                case ANNUAL -> (long) from.getYear() - anchor.getYear();
                default -> 0;
              });
      var out = new ArrayList<LocalDate>();
      for (LocalDate date = occurrence(anchor, index);
          !date.isAfter(to);
          date = occurrence(anchor, ++index)) if (!date.isBefore(from)) out.add(date);
      return List.copyOf(out);
    }
  }

  public record Event(
      LocalDate date, String name, UUID accountId, String source, BigDecimal amount) {}

  public record Day(LocalDate date, String income, String outflow, String balance) {}

  public record Result(
      List<Day> days, String closingBalance, String lowestBalance, LocalDate firstNegativeDate) {}

  public static Result project(LocalDate start, int days, BigDecimal opening, List<Event> events) {
    if (days < 1 || days > 365)
      throw new IllegalArgumentException("Forecast horizon must be 1–365 days");
    Map<LocalDate, List<Event>> grouped = new HashMap<>();
    for (var e : events) {
      if (!e.date().isAfter(start) || e.date().isAfter(start.plusDays(days)))
        throw new IllegalArgumentException("Forecast event outside horizon");
      grouped.computeIfAbsent(e.date(), k -> new ArrayList<>()).add(e);
    }
    var result = new ArrayList<Day>();
    BigDecimal balance = opening, lowest = opening;
    LocalDate negative = opening.signum() < 0 ? start : null;
    for (int i = 1; i <= days; i++) {
      LocalDate date = start.plusDays(i);
      BigDecimal income = BigDecimal.ZERO, outflow = BigDecimal.ZERO;
      for (var e : grouped.getOrDefault(date, List.of()))
        if (e.amount().signum() > 0) income = income.add(e.amount());
        else outflow = outflow.subtract(e.amount());
      balance = balance.add(income).subtract(outflow);
      lowest = lowest.min(balance);
      if (negative == null && balance.signum() < 0) negative = date;
      result.add(new Day(date, Money.text(income), Money.text(outflow), Money.text(balance)));
    }
    return new Result(result, Money.text(balance), Money.text(lowest), negative);
  }

  public static BigDecimal median(List<BigDecimal> values) {
    if (values.isEmpty()) throw new IllegalArgumentException("Median needs observations");
    var sorted = values.stream().sorted().toList();
    int m = sorted.size() / 2;
    return sorted.size() % 2 == 1
        ? sorted.get(m)
        : sorted.get(m - 1).add(sorted.get(m)).divide(new BigDecimal("2"));
  }

  public static boolean unusual(BigDecimal amount, List<BigDecimal> previous) {
    if (previous.size() < 3) return false;
    BigDecimal median = median(previous);
    return median.signum() > 0
        && amount.compareTo(median.multiply(new BigDecimal("3"))) >= 0
        && amount.subtract(median).compareTo(new BigDecimal("25")) >= 0;
  }
}
