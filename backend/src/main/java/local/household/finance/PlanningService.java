package local.household.finance;

import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PlanningService {
  private final JdbcTemplate db;
  private final ZoneId zone;

  public PlanningService(JdbcTemplate db, @Value("${finance.zone}") String zone) {
    this.db = db;
    this.zone = ZoneId.of(zone);
  }

  static LocalDate period(String period, String frequency) {
    if ("MONTHLY".equals(frequency)) return YearMonth.parse(period).atDay(1);
    if ("ANNUAL".equals(frequency) && period.matches("\\d{4}")) return Year.parse(period).atDay(1);
    throw new IllegalArgumentException("Choose a monthly or annual period");
  }

  BigDecimal spent(String category, String currency, LocalDate from, LocalDate to) {
    return db.queryForObject(
        "select coalesce(-sum(amount),0) from ledger_component where status='POSTED' and"
            + " duplicate_of is null and kind in ('EXPENSE','REFUND') and category_id=? and"
            + " currency=? and booked_on between ? and ?",
        BigDecimal.class,
        category,
        currency,
        from,
        to);
  }

  @Transactional
  public void saveBudget(
      String category,
      String currency,
      String frequency,
      String value,
      String amount,
      boolean rollover) {
    db.execute("select pg_advisory_xact_lock(418204)");
    LocalDate start = period(value, frequency);
    BigDecimal n = Money.parse(amount);
    if (n.signum() < 0
        || !Set.of("USD", "EUR").contains(currency)
        || ("ANNUAL".equals(frequency) && rollover))
      throw new IllegalArgumentException("Invalid budget amount or annual rollover");
    db.update(
        "insert into budget(id,category_id,currency,frequency,period_start,amount,rollover)"
            + " values(?,?,?,?,?,?,?) on conflict(category_id,currency,frequency,period_start) do"
            + " update set amount=excluded.amount,rollover=excluded.rollover",
        UUID.randomUUID(),
        category,
        currency,
        frequency,
        start,
        n,
        rollover);
  }

  @Transactional
  public void updateBudget(UUID id, String amount, boolean rollover) {
    db.execute("select pg_advisory_xact_lock(418204)");
    var rows = db.queryForList("select frequency from budget where id=? for update", id);
    if (rows.isEmpty()) throw new IllegalArgumentException("Budget not found.");
    BigDecimal value = Money.parse(amount);
    if (value.signum() < 0 || ("ANNUAL".equals(rows.getFirst().get("frequency")) && rollover))
      throw new IllegalArgumentException("Invalid budget amount or annual rollover.");
    db.update("update budget set amount=?,rollover=? where id=?", value, rollover, id);
  }

  private BigDecimal carry(String category, String currency, LocalDate month) {
    BigDecimal carry = BigDecimal.ZERO;
    LocalDate cursor = month.minusMonths(1);
    for (int i = 0; i < 1200; i++, cursor = cursor.minusMonths(1)) {
      var prior =
          db.queryForList(
              "select amount,rollover from budget where category_id=? and currency=? and"
                  + " frequency='MONTHLY' and period_start=?",
              category,
              currency,
              cursor);
      if (prior.isEmpty() || !Boolean.TRUE.equals(prior.getFirst().get("rollover"))) break;
      carry =
          carry
              .add((BigDecimal) prior.getFirst().get("amount"))
              .subtract(spent(category, currency, cursor, cursor.plusMonths(1).minusDays(1)));
    }
    return carry;
  }

  @Transactional(readOnly = true)
  public Map<String, Object> budgets(String value, String frequency) {
    LocalDate start = period(value, frequency),
        end =
            "MONTHLY".equals(frequency)
                ? start.plusMonths(1).minusDays(1)
                : start.plusYears(1).minusDays(1);
    var rows = new ArrayList<Map<String, Object>>();
    for (var b :
        db.queryForList(
            "select b.*,c.name as category_name from budget b join category c on c.id=b.category_id"
                + " where period_start=? and frequency=? order by c.name,b.currency",
            start,
            frequency)) {
      String category = (String) b.get("category_id"), currency = (String) b.get("currency");
      BigDecimal amount = (BigDecimal) b.get("amount"),
          rollover =
              Boolean.TRUE.equals(b.get("rollover"))
                  ? carry(category, currency, start)
                  : BigDecimal.ZERO,
          actual = spent(category, currency, start, end);
      Map<String, Object> r = new LinkedHashMap<>();
      r.put("id", b.get("id"));
      r.put("category", category);
      r.put("categoryName", b.get("category_name"));
      r.put("currency", currency);
      r.put("planned", Money.text(amount));
      r.put("rollover", Money.text(rollover));
      r.put("available", Money.text(amount.add(rollover)));
      r.put("spent", Money.text(actual));
      r.put("remaining", Money.text(amount.add(rollover).subtract(actual)));
      r.put("rolloverEnabled", b.get("rollover"));
      rows.add(r);
    }
    var unbudgeted =
        db.queryForList(
            "select t.category_id as category,t.currency,(-sum(t.amount))::text as spent from"
                + " ledger_component t where t.status='POSTED' and t.duplicate_of is null and"
                + " t.kind in ('EXPENSE','REFUND') and t.booked_on between ? and ? and not"
                + " exists(select 1 from budget b where b.category_id=t.category_id and"
                + " b.currency=t.currency and b.frequency=? and b.period_start=?) group by"
                + " t.category_id,t.currency having -sum(t.amount)>0 order by t.category_id",
            start,
            end,
            frequency,
            start);
    var history = new ArrayList<Map<String, Object>>();
    for (int i = 5; i >= 0; i--) {
      LocalDate h = "MONTHLY".equals(frequency) ? start.minusMonths(i) : start.minusYears(i),
          he =
              "MONTHLY".equals(frequency)
                  ? h.plusMonths(1).minusDays(1)
                  : h.plusYears(1).minusDays(1);
      Set<String> currencies = new LinkedHashSet<>(List.of("USD"));
      currencies.addAll(
          db.queryForList(
              "select currency from budget where period_start=? and frequency=? union select"
                  + " currency from ledger_component where status='POSTED' and duplicate_of is null"
                  + " and kind in ('EXPENSE','REFUND') and booked_on between ? and ?",
              String.class,
              h,
              frequency,
              h,
              he));
      for (String currency : currencies) {
        BigDecimal
            p =
                db.queryForObject(
                    "select coalesce(sum(amount),0) from budget where period_start=? and"
                        + " frequency=? and currency=?",
                    BigDecimal.class,
                    h,
                    frequency,
                    currency),
            s =
                db.queryForObject(
                    "select coalesce(-sum(amount),0) from ledger_component where status='POSTED'"
                        + " and duplicate_of is null and kind in ('EXPENSE','REFUND') and"
                        + " currency=? and booked_on between ? and ?",
                    BigDecimal.class,
                    currency,
                    h,
                    he);
        history.add(
            Map.of(
                "period",
                h.toString().substring(0, "MONTHLY".equals(frequency) ? 7 : 4),
                "currency",
                currency,
                "planned",
                Money.text(p),
                "spent",
                Money.text(s)));
      }
    }
    return Map.of(
        "period",
        value,
        "frequency",
        frequency,
        "rows",
        rows,
        "unbudgeted",
        unbudgeted,
        "history",
        history);
  }

  @Transactional
  public UUID createGoal(String name, String target, String currency, LocalDate date) {
    BigDecimal n = Money.parse(target);
    if (n.signum() <= 0 || !Set.of("USD", "EUR").contains(currency))
      throw new IllegalArgumentException("Invalid savings target");
    UUID id = UUID.randomUUID();
    db.update(
        "insert into savings_goal(id,name,target,currency,target_date) values(?,?,?,?,?)",
        id,
        name.trim(),
        n,
        currency,
        date);
    return id;
  }

  @Transactional
  public void updateGoal(UUID id, String name, String target, String currency, LocalDate due) {
    db.execute("select pg_advisory_xact_lock(418204)");
    BigDecimal amount = Money.parse(target);
    if (amount.signum() <= 0 || !Set.of("USD", "EUR").contains(currency))
      throw new IllegalArgumentException("Invalid savings target");
    if (db.queryForObject(
            "select count(*) from goal_allocation ga join account a on a.id=ga.account_id where"
                + " ga.goal_id=? and a.currency<>?",
            Integer.class,
            id,
            currency)
        > 0)
      throw new IllegalArgumentException(
          "Release existing allocations before changing a goal’s currency");
    if (db.update(
            "update savings_goal set name=?,target=?,currency=?,target_date=? where id=?",
            name.trim(),
            amount,
            currency,
            due,
            id)
        == 0) throw new IllegalArgumentException("Goal not found");
  }

  @Transactional
  public void allocate(UUID goal, UUID account, String value) {
    db.execute("select pg_advisory_xact_lock(418204)");
    var g = db.queryForList("select currency from savings_goal where id=? for update", goal);
    var a =
        db.queryForList(
            "select currency,type,balance,archived from account where id=? for update", account);
    if (g.isEmpty()
        || a.isEmpty()
        || !g.getFirst().get("currency").equals(a.getFirst().get("currency"))
        || !Set.of("CHECKING", "SAVINGS", "CASH").contains(a.getFirst().get("type"))
        || Boolean.TRUE.equals(a.getFirst().get("archived")))
      throw new IllegalArgumentException("Choose an active cash account in the goal currency");
    BigDecimal amount = Money.parse(value);
    if (amount.signum() <= 0) throw new IllegalArgumentException("Allocation must be positive");
    BigDecimal other =
        db.queryForObject(
            "select coalesce(sum(amount),0) from goal_allocation where account_id=? and goal_id<>?",
            BigDecimal.class,
            account,
            goal);
    if (other.add(amount).compareTo((BigDecimal) a.getFirst().get("balance")) > 0)
      throw new IllegalArgumentException("This account does not have enough unallocated funds");
    db.update(
        "insert into goal_allocation(id,goal_id,account_id,amount) values(?,?,?,?) on"
            + " conflict(goal_id,account_id) do update set amount=excluded.amount",
        UUID.randomUUID(),
        goal,
        account,
        amount);
  }

  public List<Map<String, Object>> goals() {
    var result = new ArrayList<Map<String, Object>>();
    LocalDate now = LocalDate.now(zone);
    for (var g :
        db.queryForList(
            "select id,name,target,currency,target_date from savings_goal order by"
                + " target_date,name")) {
      UUID id = (UUID) g.get("id");
      var allocations =
          db.queryForList(
              "select ga.id,ga.account_id as \"accountId\",a.name as"
                  + " \"accountName\",ga.amount::text as amount,a.archived,(select"
                  + " coalesce(sum(x.amount),0) from goal_allocation x where"
                  + " x.account_id=a.id)>a.balance as shortfall from goal_allocation ga join"
                  + " account a on a.id=ga.account_id where ga.goal_id=? order by a.name",
              id);
      BigDecimal
          allocated =
              db.queryForObject(
                  "select coalesce(sum(amount),0) from goal_allocation where goal_id=?",
                  BigDecimal.class,
                  id),
          target = (BigDecimal) g.get("target"),
          remaining = target.subtract(allocated).max(BigDecimal.ZERO);
      LocalDate due = ((java.sql.Date) g.get("target_date")).toLocalDate();
      long months =
          Math.max(1, ChronoUnit.MONTHS.between(YearMonth.from(now), YearMonth.from(due)) + 1);
      var row = new LinkedHashMap<String, Object>();
      row.put("id", id);
      row.put("name", g.get("name"));
      row.put("target", Money.text(target));
      row.put("currency", g.get("currency"));
      row.put("targetDate", due.toString());
      row.put("allocated", Money.text(allocated));
      row.put(
          "requiredMonthly",
          Money.text(remaining.divide(BigDecimal.valueOf(months), 2, RoundingMode.CEILING)));
      row.put(
          "progressPercent",
          Money.text(
              allocated.multiply(new BigDecimal("100")).divide(target, 2, RoundingMode.HALF_EVEN)));
      row.put(
          "estimatedCompletion",
          remaining.signum() == 0 ? now.toString() : due.isBefore(now) ? null : due.toString());
      row.put("estimateAssumption", "Save the required monthly amount, with no assumed interest.");
      row.put("allocations", allocations);
      row.put(
          "fundingShortfall",
          allocations.stream()
              .anyMatch(
                  a ->
                      Boolean.TRUE.equals(a.get("shortfall"))
                          || Boolean.TRUE.equals(a.get("archived"))));
      result.add(row);
    }
    return result;
  }

  public List<Map<String, Object>> debts() {
    var result = new ArrayList<Map<String, Object>>();
    for (var d :
        db.queryForList(
            "select a.id,a.name,a.balance,a.currency,(d.account_id is not null) as"
                + " configured,coalesce(d.apr,0) as apr,coalesce(d.minimum_payment,0) as"
                + " minimum_payment,coalesce(d.due_day,1) as due_day,d.credit_limit from account a"
                + " left join debt_details d on d.account_id=a.id where not a.archived and a.type"
                + " in ('CREDIT_CARD','PERSONAL_LOAN','AUTO_LOAN','MORTGAGE','OTHER_DEBT') order by"
                + " a.name")) {
      var row = new LinkedHashMap<String, Object>();
      row.put("accountId", d.get("id"));
      row.put("detailsConfigured", d.get("configured"));
      row.put("name", d.get("name"));
      for (String key : List.of("balance", "apr"))
        row.put(key, Money.text((BigDecimal) d.get(key)));
      row.put("currency", d.get("currency"));
      row.put("minimumPayment", Money.text((BigDecimal) d.get("minimum_payment")));
      row.put("dueDay", d.get("due_day"));
      BigDecimal limit = (BigDecimal) d.get("credit_limit");
      row.put("creditLimit", limit == null ? null : Money.text(limit));
      row.put(
          "utilization",
          limit == null
              ? null
              : Money.text(
                  ((BigDecimal) d.get("balance"))
                      .multiply(new BigDecimal("100"))
                      .divide(limit, 2, RoundingMode.HALF_EVEN)));
      row.put(
          "history",
          db.queryForList(
              "select as_of::text as date,amount::text as balance,source from balance_snapshot"
                  + " where account_id=? order by as_of",
              d.get("id")));
      row.put(
          "payments",
          db.queryForList(
              "select booked_on::text as date,amount::text as amount,source,kind from"
                  + " ledger_transaction where account_id=? and status='POSTED' and duplicate_of is"
                  + " null and amount>0 and kind='TRANSFER' order by booked_on",
              d.get("id")));
      result.add(row);
    }
    return result;
  }

  @Transactional
  public void debt(UUID account, String apr, String minimum, int dueDay, String limit) {
    if (db.queryForObject(
            "select count(*) from account where id=? and type in"
                + " ('CREDIT_CARD','PERSONAL_LOAN','AUTO_LOAN','MORTGAGE','OTHER_DEBT')",
            Integer.class,
            account)
        == 0) throw new IllegalArgumentException("Choose a liability account");
    db.update(
        "insert into debt_details(account_id,apr,minimum_payment,due_day,credit_limit)"
            + " values(?,?,?,?,?) on conflict(account_id) do update set"
            + " apr=excluded.apr,minimum_payment=excluded.minimum_payment,due_day=excluded.due_day,credit_limit=excluded.credit_limit",
        account,
        Money.parse(apr),
        Money.parse(minimum),
        dueDay,
        limit == null || limit.isBlank() ? null : Money.parse(limit));
  }
}
