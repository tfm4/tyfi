package local.household.finance;

import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class InvestmentService {
  private final JdbcTemplate db;
  private final JsonMapper json;
  private final ZoneId zone;

  public InvestmentService(
      JdbcTemplate db, JsonMapper json, @Value("${finance.zone}") String zone) {
    this.db = db;
    this.json = json;
    this.zone = ZoneId.of(zone);
  }

  public record Holding(
      String symbol,
      String name,
      String assetClass,
      String quantity,
      String marketValue,
      String costBasis) {}

  public record Activity(
      String externalId, LocalDate date, String kind, String amount, String description) {}

  private Map<String, Object> account(UUID id) {
    var a = db.queryForList("select * from account where id=?", id);
    if (a.isEmpty() || !Set.of("TSP", "BROKERAGE", "RETIREMENT").contains(a.getFirst().get("type")))
      throw new IllegalArgumentException("Choose a TSP, brokerage or retirement account");
    return a.getFirst();
  }

  private void lock() {
    db.execute("select pg_advisory_xact_lock(418204)");
  }

  private void writable(UUID id) {
    if (Boolean.TRUE.equals(account(id).get("archived")))
      throw new IllegalArgumentException("Unarchive account before editing investment records");
  }

  @Transactional
  public UUID holdings(
      UUID accountId, LocalDate asOf, List<Holding> rows, String source, boolean replace) {
    lock();
    writable(accountId);
    if (asOf == null
        || asOf.isAfter(LocalDate.now(zone))
        || rows == null
        || rows.isEmpty()
        || rows.size() > 1000
        || !Set.of("MANUAL", "CSV").contains(source))
      throw new IllegalArgumentException("Supply up to 1000 dated holdings");
    var symbols = new HashSet<String>();
    for (var h : rows) {
      if (h == null
          || h.assetClass() == null
          || h.symbol() == null
          || !h.symbol().matches("[A-Za-z0-9.^/_ -]{1,60}")
          || !symbols.add(h.symbol().toUpperCase(Locale.ROOT))
          || h.name() == null
          || h.name().isBlank()
          || h.name().length() > 160
          || !Set.of("STOCK", "BOND", "CASH", "REAL_ESTATE", "MIXED", "OTHER")
              .contains(h.assetClass()))
        throw new IllegalArgumentException("Invalid or repeated holding");
      InvestmentMath.nonnegative(h.quantity());
      InvestmentMath.nonnegative(h.marketValue());
      if (h.costBasis() != null && !h.costBasis().isBlank())
        InvestmentMath.nonnegative(h.costBasis());
    }
    var existing =
        db.queryForList(
            "select id from holding_set where account_id=? and as_of=?", accountId, asOf);
    String payload = json.writeValueAsString(rows);
    UUID id;
    if (existing.isEmpty()) {
      id = UUID.randomUUID();
      db.update(
          "insert into holding_set(id,account_id,as_of,source) values(?,?,?,?)",
          id,
          accountId,
          asOf,
          source);
    } else {
      id = (UUID) existing.getFirst().get("id");
      String last =
          db.queryForObject(
              "select raw_payload::text from holding_revision where set_id=? order by recorded_at"
                  + " desc,id desc limit 1",
              String.class,
              id);
      if (json.readTree(last).equals(json.readTree(payload))) return id;
      if (!replace)
        throw new IllegalArgumentException(
            "This date already has holdings; explicitly replace to preserve a correction revision");
      db.update("delete from investment_holding where set_id=?", id);
      db.update("update holding_set set source=? where id=?", source, id);
    }
    for (var h : rows)
      db.update(
          "insert into"
              + " investment_holding(id,set_id,symbol,name,asset_class,quantity,market_value,cost_basis)"
              + " values(?,?,?,?,?,?,?,?)",
          UUID.randomUUID(),
          id,
          h.symbol().toUpperCase(Locale.ROOT),
          h.name(),
          h.assetClass(),
          Money.parse(h.quantity()),
          Money.parse(h.marketValue()),
          h.costBasis() == null || h.costBasis().isBlank() ? null : Money.parse(h.costBasis()));
    db.update(
        "insert into holding_revision(id,set_id,raw_payload) values(?,?,?::jsonb)",
        UUID.randomUUID(),
        id,
        payload);
    return id;
  }

  @Transactional
  public int activities(UUID accountId, List<Activity> rows, String source) {
    lock();
    writable(accountId);
    if (rows == null
        || rows.isEmpty()
        || rows.size() > 10000
        || !Set.of("MANUAL", "CSV").contains(source))
      throw new IllegalArgumentException("Supply 1–10000 investment activities");
    int added = 0;
    for (var r : rows) {
      validate(r);
      var existing =
          db.queryForList(
              "select id,booked_on,kind,amount,description,removed from investment_activity where"
                  + " account_id=? and external_id=?",
              accountId,
              r.externalId());
      if (!existing.isEmpty()) {
        var old = existing.getFirst();
        if (!Boolean.TRUE.equals(old.get("removed"))
            && old.get("booked_on").toString().equals(r.date().toString())
            && old.get("kind").equals(r.kind())
            && ((BigDecimal) old.get("amount")).compareTo(Money.parse(r.amount())) == 0
            && old.get("description").equals(r.description())) continue;
        throw new IllegalArgumentException(
            "Existing activity identifier differs; correct it explicitly instead of duplicating");
      }
      UUID id = UUID.randomUUID();
      db.update(
          "insert into"
              + " investment_activity(id,account_id,external_id,booked_on,kind,amount,description,source)"
              + " values(?,?,?,?,?,?,?,?)",
          id,
          accountId,
          r.externalId(),
          r.date(),
          r.kind(),
          Money.parse(r.amount()),
          r.description(),
          source);
      revision(id, r);
      added++;
    }
    return added;
  }

  private void validate(Activity r) {
    if (r == null
        || r.externalId() == null
        || r.externalId().isBlank()
        || r.externalId().length() > 200
        || r.date() == null
        || r.date().isAfter(LocalDate.now(zone))
        || r.amount() == null
        || r.kind() == null
        || !Set.of("CONTRIBUTION", "WITHDRAWAL", "DIVIDEND", "INTEREST", "FEE", "BUY", "SELL")
            .contains(r.kind())
        || r.description() == null
        || r.description().isBlank()
        || r.description().length() > 500
        || Money.parse(r.amount()).signum() <= 0)
      throw new IllegalArgumentException(
          "Invalid investment activity; use positive native amounts and past/present dates");
  }

  private void revision(UUID id, Object value) {
    db.update(
        "insert into investment_activity_revision(id,activity_id,raw_payload) values(?,?,?::jsonb)",
        UUID.randomUUID(),
        id,
        json.writeValueAsString(value));
  }

  @Transactional
  public void removeActivity(UUID id) {
    lock();
    var rows = db.queryForList("select * from investment_activity where id=?", id);
    if (rows.isEmpty()) throw new IllegalArgumentException("Activity not found");
    revision(id, rows.getFirst());
    db.update("update investment_activity set removed=true where id=?", id);
  }

  @Transactional
  public void correctActivity(UUID id, Activity r) {
    lock();
    validate(r);
    var rows = db.queryForList("select * from investment_activity where id=? for update", id);
    if (rows.isEmpty()) throw new IllegalArgumentException("Activity not found");
    var old = rows.getFirst();
    writable((UUID) old.get("account_id"));
    if (!old.get("external_id").equals(r.externalId()))
      throw new IllegalArgumentException("Keep the stable identifier when correcting");
    revision(id, old);
    db.update(
        "update investment_activity set booked_on=?,kind=?,amount=?,description=?,removed=false"
            + " where id=?",
        r.date(),
        r.kind(),
        Money.parse(r.amount()),
        r.description(),
        id);
    revision(id, r);
  }

  @Transactional(
      readOnly = true,
      isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public Map<String, Object> overview(UUID id) {
    var a = account(id);
    var sets =
        db.queryForList(
            "select id,as_of,source from holding_set where account_id=? order by as_of desc", id);
    List<Map<String, Object>> holdings =
        sets.isEmpty()
            ? List.of()
            : db.queryForList(
                "select symbol,name,asset_class,quantity,market_value,cost_basis from"
                    + " investment_holding where set_id=? order by symbol",
                sets.getFirst().get("id"));
    BigDecimal total =
        holdings.stream()
            .map(h -> (BigDecimal) h.get("market_value"))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    var allocation = new TreeMap<String, BigDecimal>();
    for (var h : holdings)
      allocation.merge(
          h.get("asset_class").toString(), (BigDecimal) h.get("market_value"), BigDecimal::add);
    var result = new LinkedHashMap<String, Object>();
    result.put("account", a.get("name"));
    result.put("currency", a.get("currency"));
    result.put("balance", a.get("balance"));
    result.put("balanceAsOf", ((java.sql.Timestamp) a.get("balance_as_of")).toInstant().toString());
    result.put("holdingSets", sets);
    result.put("holdings", holdings);
    result.put("holdingsValue", total);
    result.put("allocation", allocation);
    result.put("holdingsDifference", total.subtract((BigDecimal) a.get("balance")));
    result.put(
        "activities",
        db.queryForList(
            "select id,external_id,booked_on,kind,amount,description from investment_activity where"
                + " account_id=? and not removed order by booked_on desc,id limit 500",
            id));
    result.put(
        "activityCount",
        db.queryForObject(
            "select count(*) from investment_activity where account_id=? and not removed",
            Long.class,
            id));
    result.put(
        "history",
        db.queryForList(
            "select as_of,amount,source from balance_snapshot where account_id=? order by as_of",
            id));
    result.put(
        "contributionPlan",
        db.queryForList(
            "select monthly_amount,description from investment_contribution_plan where"
                + " account_id=?",
            id));
    return result;
  }

  @Transactional
  public void plan(UUID id, String monthly, String description) {
    lock();
    writable(id);
    if (description == null || description.length() > 200)
      throw new IllegalArgumentException("Description too long");
    db.update(
        "insert into investment_contribution_plan(account_id,monthly_amount,description)"
            + " values(?,?,?) on conflict(account_id) do update set"
            + " monthly_amount=excluded.monthly_amount,description=excluded.description,updated_at=now()",
        id,
        InvestmentMath.nonnegative(monthly),
        description);
  }

  @Transactional(
      readOnly = true,
      isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public Map<String, Object> performance(
      UUID id, LocalDate start, LocalDate end, boolean flowsComplete) {
    account(id);
    if (start == null || end == null || !end.isAfter(start) || end.isAfter(LocalDate.now(zone)))
      throw new IllegalArgumentException("Choose ordered historical dates");
    var out = new LinkedHashMap<String, Object>();
    out.put("currency", account(id).get("currency"));
    out.put("flowsComplete", flowsComplete);
    if (!flowsComplete) {
      out.put(
          "unavailable",
          "Confirm that external contributions and withdrawals are complete for this period before"
              + " calculating performance.");
      return out;
    }
    BigDecimal opening = observation(id, start), closing = observation(id, end);
    if (opening == null || closing == null) {
      out.put(
          "unavailable",
          "Both boundary dates need saved balance observations; import or record those balances"
              + " first.");
      return out;
    }
    var flows =
        db.query(
            "select booked_on,case when kind='CONTRIBUTION' then amount else -amount end as flow"
                + " from investment_activity where account_id=? and not removed and kind in"
                + " ('CONTRIBUTION','WITHDRAWAL') and booked_on>? and booked_on<=? order by"
                + " booked_on",
            (rs, n) -> new InvestmentMath.Flow(rs.getDate(1).toLocalDate(), rs.getBigDecimal(2)),
            id,
            start,
            end);
    out.put("openingBalance", opening);
    out.put("closingBalance", closing);
    out.put("start", start);
    out.put("end", end);
    out.put("result", InvestmentMath.performance(start, end, opening, closing, flows));
    return out;
  }

  private BigDecimal observation(UUID id, LocalDate date) {
    var rows =
        db.queryForList(
            "select amount from balance_snapshot where account_id=? and as_of>=? and as_of<? order"
                + " by as_of desc,case source when 'API' then 0 when 'MANUAL' then 1 when 'CSV'"
                + " then 2 else 3 end,id limit 1",
            id,
            date.atStartOfDay(zone).toInstant().atOffset(ZoneOffset.UTC),
            date.plusDays(1).atStartOfDay(zone).toInstant().atOffset(ZoneOffset.UTC));
    return rows.isEmpty() ? null : (BigDecimal) rows.getFirst().get("amount");
  }
}
