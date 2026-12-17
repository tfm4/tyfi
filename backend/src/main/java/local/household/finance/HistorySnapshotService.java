package local.household.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Immutable USD net-worth observations, independent of the current dashboard card. The first
 * observation per calendar day in finance.zone freezes membership, native balances and FX; later
 * balance, archive or rate changes never regenerate an existing date.
 */
@Service
public class HistorySnapshotService {
  private static final int LEGACY_DATE_LIMIT = 10_000;
  private static final String LEGACY = "LEGACY_CURRENT_MEMBERSHIP_RECONSTRUCTION";
  private static final String CURRENT = "CAPTURED_CURRENT_MEMBERSHIP";
  private final JdbcTemplate db;
  private final ZoneId zone;
  private final JsonMapper json = JsonMapper.builder().build();

  public HistorySnapshotService(
      JdbcTemplate db, @Value("${finance.zone:Europe/Berlin}") String zone) {
    this.db = db;
    this.zone = ZoneId.of(zone);
  }

  /** First read seeds legacy observations and captures today; later reads never rewrite dates. */
  @Transactional
  public List<Map<String, Object>> history() {
    ensureSnapshots();
    return db.query(
        """
        select snapshot_date,assets-liabilities as amount,complete,
               membership->0->>'policy' as policy,created_at
        from net_worth_snapshot order by snapshot_date
        """,
        (rs, row) -> {
          Map<String, Object> result = new LinkedHashMap<>();
          result.put("date", rs.getDate("snapshot_date").toLocalDate().toString());
          result.put("amount", Money.text(rs.getBigDecimal("amount")));
          result.put("complete", rs.getBoolean("complete"));
          result.put("policy", rs.getString("policy"));
          result.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
          return result;
        });
  }

  /** First capture of a local date wins, whether triggered by a read or the nightly schedule. */
  @Scheduled(cron = "${finance.history.cron:0 5 0 * * *}", zone = "${finance.zone:Europe/Berlin}")
  @Transactional
  public void captureToday() {
    ensureSnapshots();
  }

  private void ensureSnapshots() {
    db.execute("select pg_advisory_xact_lock(418204)");
    // An empty household must not freeze today's zero before its first account is added.
    if (Boolean.FALSE.equals(
        db.queryForObject(
            "select exists(select 1 from account where included and not archived)",
            Boolean.class))) {
      return;
    }
    LocalDate today = LocalDate.now(zone);
    if (Boolean.FALSE.equals(
        db.queryForObject("select exists(select 1 from net_worth_snapshot)", Boolean.class))) {
      // Only observed dates, never fabricated daily points. Keep the most recent bounded window.
      var days =
          db.query(
              """
              select distinct (s.as_of at time zone ?)::date as day
              from balance_snapshot s join account a on a.id=s.account_id
              where a.included and not a.archived and (s.as_of at time zone ?)::date < ?
              order by day desc limit ?
              """,
              (rs, row) -> rs.getDate("day").toLocalDate(),
              zone.getId(),
              zone.getId(),
              today,
              LEGACY_DATE_LIMIT);
      for (LocalDate day : days.reversed()) capture(day, true);
    }
    capture(today, false);
  }

