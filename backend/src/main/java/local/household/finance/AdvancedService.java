package local.household.finance;

import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class AdvancedService {
  private final JdbcTemplate db;
  private final ZoneId zone;

  public AdvancedService(JdbcTemplate db, @Value("${finance.zone}") String zone) {
    this.db = db;
    this.zone = ZoneId.of(zone);
  }

  private void dates(LocalDate from, LocalDate to, String currency) {
    if (from == null
        || to == null
        || to.isBefore(from)
        || ChronoUnit.DAYS.between(from, to) > 3660
        || (currency == null || !Set.of("USD", "EUR").contains(currency)))
      throw new IllegalArgumentException(
          "Choose a native currency and ordered dates within ten years");
  }

  private void lock() {
    db.execute("select pg_advisory_xact_lock(418204)");
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Map<String, Object> report(LocalDate from, LocalDate to, String currency, UUID account) {
    dates(from, to, currency);
    if (account != null
        && db.queryForList("select id from account where id=? and currency=?", account, currency)
            .isEmpty())
      throw new IllegalArgumentException("Select an account in the report currency");
    String filter =
        " where c.status='POSTED' and c.duplicate_of is null and c.booked_on between ? and ? and"
            + " c.currency=? and (?::uuid is null or c.account_id=?)";
    Object[] args = {from, to, currency, account, account};
    var result = new LinkedHashMap<String, Object>();
    result.put("from", from);
    result.put("to", to);
    result.put("currency", currency);
    result.put("accountId", account);
    var totals =
        db.queryForMap(
            "select coalesce(sum(case when c.kind='INCOME' then c.amount else 0 end),0) as"
                + " income,coalesce(sum(case when c.kind in ('EXPENSE','REFUND') then -c.amount"
                + " else 0 end),0) as spending from ledger_component c"
                + filter,
            args);
    BigDecimal income = (BigDecimal) totals.get("income"),
        spending = (BigDecimal) totals.get("spending");
    totals.put("surplus", income.subtract(spending));
    totals.put(
        "savingsRate",
        income.signum() > 0
            ? income
                .subtract(spending)
                .multiply(new BigDecimal("100"))
                .divide(income, 8, RoundingMode.HALF_EVEN)
            : null);
    result.put("totals", totals);
    result.put(
        "categories",
        db.queryForList(
            "select c.category_id as category,cat.name,-sum(c.amount) as spending from"
                + " ledger_component c join category cat on cat.id=c.category_id"
                + filter
                + " and c.kind in ('EXPENSE','REFUND') group by c.category_id,cat.name order by"
                + " spending desc,c.category_id",
            args));
    result.put(
        "merchants",
        db.queryForList(
            "select c.merchant,-sum(c.amount) as spending from ledger_component c"
                + filter
                + " and c.kind in ('EXPENSE','REFUND') group by c.merchant order by spending"
                + " desc,c.merchant",
            args));
    result.put(
        "monthly",
        db.queryForList(
            "select to_char(c.booked_on,'YYYY-MM') as month,sum(case when c.kind='INCOME' then"
                + " c.amount else 0 end) as income,sum(case when c.kind in ('EXPENSE','REFUND')"
                + " then -c.amount else 0 end) as spending from ledger_component c"
                + filter
                + " group by month order by month",
            args));
    var history =
        db.queryForList(
            "select a.id as account_id,a.name,a.type,a.currency,b.amount,b.credit_balance,b.as_of,b.source from"
                + " balance_snapshot b join account a on a.id=b.account_id where b.as_of>=? and"
                + " b.as_of<? and a.currency=? and (?::uuid is null or a.id=?) order by"
                + " b.as_of,a.id limit 50001",
            from.atStartOfDay(zone).toOffsetDateTime(),
            to.plusDays(1).atStartOfDay(zone).toOffsetDateTime(),
            currency,
            account,
            account);
    result.put("historyTruncated", history.size() > 50000);
    result.put("balanceHistory", history.size() > 50000 ? history.subList(0, 50000) : history);
    result.put(
        "netWorthHistory",
        account == null
            ? db.queryForList(
                "select snapshot_date,assets,liabilities,assets-liabilities as"
                    + " net_worth,complete,reporting_currency from net_worth_snapshot where"
                    + " snapshot_date between ? and ? order by snapshot_date",
                from,
                to)
            : List.of());
    result.put(
        "currentGoals",
        db.queryForList(
            "select g.id,g.name,g.target,coalesce(sum(a.amount),0) as allocated,g.target_date from"
                + " savings_goal g left join goal_allocation a on a.goal_id=g.id where g.currency=?"
                + " and (?::uuid is null or a.account_id=?) group by g.id order by g.name",
            currency,
            account,
            account));
    result.put(
        "currentSubscriptions",
        db.queryForList(
            "select merchant,amount,frequency,next_date,status from recurring_item where"
                + " is_subscription and currency=? and (?::uuid is null or account_id=?) order by"
                + " merchant",
            currency,
            account,
            account));
    result.put("currentSectionsAsOf", LocalDate.now(zone));
    result.put(
        "policy",
        "Posted effective ledger only; transfers excluded. Balance observations are not investment"
            + " returns. Household net worth is frozen USD reporting; other sections are native"
            + " currency. Goals and subscriptions show current state, not reconstructed history.");
    return result;
  }

  public List<Map<String, Object>> savedReports() {
    return db.queryForList("select * from saved_report order by created_at desc,id");
  }

  @Transactional
  public UUID saveReport(String name, LocalDate from, LocalDate to, String currency, UUID account) {
    lock();
    dates(from, to, currency);
    if (name == null || name.isBlank() || name.length() > 160)
      throw new IllegalArgumentException("Report name required");
    UUID id = UUID.randomUUID();
    db.update(
        "insert into saved_report(id,name,from_date,to_date,currency,account_id)"
            + " values(?,?,?,?,?,?)",
        id,
        name.trim(),
        from,
        to,
        currency,
        account);
    return id;
  }

  public void deleteReport(UUID id) {
    db.update("delete from saved_report where id=?", id);
  }

  public List<Map<String, Object>> plans() {
    return db.queryForList(
        "select p.*,a.name as account,a.currency,a.archived from forecast_plan p join account a on"
            + " a.id=p.account_id order by p.name,p.id");
  }

  @Transactional
  public void plan(
      UUID id,
      UUID account,
      String name,
      String amount,
      ForecastMath.Cadence cadence,
      LocalDate next,
      boolean enabled) {
    lock();
    if (account == null
        || name == null
        || name.isBlank()
        || name.length() > 160
        || cadence == null
        || next == null
        || amount == null
        || Money.parse(amount).signum() == 0)
      throw new IllegalArgumentException(
          "Enter a named cash-flow plan, date and nonzero signed amount");
    if (db.queryForList(
            "select id from account where id=? and not archived and type in"
                + " ('CHECKING','SAVINGS','CASH')",
            account)
        .isEmpty()) throw new IllegalArgumentException("Choose an active cash account");
    db.update(
        "insert into forecast_plan(id,account_id,name,amount,cadence,next_date,enabled)"
            + " values(?,?,?,?,?,?,?) on conflict(id) do update set"
            + " account_id=excluded.account_id,name=excluded.name,amount=excluded.amount,cadence=excluded.cadence,next_date=excluded.next_date,enabled=excluded.enabled,updated_at=now()",
        id,
        account,
        name.trim(),
        Money.parse(amount),
        cadence.name(),
        next,
        enabled);
  }

  public void deletePlan(UUID id) {
    db.update("delete from forecast_plan where id=?", id);
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Map<String, Object> forecast(String currency, int days, List<UUID> selected) {
    if ((currency == null || !Set.of("USD", "EUR").contains(currency))
        || days < 1
        || days > 365
        || selected != null && selected.size() > 200)
      throw new IllegalArgumentException("Choose USD/EUR and a 1–365 day horizon");
    LocalDate today = LocalDate.now(zone), end = today.plusDays(days);
    var accounts =
        db.queryForList(
            "select id,name,balance,balance_as_of,currency from account where not archived and type"
                + " in ('CHECKING','SAVINGS','CASH') and currency=? order by name,id",
            currency);
    if (selected != null) {
      var allowed = accounts.stream().map(a -> (UUID) a.get("id")).toList();
      if (!allowed.containsAll(selected))
        throw new IllegalArgumentException(
            "Selected accounts must be active cash accounts in the chosen currency");
      accounts = accounts.stream().filter(a -> selected.contains(a.get("id"))).toList();
    }
    var ids = new HashSet<UUID>();
    BigDecimal opening = BigDecimal.ZERO, reserved = BigDecimal.ZERO;
    for (var a : accounts) {
      ids.add((UUID) a.get("id"));
      opening = opening.add((BigDecimal) a.get("balance"));
      reserved =
          reserved.add(
              db.queryForObject(
                  "select coalesce(sum(amount),0) from goal_allocation where account_id=?",
                  BigDecimal.class,
                  a.get("id")));
    }
    var events = new ArrayList<ForecastMath.Event>();
    int skipped = 0, overdue = 0, manual = 0;
    for (var r : db.queryForList("select * from recurring_item where status='ACTIVE'")) {
      if (!currency.equals(r.get("currency")) || !ids.contains(r.get("account_id"))) {
        skipped++;
        continue;
      }
      LocalDate anchor = ((java.sql.Date) r.get("next_date")).toLocalDate();
      if (anchor.isBefore(today)) overdue++;
      for (LocalDate d :
          ForecastMath.Cadence.valueOf(r.get("frequency").toString())
              .dates(anchor, today.plusDays(1), end))
        events.add(
            new ForecastMath.Event(
                d,
                r.get("merchant").toString(),
                (UUID) r.get("account_id"),
                "CONFIRMED_BILL",
                ((BigDecimal) r.get("amount")).negate()));
    }
    for (var p : plans()) {
      if (!Boolean.TRUE.equals(p.get("enabled")) || !ids.contains(p.get("account_id"))) continue;
      manual++;
      LocalDate anchor = ((java.sql.Date) p.get("next_date")).toLocalDate();
      if (anchor.isBefore(today)) overdue++;
      for (var d :
          ForecastMath.Cadence.valueOf(p.get("cadence").toString())
              .dates(anchor, today.plusDays(1), end))
        events.add(
            new ForecastMath.Event(
                d,
                p.get("name").toString(),
                (UUID) p.get("account_id"),
                "MANUAL_PLAN",
                (BigDecimal) p.get("amount")));
    }
    events.sort(
        Comparator.comparing(ForecastMath.Event::date)
            .thenComparing(ForecastMath.Event::name)
            .thenComparing(e -> e.accountId().toString()));
    var result = new LinkedHashMap<String, Object>();
    result.put("asOf", today);
    result.put("currency", currency);
    result.put("accounts", accounts);
    result.put("openingBalance", opening);
    result.put("allocatedToGoals", reserved);
    result.put("excludedConfirmedBills", skipped);
    result.put("overdueSchedules", overdue);
    result.put("manualPlans", manual);
    result.put("events", events);
    result.put("projection", ForecastMath.project(today, days, opening, events));
    result.put(
        "policy",
        "Estimate from observed cash balances, including goal allocations. Future window starts"
            + " tomorrow. Only confirmed bills assigned to selected cash accounts and enabled"
            + " manual plans are included. Variable spending, same-day and overdue payments are not"
            + " inferred. Do not duplicate Bills as manual outflows. No actual balances or"
            + " transactions are changed.");
    return result;
  }

  private record Purchase(
      UUID id,
      UUID account,
      LocalDate date,
      String merchant,
      String currency,
      BigDecimal amount,
      String accountName) {}

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Map<String, Object> anomalies(String currency, boolean includeReviewed) {
    if ((currency == null || !Set.of("USD", "EUR").contains(currency)))
      throw new IllegalArgumentException("Choose USD or EUR");
    LocalDate today = LocalDate.now(zone);
    var purchases =
        db.query(
            "select c.transaction_id,c.account_id,c.booked_on,c.merchant,c.currency,-sum(c.amount)"
                + " as spending,a.name from ledger_component c join account a on a.id=c.account_id"
                + " where c.currency=? and c.status='POSTED' and c.duplicate_of is null and"
                + " c.kind='EXPENSE' and c.amount<0 and c.booked_on between ? and ? group by"
                + " c.transaction_id,c.account_id,c.booked_on,c.merchant,c.currency,a.name order by"
                + " c.booked_on,c.transaction_id limit 50001",
            (rs, n) ->
                new Purchase(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, UUID.class),
                    rs.getObject(3, LocalDate.class),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getBigDecimal(6),
                    rs.getString(7)),
            currency,
            today.minusDays(270),
            today);
    boolean truncated = purchases.size() > 50000;
    if (truncated) purchases = purchases.subList(0, 50000);
    Map<String, List<Purchase>> history = new HashMap<>();
    var alerts = new ArrayList<Map<String, Object>>();
    var reviewed =
        new HashSet<>(db.queryForList("select signature from anomaly_review", String.class));
    for (var p : purchases) {
      String key = p.account() + "/" + p.merchant() + "/" + p.currency();
      var prior = history.computeIfAbsent(key, k -> new ArrayList<>());
      prior.removeIf(x -> x.date().isBefore(p.date().minusDays(180)));
      var baseline =
          prior.stream().filter(x -> x.date().isBefore(p.date())).map(Purchase::amount).toList();
      if (!p.date().isBefore(today.minusDays(90)) && ForecastMath.unusual(p.amount(), baseline)) {
        BigDecimal median = ForecastMath.median(baseline);
        String signature =
            hash(
                p.id()
                    + "|"
                    + p.date()
                    + "|"
                    + p.amount().toPlainString()
                    + "|"
                    + p.merchant()
                    + "|"
                    + Money.text(median)
                    + "|"
                    + baseline.size());
        boolean done = reviewed.contains(signature);
        if (includeReviewed || !done) {
          var alert = new LinkedHashMap<String, Object>();
          alert.put("id", p.id());
          alert.put("signature", signature);
          alert.put("date", p.date());
          alert.put("merchant", p.merchant());
          alert.put("account", p.accountName());
          alert.put("amount", p.amount());
          alert.put("median", median);
          alert.put("sampleCount", baseline.size());
          alert.put("reviewed", done);
          alert.put(
              "explanation",
              "At least 3× the median of preceding purchases at this merchant on this account"
                  + " within 180 days, and at least 25 "
                  + currency
                  + " above it. Review suggestion only, not fraud detection.");
          alerts.add(alert);
        }
      }
      prior.add(p);
    }
    Collections.reverse(alerts);
    return Map.of(
        "currency",
        currency,
        "alerts",
        alerts,
        "truncated",
        truncated,
        "policy",
        "Posted expense components only; no transfer, pending, removed or confirmed duplicate"
            + " records. Needs at least three earlier observations; no financial records are"
            + " modified.");
  }

  static String hash(String s) {
    try {
      return HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Transactional
  public void review(UUID id, String signature, boolean reviewed) {
    if (signature == null || !signature.matches("[a-f0-9]{64}"))
      throw new IllegalArgumentException("Invalid review signature");
    lock();
    if (reviewed)
      db.update(
          "insert into anomaly_review(transaction_id,signature) values(?,?) on conflict do nothing",
          id,
          signature);
    else
      db.update("delete from anomaly_review where transaction_id=? and signature=?", id, signature);
  }

  public List<Map<String, Object>> saved() {
    return db.queryForList("select * from saved_report order by name,id");
  }

  @Transactional
  public void review(UUID id, String signature) {
    lock();
    if (signature == null || !signature.matches("[a-f0-9]{64}"))
      throw new IllegalArgumentException("Invalid review signature");
    if (db.queryForList("select id from ledger_transaction where id=?", id).isEmpty())
      throw new IllegalArgumentException("Transaction not found");
    db.update(
        "insert into anomaly_review(transaction_id,signature) values(?,?) on conflict do nothing",
        id,
        signature);
  }
}
