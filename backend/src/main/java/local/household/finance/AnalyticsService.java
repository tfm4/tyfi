package local.household.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Native-currency analytics over effective components; never performs currency conversion. */
@Service
public class AnalyticsService {
  private final JdbcTemplate db;
  private final ZoneId zone;

  public AnalyticsService(JdbcTemplate db, @Value("${finance.zone:Europe/Berlin}") String zone) {
    this.db = db;
    this.zone = ZoneId.of(zone);
  }

  public record CategoryAmount(String category, String currency, String amount) {}

  public record MerchantAmount(String merchant, String currency, String amount) {}

  public record CurrencyAmount(String currency, String amount) {}

  public record Monthly(String month, String currency, String income, String spending) {}

  public record GroceryMonth(String month, String currency, String amount) {}

  public record Average(String currency, int months, String amount) {}

  public record Groceries(
      List<CurrencyAmount> current,
      List<CurrencyAmount> previous,
      List<MerchantAmount> merchants,
      List<GroceryMonth> history,
      List<Average> averages,
      String currentLabel,
      LocalDate currentFrom,
      LocalDate currentTo,
      String previousLabel,
      LocalDate previousFrom,
      LocalDate previousTo) {}

  public record Spending(
      List<CategoryAmount> byCategory,
      List<MerchantAmount> byMerchant,
      List<Monthly> monthly,
      Groceries groceries) {}

  // A stable database snapshot keeps the requested-period and grocery sections consistent.
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Spending spending(LocalDate from, LocalDate to) {
    if (from == null
        || to == null
        || to.isBefore(from)
        || to.toEpochDay() - from.toEpochDay() > 3660
        || to.isAfter(from.plusYears(10))) {
      throw new IllegalArgumentException("Date range must be ordered and no longer than ten years");
    }
    var categories = new ArrayList<CategoryAmount>();
    var merchants = new ArrayList<MerchantAmount>();
    // Aggregate in PostgreSQL numeric, retrieve as BigDecimal, serialize via Money.text.
    var totals =
        db.query(
            """
            with components as (
              select category_id,merchant,currency,booked_on,kind,amount
              from ledger_component where status='POSTED' and duplicate_of is null
              and kind in ('EXPENSE','REFUND','INCOME') and currency in ('EUR','USD')
              and booked_on between ? and ?
            )
            select 'category' as dimension,category_id as label,currency,
              0::numeric as income,-sum(amount) as spending
              from components where kind in ('EXPENSE','REFUND') group by category_id,currency
            union all
            select 'merchant',merchant,currency,0::numeric,-sum(amount)
              from components where kind in ('EXPENSE','REFUND') group by merchant,currency
            union all
            select 'month',to_char(booked_on,'YYYY-MM'),currency,
              sum(case when kind='INCOME' then amount else 0 end),
              sum(case when kind in ('EXPENSE','REFUND') then -amount else 0 end)
              from components group by to_char(booked_on,'YYYY-MM'),currency
            order by dimension,label,currency
            """,
            (rs, row) ->
                new Total(
                    rs.getString("dimension"),
                    rs.getString("label"),
                    rs.getString("currency"),
                    rs.getBigDecimal("income"),
                    rs.getBigDecimal("spending")),
            from,
            to);
    Map<String, Total> monthTotals = new TreeMap<>();
    for (Total total : totals) {
      switch (total.dimension()) {
        case "category" ->
            categories.add(
                new CategoryAmount(total.label(), total.currency(), Money.text(total.spending())));
        case "merchant" ->
            merchants.add(
                new MerchantAmount(total.label(), total.currency(), Money.text(total.spending())));
        case "month" -> monthTotals.put(total.label() + "/" + total.currency(), total);
        default -> throw new IllegalStateException("Unknown analytics dimension");
      }
    }
    List<String> reportCurrencies =
        totals.stream().map(Total::currency).distinct().sorted().toList();
    if (reportCurrencies.isEmpty()) reportCurrencies = List.of("USD");
    var monthly = new ArrayList<Monthly>();
    YearMonth last = YearMonth.from(to);
    for (YearMonth month = YearMonth.from(from);
        !month.isAfter(last);
        month = month.plusMonths(1)) {
      for (String currency : reportCurrencies) {
        Total total = monthTotals.get(month + "/" + currency);
        monthly.add(
            new Monthly(
                month.toString(),
                currency,
                Money.text(total == null ? BigDecimal.ZERO : total.income()),
                Money.text(total == null ? BigDecimal.ZERO : total.spending())));
      }
    }
    return new Spending(categories, merchants, monthly, groceries(LocalDate.now(zone)));
  }

