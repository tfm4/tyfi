package local.household.finance;

import static local.household.finance.RecurringDetector.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RecurringService {
  private final JdbcTemplate db;
  private final RecurringDetector detector;

  public RecurringService(JdbcTemplate db, RecurringDetector detector) {
    this.db = db;
    this.detector = detector;
  }

  public record Price(UUID transactionId, LocalDate date, String amount) {}

  public record Item(
      UUID id,
      String merchant,
      UUID accountId,
      String amount,
      String currency,
      Frequency frequency,
      LocalDate nextDate,
      String status,
      boolean isSubscription,
      String monthlyCost,
      String annualCost,
      List<Price> priceHistory,
      LocalDate lastObservedOn,
      String activity,
      int recencyDays) {}

  public record Event(
      UUID id,
      String merchant,
      LocalDate date,
      String amount,
      String currency,
      boolean isSubscription) {}

  private record Stored(
      UUID id,
      String merchant,
      String key,
      UUID accountId,
      BigDecimal amount,
      String currency,
      Frequency frequency,
      LocalDate nextDate,
      String status,
      boolean subscription) {}

  private List<Stored> stored() {
    return db.query(
        "select * from recurring_item order by merchant,id",
        (rs, n) ->
            new Stored(
                rs.getObject("id", UUID.class),
                rs.getString("merchant"),
                rs.getString("merchant_key"),
                rs.getObject("account_id", UUID.class),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                Frequency.valueOf(rs.getString("frequency")),
                rs.getObject("next_date", LocalDate.class),
                rs.getString("status"),
                rs.getBoolean("is_subscription")));
  }

  @Transactional(readOnly = true)
  public List<Item> list() {
    return stored().stream()
        .map(
            r -> {
              List<Price> history =
                  db.query(
                      "select transaction_id,booked_on,amount from recurring_price_history where"
                          + " recurring_id=? order by booked_on,transaction_id",
                      (rs, n) ->
                          new Price(
                              rs.getObject(1, UUID.class),
                              rs.getObject(2, LocalDate.class),
                              Money.text(rs.getBigDecimal(3))),
                      r.id());
              // Retain observation history, but removed/transfer/reclassified payments are not
              // current evidence.
              LocalDate last =
                  db.queryForObject(
                      "select max(c.booked_on) from recurring_price_history h join ledger_component"
                          + " c on c.transaction_id=h.transaction_id where h.recurring_id=? and"
                          + " c.status='POSTED' and c.kind='EXPENSE' and c.amount<0 and"
                          + " c.duplicate_of is null",
                      LocalDate.class,
                      r.id());
              LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
              String activity =
                  last == null
                      ? "NO_OBSERVATIONS"
                      : last.isAfter(today)
                          ? "FUTURE_OBSERVATION"
                          : r.frequency().recent(last, today) ? "RECENT" : "STALE";
              return new Item(
                  r.id(),
                  r.merchant(),
                  r.accountId(),
                  Money.text(r.amount()),
                  r.currency(),
                  r.frequency(),
                  r.nextDate(),
                  r.status(),
                  r.subscription(),
                  Money.text(r.frequency().monthlyCost(r.amount())),
                  Money.text(r.frequency().annualCost(r.amount())),
                  history,
                  last,
                  activity,
                  r.frequency().recencyDays());
            })
        .toList();
  }

  private void lock() {
    // Share the household deletion fence; concurrent detect/create/update cannot race deletion.
    db.execute("select pg_advisory_xact_lock(418204)");
  }

  @Transactional
  public UUID create(RecurringController.Create r) {
    lock();
    UUID id = UUID.randomUUID();
    BigDecimal amount = validate(r.accountId(), r.amount(), r.currency(), r.merchant());
    db.update(
        """
        insert into recurring_item(id,merchant,merchant_key,account_id,amount,currency,frequency,next_date,status,is_subscription)
        values(?,?,?,?,?,?,?,?,'ACTIVE',?)
        """,
        id,
        r.merchant().strip(),
        merchantKey(r.merchant()),
        r.accountId(),
        amount,
        r.currency(),
        r.frequency().name(),
        r.nextDate(),
        r.isSubscription());
    return id;
  }

  @Transactional
  public void update(UUID id, RecurringController.Update r) {
    lock();
    BigDecimal amount = validate(r.accountId(), r.amount(), r.currency(), r.merchant());
    if (db.update(
            """
            update recurring_item set merchant=?,merchant_key=?,account_id=?,amount=?,currency=?,frequency=?,
            next_date=?,status=?,is_subscription=?,updated_at=now() where id=?
            """,
            r.merchant().strip(),
            merchantKey(r.merchant()),
            r.accountId(),
            amount,
            r.currency(),
            r.frequency().name(),
            r.nextDate(),
            r.status(),
            r.isSubscription(),
            id)
        == 0) throw new IllegalArgumentException("Recurring item not found");
  }

  @Transactional
  public void review(UUID id, String action) {
    lock();
    String from = action.equals("DISMISS") ? "UNCERTAIN" : "ACTIVE";
    String to = action.equals("DISMISS") ? "DISMISSED" : "CANCELED";
    if (!Set.of("DISMISS", "END").contains(action)
        || db.update(
                "update recurring_item set status=?,updated_at=now() where id=? and status=?",
                to,
                id,
                from)
            != 1)
      throw new IllegalArgumentException(
          "This recurring charge has changed. Refresh before reviewing it.");
  }

  private BigDecimal validate(UUID accountId, String text, String currency, String merchant) {
    BigDecimal amount = Money.parse(text);
    if (amount.signum() <= 0 || merchant.isBlank())
      throw new IllegalArgumentException("Positive amount required");
    if (accountId != null
        && db.queryForList("select id from account where id=? and currency=?", accountId, currency)
            .isEmpty()) throw new IllegalArgumentException("Account and currency must match");
    return amount;
  }

  @org.springframework.scheduling.annotation.Scheduled(
      fixedDelayString = "${finance.recurring.interval-ms:3600000}",
      initialDelayString = "${finance.recurring.initial-delay-ms:60000}")
  @Transactional
  public int detect() {
    lock();
    List<Payment> payments =
        db.query(
            """
            select transaction_id,account_id,merchant,sum(amount) as amount,currency,booked_on from ledger_component
            where status='POSTED' and kind='EXPENSE' and amount<0 and duplicate_of is null
            group by transaction_id,account_id,merchant,currency,booked_on
            order by booked_on,transaction_id
            """,
            (rs, n) ->
                new Payment(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, UUID.class),
                    rs.getString(3),
                    rs.getBigDecimal(4),
                    rs.getString(5),
                    rs.getObject(6, LocalDate.class)));
    int added = 0;
    LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
    for (Candidate c : detector.detect(payments)) {
      if (!c.frequency().recent(c.payments().getLast().date(), today)) continue;
      added +=
          db.update(
              """
              insert into recurring_item(id,merchant,merchant_key,account_id,amount,currency,frequency,next_date,status,is_subscription)
              values(?,?,?,?,?,?,?,?,'UNCERTAIN',false)
              on conflict(merchant_key,account_id,currency) do nothing
              """,
              UUID.randomUUID(),
              c.merchant(),
              c.merchantKey(),
              c.accountId(),
              c.amount(),
              c.currency(),
              c.frequency().name(),
              c.nextDate());
    }
    // Confirmation and cancellation are user-owned; observations never change status or schedule.
    for (Stored r : stored()) {
      if (r.accountId() == null) continue;
      for (Payment p : payments) {
        if (r.accountId().equals(p.accountId())
            && r.currency().equals(p.currency())
            && p.merchant() != null
            && r.key().equals(merchantKey(p.merchant()))) {
          db.update(
              """
              insert into recurring_price_history(recurring_id,transaction_id,booked_on,amount)
              values(?,?,?,?) on conflict(recurring_id,transaction_id)
              do update set booked_on=excluded.booked_on,amount=excluded.amount
              """,
              r.id(),
              p.id(),
              p.date(),
              p.amount().abs());
        }
      }
    }
    return added;
  }

  @Transactional(readOnly = true)
  public List<Event> calendar(LocalDate from, LocalDate to) {
    if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 365)
      throw new IllegalArgumentException("Calendar range must be at most 366 inclusive days");
    List<Event> result = new ArrayList<>();
    for (Stored r : stored()) {
      if (!r.status().equals("ACTIVE")) continue;
      LocalDate date = r.frequency().onOrAfter(r.nextDate(), from);
      // Always calculate from the original anchor to preserve month-end and leap-day intent.
      long index =
          switch (r.frequency()) {
            case WEEKLY -> ChronoUnit.DAYS.between(r.nextDate(), date) / 7;
            case MONTHLY ->
                ChronoUnit.MONTHS.between(r.nextDate().withDayOfMonth(1), date.withDayOfMonth(1));
            case QUARTERLY ->
                ChronoUnit.MONTHS.between(r.nextDate().withDayOfMonth(1), date.withDayOfMonth(1))
                    / 3;
            case ANNUAL -> (long) date.getYear() - r.nextDate().getYear();
          };
      while (!date.isAfter(to)) {
        result.add(
            new Event(
                r.id(),
                r.merchant(),
                date,
                Money.text(r.amount()),
                r.currency(),
                r.subscription()));
        date = r.frequency().occurrence(r.nextDate(), ++index);
      }
    }
    result.sort(
        Comparator.comparing(Event::date).thenComparing(Event::merchant).thenComparing(Event::id));
    return List.copyOf(result);
  }
}