  private void capture(LocalDate day, boolean legacy) {
    if (Boolean.TRUE.equals(
        db.queryForObject(
            "select exists(select 1 from net_worth_snapshot where snapshot_date=?)",
            Boolean.class,
            day))) return;

    // Both the account observation and its FX are selected in one database statement.
    String observation =
        legacy
            ? """
            left join lateral (
              select s.amount,s.credit_balance,s.as_of,s.source from balance_snapshot s
              where s.account_id=a.id and s.as_of < ?
              order by s.as_of desc,s.source limit 1
            ) observed on true
            """
            : """
            cross join lateral (
              select a.balance as amount,a.credit_balance,a.balance_as_of as as_of,a.balance_source as source
            ) observed
            """;
    String sql =
        """
        select a.id,a.name,a.type,a.currency,observed.amount,observed.credit_balance,observed.as_of,observed.source,
               fx.rate,fx.rate_date,fx.source as rate_source
        from account a
        """
            + observation
            + """
            left join lateral (
              select r.rate,r.rate_date,r.source from exchange_rate r
              where r.base=a.currency and r.quote='USD' and r.rate_date<=?
              order by r.rate_date desc,r.source limit 1
            ) fx on true
            where a.included and not a.archived order by a.id
            """;
    Object[] args =
        legacy
            ? new Object[] {day.plusDays(1).atStartOfDay(zone).toOffsetDateTime(), day}
            : new Object[] {day};

    var observations = db.queryForList(sql, args);
    if (observations.isEmpty()) return;

    List<Map<String, Object>> membership = new ArrayList<>();
    // Array header makes the policy explicit even when no accounts are included.
    membership.add(
        Map.of(
            "kind",
            "POLICY",
            "policy",
            legacy ? LEGACY : CURRENT,
            "historicalMembershipKnown",
            !legacy,
            "zone",
            zone.getId(),
            "legacyDateLimit",
            LEGACY_DATE_LIMIT));
    List<Map<String, Object>> rates = new ArrayList<>();
    List<Map<String, Object>> missing = new ArrayList<>();
    BigDecimal assets = BigDecimal.ZERO;
    BigDecimal liabilities = BigDecimal.ZERO;
    boolean complete = true;
    for (var row : observations) {
      String id = row.get("id").toString();
      String currency = ((String) row.get("currency")).trim();
      BigDecimal nativeAmount = (BigDecimal) row.get("amount");
      BigDecimal credit = (BigDecimal) row.get("credit_balance");
      Map<String, Object> member = new LinkedHashMap<>();
      member.put("kind", "ACCOUNT");
      member.put("accountId", id);
      member.put("name", row.get("name"));
      member.put("type", row.get("type"));
      member.put("currency", currency);
      member.put("included", true);
      member.put("archived", false);
      member.put("nativeAmount", nativeAmount == null ? null : Money.text(nativeAmount));
      if (credit != null && credit.signum() > 0) member.put("creditBalance", Money.text(credit));
      member.put("source", row.get("source"));
      Object asOf = row.get("as_of");
      member.put(
          "asOf",
          asOf == null
              ? null
              : asOf instanceof java.sql.Timestamp timestamp
                  ? timestamp.toInstant().toString()
                  : asOf.toString());
      member.put("missingBalance", nativeAmount == null);
      membership.add(member);
      if (nativeAmount == null) complete = false;

      BigDecimal rate = currency.equals("USD") ? BigDecimal.ONE : (BigDecimal) row.get("rate");
      if (rate == null) {
        complete = false;
        missing.add(
            Map.of(
                "accountId",
                id,
                "base",
                currency,
                "quote",
                "USD",
                "onOrBefore",
                day.toString(),
                "reason",
                "MISSING_RATE"));
        member.put("excludedFromTotals", true);
        continue;
      }
      if (!currency.equals("USD")) {
        rates.add(
            Map.of(
                "accountId",
                id,
                "base",
                currency,
                "quote",
                "USD",
                "rate",
                Money.text(rate),
                "date",
                row.get("rate_date").toString(),
                "source",
                row.get("rate_source")));
      }
      member.put("excludedFromTotals", nativeAmount == null);
      if (nativeAmount == null) continue;
      BigDecimal contribution =
          Money.contribution((String) row.get("type"), nativeAmount.multiply(rate));
      if (Money.LIABILITIES.contains(row.get("type"))) {
        liabilities = liabilities.subtract(contribution);
        assets = assets.add(credit.multiply(rate));
      } else {
        assets = assets.add(contribution);
      }
    }
    // Numeric(32,12) is the storage boundary; round each total once, explicitly.
    db.update(
        """
        insert into net_worth_snapshot
          (snapshot_date,reporting_currency,assets,liabilities,complete,membership,fx_used)
        values (?,'USD',?,?,?,?::jsonb,?::jsonb)
        on conflict(snapshot_date) do nothing
        """,
        day,
        assets.setScale(12, RoundingMode.HALF_EVEN),
        liabilities.setScale(12, RoundingMode.HALF_EVEN),
        complete,
        encode(membership),
        encode(Map.of("rates", rates, "missing", missing)));
  }

  private String encode(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (RuntimeException exception) {
      throw new IllegalStateException("Snapshot metadata could not be encoded");
    }
  }
}