  private record Total(
      String dimension, String label, String currency, BigDecimal income, BigDecimal spending) {}

  private record GroceryTotal(
      YearMonth month, String merchant, String currency, BigDecimal amount) {}

  /** Grocery windows are independent of the requested general spending interval. */
  private Groceries groceries(LocalDate today) {
    YearMonth currentMonth = YearMonth.from(today);
    YearMonth previousMonth = currentMonth.minusMonths(1);
    var totals =
        db.query(
            """
            select to_char(booked_on,'YYYY-MM') as month,merchant,currency,-sum(amount) as amount
            from ledger_component where status='POSTED' and duplicate_of is null
              and kind in ('EXPENSE','REFUND') and category_id='groceries'
              and currency in ('EUR','USD') and booked_on between ? and ?
            group by to_char(booked_on,'YYYY-MM'),merchant,currency order by month,merchant,currency
            """,
            (rs, row) ->
                new GroceryTotal(
                    YearMonth.parse(rs.getString("month")),
                    rs.getString("merchant"),
                    rs.getString("currency"),
                    rs.getBigDecimal("amount")),
            currentMonth.minusMonths(12).atDay(1),
            today);
    List<String> groceryCurrencies =
        totals.stream().map(GroceryTotal::currency).distinct().sorted().toList();
    if (groceryCurrencies.isEmpty()) groceryCurrencies = List.of("USD");
    Map<String, BigDecimal> monthly = new TreeMap<>();
    var merchants = new ArrayList<MerchantAmount>();
    for (GroceryTotal total : totals) {
      monthly.merge(total.month() + "/" + total.currency(), total.amount(), BigDecimal::add);
      if (total.month().equals(currentMonth)) {
        merchants.add(
            new MerchantAmount(total.merchant(), total.currency(), Money.text(total.amount())));
      }
    }
    var current = new ArrayList<CurrencyAmount>();
    var previous = new ArrayList<CurrencyAmount>();
    var history = new ArrayList<GroceryMonth>();
    var averages = new ArrayList<Average>();
    for (String currency : groceryCurrencies) {
      current.add(
          new CurrencyAmount(currency, Money.text(amount(monthly, currentMonth, currency))));
      previous.add(
          new CurrencyAmount(currency, Money.text(amount(monthly, previousMonth, currency))));
      for (int months : new int[] {3, 6, 12}) {
        BigDecimal sum = BigDecimal.ZERO;
        for (int offset = 1; offset <= months; offset++) {
          sum = sum.add(amount(monthly, currentMonth.minusMonths(offset), currency));
        }
        // Repeating decimal averages have an explicit policy; totals remain exact.
        averages.add(
            new Average(
                currency,
                months,
                Money.text(sum.divide(BigDecimal.valueOf(months), 8, RoundingMode.HALF_EVEN))));
      }
    }
    for (int offset = 12; offset >= 0; offset--) {
      YearMonth month = currentMonth.minusMonths(offset);
      for (String currency : groceryCurrencies) {
        history.add(
            new GroceryMonth(
                month.toString(), currency, Money.text(amount(monthly, month, currency))));
      }
    }
    return new Groceries(
        current,
        previous,
        merchants,
        history,
        averages,
        "Current month through today",
        currentMonth.atDay(1),
        today,
        "Previous full month",
        previousMonth.atDay(1),
        previousMonth.atEndOfMonth());
  }

  private static BigDecimal amount(
      Map<String, BigDecimal> amounts, YearMonth month, String currency) {
    return amounts.getOrDefault(month + "/" + currency, BigDecimal.ZERO);
  }
}
