package local.household.finance;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
/** Synthetic provider fixture. Excluded from the shipped application. */
public class MockProvider implements FinancialProvider {
  public String id() {
    return "mock";
  }

  public Set<String> capabilities() {
    return Set.of("BALANCES", "TRANSACTIONS", "SYNTHETIC");
  }

  public Delta fetch(UUID connection, String token, String cursor) {
    if (!"synthetic-only".equals(token)) throw new ProviderFailure(true, 0);
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    Instant asOf = today.atStartOfDay().toInstant(ZoneOffset.UTC);
    var accounts =
        List.of(
            new RemoteAccount(
                "checking",
                "Demo · Household checking",
                "CHECKING",
                "USD",
                new BigDecimal("12840.26"),
                asOf),
            new RemoteAccount(
                "savings",
                "Demo · Emergency savings",
                "SAVINGS",
                "USD",
                new BigDecimal("24500.00"),
                asOf),
            new RemoteAccount(
                "card",
                "Demo · Everyday card",
                "CREDIT_CARD",
                "USD",
                new BigDecimal("1426.71"),
                asOf),
            new RemoteAccount(
                "tsp", "Demo · TSP estimate", "TSP", "USD", new BigDecimal("86420.18"), asOf));
    List<Entry> entries = new ArrayList<>();
    // Stable identities and dates make repeated imports idempotent; all amounts are synthetic.
    for (int m = 0; m < 6; m++) {
      LocalDate start = today.minusMonths(m).withDayOfMonth(1);
      entries.add(
          entry(
              "checking",
              "pay-" + start,
              start,
              "Household payroll",
              "6400.00",
              "INCOME",
              "uncategorized"));
      entries.add(
          entry("checking", "rent-" + start, start, "Home rent", "-1850.00", "EXPENSE", "housing"));
      for (int w = 0; w < 4; w++) {
        LocalDate day = start.plusDays(w * 7 + 1);
        if (!day.isAfter(today))
          entries.add(
              entry(
                  "card",
                  "grocery-" + day,
                  day,
                  "Whole Foods Market",
                  "-112.45",
                  "EXPENSE",
                  "groceries"));
      }
      if (!start.plusDays(4).isAfter(today))
        entries.add(
            entry(
                "card",
                "dining-" + start,
                start.plusDays(4),
                "Neighborhood kitchen",
                "-86.20",
                "EXPENSE",
                "restaurants"));
      if (!start.plusDays(6).isAfter(today))
        entries.add(
            entry(
                "checking",
                "utility-" + start,
                start.plusDays(6),
                "City utilities",
                "-164.80",
                "EXPENSE",
                "utilities"));
    }
    List<BalanceObservation> history = new ArrayList<>();
    for (var account : accounts) {
      for (int m = 1; m <= 5; m++) {
        BigDecimal step =
            switch (account.id()) {
              case "checking" -> new BigDecimal("250");
              case "savings" -> new BigDecimal("500");
              case "tsp" -> new BigDecimal("1800");
              default -> new BigDecimal("-25");
            };
        history.add(
            new BalanceObservation(
                account.id(),
                account.balance().subtract(step.multiply(BigDecimal.valueOf(m))),
                today.minusMonths(m).withDayOfMonth(1).atStartOfDay().toInstant(ZoneOffset.UTC)));
      }
    }
    return new Delta(accounts, entries, List.of(), today.toString(), history);
  }

  private Entry entry(
      String a, String id, LocalDate date, String name, String amount, String kind, String cat) {
    return new Entry(
        a,
        id,
        null,
        date,
        name,
        new BigDecimal(amount),
        "USD",
        "POSTED",
        kind,
        cat,
        "{\"synthetic\":true}");
  }
}
