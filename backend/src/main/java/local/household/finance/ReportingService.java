package local.household.finance;

import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ReportingService {
  private final JdbcTemplate db;
  private final HistorySnapshotService snapshots;
  private final ZoneId zone;

  public ReportingService(
      JdbcTemplate db, HistorySnapshotService snapshots, @Value("${finance.zone}") String zone) {
    this.db = db;
    this.snapshots = snapshots;
    this.zone = ZoneId.of(zone);
  }

  private BigDecimal convert(
      BigDecimal amount, String currency, LocalDate date, Set<String> missing) {
    if (currency.equals("USD")) return amount;
    var rates =
        db.queryForList(
            "select rate,rate_date from exchange_rate where base=? and quote='USD' and rate_date<=?"
                + " order by rate_date desc,source limit 1",
            currency,
            date);
    if (rates.isEmpty()) {
      missing.add(currency + " on " + date);
      return BigDecimal.ZERO;
    }
    return amount.multiply((BigDecimal) rates.getFirst().get("rate"));
  }

  @org.springframework.transaction.annotation.Transactional
  public Map<String, Object> dashboard() {
    db.execute("select pg_advisory_xact_lock(418204)");
    LocalDate today = LocalDate.now(zone), month = today.withDayOfMonth(1);
    Set<String> missing = new TreeSet<>();
    BigDecimal assets = BigDecimal.ZERO, liabilities = BigDecimal.ZERO, cash = BigDecimal.ZERO;
    for (var a :
        db.queryForList(
            "select type,currency,balance,credit_balance from account where included and not archived")) {
      BigDecimal value =
          convert((BigDecimal) a.get("balance"), (String) a.get("currency"), today, missing);
      BigDecimal credit = (BigDecimal) a.get("credit_balance");
      if (credit.signum() > 0)
        assets = assets.add(convert(credit, (String) a.get("currency"), today, missing));
      if (Money.LIABILITIES.contains(a.get("type"))) liabilities = liabilities.add(value);
      else assets = assets.add(value);
      if (Set.of("CHECKING", "SAVINGS", "CASH").contains(a.get("type"))) cash = cash.add(value);
    }
    BigDecimal income = BigDecimal.ZERO, spending = BigDecimal.ZERO, groceries = BigDecimal.ZERO;
    Map<String, BigDecimal> categories = new TreeMap<>();
    for (var t :
        db.queryForList(
            "select amount,currency,booked_on,kind,category_id from ledger_component where"
                + " status='POSTED' and duplicate_of is null and kind<>'TRANSFER' and booked_on"
                + " between ? and ?",
            month,
            today)) {
      BigDecimal value =
          convert(
              (BigDecimal) t.get("amount"),
              (String) t.get("currency"),
              ((java.sql.Date) t.get("booked_on")).toLocalDate(),
              missing);
      if (t.get("kind").equals("INCOME")) income = income.add(value);
      else {
        BigDecimal expense = value.negate();
        spending = spending.add(expense);
        String cat = (String) t.get("category_id");
        categories.merge(cat, expense, BigDecimal::add);
        if (cat.equals("groceries")) groceries = groceries.add(expense);
      }
    }
    List<Map<String, String>> categoryTotals = new ArrayList<>();
    categories.forEach(
        (k, v) -> categoryTotals.add(Map.of("category", k, "amount", Money.text(v))));
    var history = snapshots.history();
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("currency", "USD");
    result.put("asOf", today.toString());
    result.put("month", month.toString());
    result.put("assets", Money.text(assets));
    result.put("liabilities", Money.text(liabilities));
    result.put("netWorth", Money.text(assets.subtract(liabilities)));
    result.put("cash", Money.text(cash));
    result.put("income", Money.text(income));
    result.put("spending", Money.text(spending));
    result.put("groceries", Money.text(groceries));
    result.put(
        "savingsRate",
        income.signum() > 0
            ? Money.text(
                income
                    .subtract(spending)
                    .divide(income, 8, RoundingMode.HALF_EVEN)
                    .multiply(new BigDecimal("100")))
            : null);
    List<Map<String, String>> monthly = new ArrayList<>();
    for (int i = 5; i >= 0; i--) {
      LocalDate start = month.minusMonths(i), end = start.plusMonths(1).minusDays(1);
      if (end.isAfter(today)) end = today;
      BigDecimal monthlyIncome = BigDecimal.ZERO, monthlySpending = BigDecimal.ZERO;
      for (var t :
          db.queryForList(
              "select amount,currency,booked_on,kind from ledger_component where status='POSTED'"
                  + " and duplicate_of is null and kind<>'TRANSFER' and booked_on between ? and ?",
              start,
              end)) {
        BigDecimal v =
            convert(
                (BigDecimal) t.get("amount"),
                (String) t.get("currency"),
                ((java.sql.Date) t.get("booked_on")).toLocalDate(),
                missing);
        if (t.get("kind").equals("INCOME")) monthlyIncome = monthlyIncome.add(v);
        else monthlySpending = monthlySpending.subtract(v);
      }
      monthly.add(
          Map.of(
              "month",
              start.toString().substring(0, 7),
              "income",
              Money.text(monthlyIncome),
              "spending",
              Money.text(monthlySpending)));
    }
    result.put(
        "balanceObservations",
        db.queryForList(
            "select a.id,a.name,a.balance_as_of,a.balance_source from account a where a.included"
                + " and not a.archived order by a.balance_as_of"));
    result.put(
        "staleAccounts",
        db.queryForList(
            "select a.id,a.name,a.balance_as_of from account a left join connection c on"
                + " c.id=a.connection_id where a.included and not a.archived and a.balance_as_of <"
                + " now()-coalesce(c.cadence_hours,24)*interval '1 hour' order by"
                + " a.balance_as_of"));
    result.put("monthly", monthly);
    result.put("categories", categoryTotals);
    result.put("history", history);
    result.put("missingRates", missing);
    result.put("complete", missing.isEmpty());
    return result;
  }
}
