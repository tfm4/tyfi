package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL contracts; no outer test transaction masks committed snapshot behavior. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HistorySnapshotIT {
  private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:17-alpine")
          .withDatabaseName("finance")
          .withUsername("postgres")
          .withPassword("test-only-password")
          .withInitScript("init-test.sql");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.password", () -> "test-app-password");
    r.add("spring.flyway.password", postgres::getPassword);
    r.add("finance.password", () -> "test-household-password-long");
    r.add("finance.encryption-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
    r.add("finance.zone", ZONE::getId);
    // Explicit calls exercise the same scheduled entry point without a midnight race.
    r.add("finance.history.cron", () -> "-");
    r.add("finance.fx.cron", () -> "-");
  }

  @Autowired JdbcTemplate db;
  @Autowired HistorySnapshotService snapshots;
  @Autowired ReportingService reporting;
  @Autowired ApiController api;
  @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
  @Autowired AnalyticsService analytics;

  private void removeDemo() throws Exception {
    String sql;
    try (var input =
        new org.springframework.core.io.ClassPathResource(
                "db/migration/V13__remove_synthetic_demo.sql")
            .getInputStream()) {
      sql = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
    new org.springframework.transaction.support.TransactionTemplate(transactions)
        .executeWithoutResult(status -> db.execute(sql));
  }

  private UUID demoAccount(String balance) {
    UUID connection = UUID.randomUUID(), id = UUID.randomUUID();
    db.update(
        "insert into connection(id,provider,label,status) values(?,'mock','Sample','PAUSED')",
        connection);
    db.update(
        "insert into"
            + " account(id,name,type,currency,balance,source,balance_source,balance_as_of,connection_id)"
            + " values(?,'Sample','CHECKING','USD',?,'MOCK','MOCK',now(),?)",
        id,
        new BigDecimal(balance),
        connection);
    return id;
  }

  @Test
  void demoOnlyHistoryAndSourceRecordsAreDeletedWhileRealAccountsAndPreferencesSurvive()
      throws Exception {
    UUID demo = demoAccount("100000");
    UUID tx = UUID.randomUUID();
    db.update(
        "insert into"
            + " ledger_transaction(id,account_id,source,external_id,booked_on,description,merchant,amount,currency,status,kind,original_kind,category_id)"
            + " values(?,?,'MOCK','sample',current_date,'Sample','Sample',-12,'USD','POSTED','EXPENSE','EXPENSE','groceries')",
        tx,
        demo);
    db.update(
        "insert into raw_transaction_revision(id,account_id,source,external_id,payload)"
            + " values(?,?,'MOCK','sample','{}')",
        UUID.randomUUID(),
        demo);
    db.update(
        "insert into balance_snapshot(id,account_id,source,amount,as_of)"
            + " values(?,?,'MOCK',100000,now())",
        UUID.randomUUID(),
        demo);
    snapshots.captureToday();
    UUID own = account("CHECKING", "USD", "50.12345678");
    var ownBefore = db.queryForList("select * from account where id=?", own);
    var credentials = db.queryForList("select * from household");
    var preferences = db.queryForList("select * from workspace_preference");
    removeDemo();
    removeDemo();
    assertEquals(ownBefore, db.queryForList("select * from account where id=?", own));
    assertEquals(credentials, db.queryForList("select * from household"));
    assertEquals(preferences, db.queryForList("select * from workspace_preference"));
    for (String table :
        List.of(
            "ledger_transaction",
            "raw_transaction_revision",
            "balance_snapshot",
            "connection",
            "net_worth_snapshot"))
      assertEquals(0, db.queryForObject("select count(*) from " + table, Integer.class), table);
    assertEquals("50.12345678", point(snapshots.history(), today()).get("amount"));
  }

  @Test
  void removingDemoPreservesFrozenRealMembershipAndFxOnMixedHistoricalDates() throws Exception {
    UUID cash = account("CHECKING", "USD", "100");
    UUID euro = account("SAVINGS", "EUR", "20.00000001");
    account("CREDIT_CARD", "USD", "30");
    UUID demo = demoAccount("100000");
    rate(today(), "1.00005", "MANUAL_ESTIMATE");
    snapshots.captureToday();
    var creation =
        db.queryForObject(
            "select created_at from net_worth_snapshot where snapshot_date=?",
            java.sql.Timestamp.class,
            today());
    var realMember = member(today(), euro);
    db.update(
        "insert into net_worth_snapshot select"
            + " snapshot_date-1,reporting_currency,120.00100001,30,complete,(select jsonb_agg(m"
            + " order by n) from jsonb_array_elements(membership) with ordinality e(m,n) where"
            + " coalesce(m->>'accountId','')<>?),fx_used,created_at from net_worth_snapshot where"
            + " snapshot_date=?",
        demo.toString(),
        today());
    var unaffected =
        db.queryForMap(
            "select * from net_worth_snapshot where snapshot_date=?", today().minusDays(1));
    db.update("update account set balance=99999 where id=?", cash);
    db.update("update exchange_rate set rate=9 where base='EUR'");
    removeDemo();
    decimal("90.00100001", point(snapshots.history(), today()).get("amount"));
    assertEquals(realMember, member(today(), euro));
    assertEquals("1.00005", usedRate(today()).get("rate"));
    assertEquals(
        creation,
        db.queryForObject(
            "select created_at from net_worth_snapshot where snapshot_date=?",
            java.sql.Timestamp.class,
            today()));
    assertEquals(
        unaffected,
        db.queryForMap(
            "select * from net_worth_snapshot where snapshot_date=?", today().minusDays(1)));
    decimal(
        "99999",
        db.queryForObject("select balance from account where id=?", BigDecimal.class, cash));
    assertEquals(
        0,
        db.queryForObject(
            "select count(*) from net_worth_snapshot s cross join lateral"
                + " jsonb_array_elements(s.membership) m where m->>'accountId'=?",
            Integer.class,
            demo.toString()));
  }

  @Test
  void demoCleanupRefusesMixedOwnershipAndRollsBackWithoutDeletingAnything() {
    UUID demo = demoAccount("100000");
    snapshots.captureToday();
    db.update(
        "insert into"
            + " ledger_transaction(id,account_id,source,external_id,booked_on,description,merchant,amount,currency,status,kind,original_kind,category_id)"
            + " values(?,?,'CSV','own',current_date,'Own purchase','Own"
            + " purchase',-12,'USD','POSTED','EXPENSE','EXPENSE','groceries')",
        UUID.randomUUID(),
        demo);
    var accounts = db.queryForList("select * from account");
    var ledger = db.queryForList("select * from ledger_transaction");
    var history = stored();
    assertThrows(org.springframework.dao.DataAccessException.class, this::removeDemo);
    assertEquals(accounts, db.queryForList("select * from account"));
    assertEquals(ledger, db.queryForList("select * from ledger_transaction"));
    assertEquals(history, stored());
  }

  @Test
  void demoCleanupRefusesConfirmedLinksToRealTransactions() {
    UUID demo = demoAccount("100000"), own = account("CHECKING", "USD", "50");
    UUID sample = UUID.randomUUID(), real = UUID.randomUUID();
    db.update(
        "insert into"
            + " ledger_transaction(id,account_id,source,external_id,booked_on,description,merchant,amount,currency,status,kind,original_kind,category_id)"
            + " values(?,?,'MOCK','sample',current_date,'Sample','Sample',-12,'USD','POSTED','TRANSFER','EXPENSE','groceries')",
        sample,
        demo);
    db.update(
        "insert into"
            + " ledger_transaction(id,account_id,source,external_id,booked_on,description,merchant,amount,currency,status,kind,original_kind,category_id)"
            + " values(?,?,'MANUAL','real',current_date,'Own','Own',12,'USD','POSTED','TRANSFER','INCOME','uncategorized')",
        real,
        own);
    db.update(
        "insert into transfer_candidate(id,left_id,right_id,status)"
            + " values(?,least(?::uuid,?::uuid),greatest(?::uuid,?::uuid),'CONFIRMED')",
        UUID.randomUUID(),
        sample,
        real,
        sample,
        real);
    var ledger = db.queryForList("select * from ledger_transaction order by id");
    assertThrows(org.springframework.dao.DataAccessException.class, this::removeDemo);
    assertEquals(ledger, db.queryForList("select * from ledger_transaction order by id"));
    assertEquals(2, db.queryForObject("select count(*) from account", Integer.class));
    assertEquals(1, db.queryForObject("select count(*) from transfer_candidate", Integer.class));
  }

  @Test
  void groceryPeriodsDoNotInventAnEmptyEuroBasketButKeepRealNativeCurrencies() {
    UUID usd = account("CHECKING", "USD", "100");
    var empty = analytics.spending(today().minusMonths(1), today()).groceries();
    assertEquals(
        List.of("USD"),
        empty.current().stream().map(AnalyticsService.CurrencyAmount::currency).toList());
    db.update(
        "insert into"
            + " ledger_transaction(id,account_id,source,external_id,booked_on,description,merchant,amount,currency,status,kind,original_kind,category_id)"
            + " values(?,?,'MANUAL','usd',?,'Own groceries','Own"
            + " groceries',-12.34,'USD','POSTED','EXPENSE','EXPENSE','groceries')",
        UUID.randomUUID(),
        usd,
        today());
    var groceries = analytics.spending(today().minusMonths(1), today()).groceries();
    assertEquals(
        List.of("USD"),
        groceries.current().stream().map(AnalyticsService.CurrencyAmount::currency).toList());
    assertTrue(groceries.history().stream().allMatch(r -> r.currency().equals("USD")));
    assertEquals("12.34", groceries.current().getFirst().amount());
    UUID eur = account("CHECKING", "EUR", "20");
    db.update(
        "insert into"
            + " ledger_transaction(id,account_id,source,external_id,booked_on,description,merchant,amount,currency,status,kind,original_kind,category_id)"
            + " values(?,?,'MANUAL','eur',?,'Native groceries','Native"
            + " groceries',-2,'EUR','POSTED','EXPENSE','EXPENSE','groceries')",
        UUID.randomUUID(),
        eur,
        today());
    assertEquals(
        Set.of("USD", "EUR"),
        new HashSet<>(
            analytics.spending(today().minusMonths(1), today()).groceries().current().stream()
                .map(AnalyticsService.CurrencyAmount::currency)
                .toList()));
  }

  @BeforeEach
  void clean() {
    // Runtime finance_app cannot TRUNCATE. Discover newly migrated tables and delete children
    // before their FK parents. Leave credentials and Flyway metadata alone, and restore categories.
    var categories = db.queryForList("select id,name,parent_id from category");
    Set<String> remaining =
        new TreeSet<>(
            db.queryForList(
                "select tablename from pg_tables where schemaname='public'"
                    + " and tablename not in ('household','flyway_schema_history')",
                String.class));
    var dependencies =
        db.queryForList(
            """
            select child.relname as child,parent.relname as parent
            from pg_constraint fk
            join pg_class child on child.oid=fk.conrelid
            join pg_namespace ns on ns.oid=child.relnamespace
            join pg_class parent on parent.oid=fk.confrelid
            where fk.contype='f' and ns.nspname='public' and fk.conrelid<>fk.confrelid
            """);
    while (!remaining.isEmpty()) {
      var leaves =
          remaining.stream()
              .filter(
                  table ->
                      dependencies.stream()
                          .noneMatch(
                              fk ->
                                  table.equals(fk.get("parent"))
                                      && remaining.contains(fk.get("child"))))
              .toList();
      assertFalse(
          leaves.isEmpty(),
          "Cleanup needs an explicit strategy for cyclic foreign keys: " + remaining);
      for (String table : leaves) {
        String qualified = "public.\"" + table.replace("\"", "\"\"") + "\"";
        // V6 deliberately withholds DELETE on token_keyring. These tests create no keys;
        // an empty table is already clean. Never silently retain nonempty test data.
        if (db.queryForObject("select count(*) from " + qualified, Long.class) > 0) {
          assertTrue(
              Boolean.TRUE.equals(
                  db.queryForObject(
                      "select has_table_privilege(current_user, ?, 'DELETE')",
                      Boolean.class,
                      qualified)),
              "Cleanup needs DELETE privilege on nonempty table " + table);
          db.update("delete from " + qualified);
        }
        remaining.remove(table);
      }
    }
    for (var category : categories) {
      db.update(
          "insert into category(id,name) values(?,?)", category.get("id"), category.get("name"));
    }
    for (var category : categories) {
      if (category.get("parent_id") != null)
        db.update(
            "update category set parent_id=? where id=?",
            category.get("parent_id"),
            category.get("id"));
    }
  }

  private LocalDate today() {
    return LocalDate.now(ZONE);
  }

  private UUID account(String type, String currency, String balance) {
    UUID id = UUID.randomUUID();
    db.update(
        """
        insert into account(id,name,type,currency,balance,source,balance_source,balance_as_of)
        values(?,? ,?,?,?,'MANUAL','MANUAL',?)
        """,
        id,
        "History fixture " + id,
        type,
        currency,
        new BigDecimal(balance),
        today().atStartOfDay(ZONE).toOffsetDateTime());
    return id;
  }

  private void observed(UUID account, LocalDate date, LocalTime time, String amount) {
    db.update(
        "insert into balance_snapshot(id,account_id,amount,as_of,source) values(?,?,?,?,'CSV')",
        UUID.randomUUID(),
        account,
        new BigDecimal(amount),
        date.atTime(time).atZone(ZONE).toOffsetDateTime());
  }

  private void rate(LocalDate date, String amount, String source) {
    db.update(
        "insert into exchange_rate(base,quote,rate_date,rate,source) values('EUR','USD',?,?,?)",
        date,
        new BigDecimal(amount),
        source);
  }

  private void decimal(String expected, Object actual) {
    assertNotNull(actual);
    assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.toString())));
  }

  private Map<String, Object> point(List<Map<String, Object>> rows, LocalDate date) {
    return rows.stream()
        .filter(r -> date.toString().equals(r.get("date")))
        .findFirst()
        .orElseThrow();
  }

  /** Compare the complete persisted audit payload, including creation time, not just net worth. */
  private List<Map<String, Object>> stored() {
    return db.queryForList(
        """
        select snapshot_date,reporting_currency,assets,liabilities,complete,
               membership::text as membership,fx_used::text as fx_used,created_at
        from net_worth_snapshot order by snapshot_date
        """);
  }

  private Map<String, Object> member(LocalDate day, UUID id) {
    return db.queryForMap(
        """
        select m->>'nativeAmount' as amount,m->>'source' as source,m->>'asOf' as as_of,
               m->>'currency' as currency,m->>'archived' as archived,
               m->>'missingBalance' as missing_balance
        from net_worth_snapshot s cross join lateral jsonb_array_elements(s.membership) m
        where s.snapshot_date=? and m->>'accountId'=?
        """,
        day,
        id.toString());
  }

  private Map<String, Object> usedRate(LocalDate day) {
    return db.queryForMap(
        """
        select fx_used->'rates'->0->>'rate' as rate,fx_used->'rates'->0->>'date' as date,
               fx_used->'rates'->0->>'source' as source
        from net_worth_snapshot where snapshot_date=?
        """,
        day);
  }

  @Test
  void emptyHouseholdDoesNotFreezeZeroBeforeAnEligibleAccountExists() {
    assertTrue(snapshots.history().isEmpty());
    snapshots.captureToday();
    assertTrue(stored().isEmpty());
    UUID excluded = account("CHECKING", "USD", "42");
    UUID archived = account("CHECKING", "USD", "100");
    db.update("update account set included=false where id=?", excluded);
    db.update("update account set archived=true where id=?", archived);
    assertTrue(snapshots.history().isEmpty());
    snapshots.captureToday();
    assertTrue(stored().isEmpty());
    db.update("update account set included=true where id=?", excluded);
    var first = snapshots.history();
    assertEquals(1, first.size());
    assertEquals("42", point(first, today()).get("amount"));
    assertEquals(true, point(first, today()).get("complete"));
  }

  @Test
  void firstDailyObservationFreezesAuditWhileDashboardRemainsCurrent() {
    UUID cash = account("CHECKING", "USD", "100");
    UUID euro = account("SAVINGS", "EUR", "50");
    UUID debt = account("CREDIT_CARD", "USD", "30");
    rate(today(), "1.2", "MANUAL_ESTIMATE");
    var first = snapshots.history();
    var todayPoint = point(first, today());
    assertEquals("130", todayPoint.get("amount"));
    assertEquals("CAPTURED_CURRENT_MEMBERSHIP", todayPoint.get("policy"));
    assertEquals(true, todayPoint.get("complete"));
    assertDoesNotThrow(() -> Instant.parse((String) todayPoint.get("createdAt")));
    decimal("160", stored().getFirst().get("assets"));
    decimal("30", stored().getFirst().get("liabilities"));
    assertEquals("50", member(today(), euro).get("amount"));
    assertEquals("MANUAL", member(today(), euro).get("source"));
    assertEquals(
        today().atStartOfDay(ZONE).toInstant(),
        Instant.parse((String) member(today(), euro).get("as_of")));
    assertEquals("1.2", usedRate(today()).get("rate"));
    var before = stored();
    Object exported = api.export().get("net_worth_snapshot");

    db.update("update account set balance=200 where id=?", cash);
    db.update("update account set balance=1000,included=false where id=?", euro);
    db.update("update account set archived=true where id=?", debt);
    db.update("update exchange_rate set rate=9 where base='EUR'");
    account("CASH", "USD", "400");
    var dashboard = reporting.dashboard();
    decimal("600", dashboard.get("assets"));
    decimal("0", dashboard.get("liabilities"));
    assertEquals(true, dashboard.get("complete"));
    assertEquals(first, dashboard.get("history"));
    snapshots.captureToday();
    assertEquals(first, snapshots.history());
    assertEquals(before, stored());
    assertEquals(exported, api.export().get("net_worth_snapshot"));

    db.update("update account set archived=true");
    assertEquals(first, snapshots.history(), "Archiving everyone must retain the original points");
    assertEquals(before, stored());
  }

  @Test
  void legacyUsesLatestLocalDayObservationAndDatedFallbackWithoutClaimingKnownMembership() {
    LocalDate day = today().minusDays(6);
    UUID cash = account("CHECKING", "USD", "500");
    UUID euro = account("SAVINGS", "EUR", "50");
    observed(cash, day.minusDays(2), LocalTime.NOON, "100");
    // 00:30 Berlin belongs to the preceding UTC date: selection must use finance.zone.
    observed(euro, day, LocalTime.of(0, 30), "20");
    observed(cash, day, LocalTime.of(23, 30), "150");
    observed(cash, day.plusDays(2), LocalTime.NOON, "999");
    rate(day.minusDays(3), "1.1", "ECB_REFERENCE");
    rate(day.minusDays(1), "1.2", "MANUAL_ESTIMATE");
    rate(day.plusDays(1), "1.9", "ECB_REFERENCE");
    var history = snapshots.history();
    assertEquals(
        List.of(
            day.minusDays(2).toString(),
            day.toString(),
            day.plusDays(2).toString(),
            today().toString()),
        history.stream().map(r -> r.get("date")).toList());
    var legacy = point(history, day);
    assertEquals("174", legacy.get("amount"));
    assertEquals(true, legacy.get("complete"));
    assertEquals("LEGACY_CURRENT_MEMBERSHIP_RECONSTRUCTION", legacy.get("policy"));
    assertEquals(
        "false",
        db.queryForObject(
            "select membership->0->>'historicalMembershipKnown' from net_worth_snapshot where"
                + " snapshot_date=?",
            String.class,
            day));
    assertEquals("150", member(day, cash).get("amount"));
    assertEquals("20", member(day, euro).get("amount"));
    assertEquals("CSV", member(day, euro).get("source"));
    assertEquals(
        day.atTime(0, 30).atZone(ZONE).toInstant(),
        Instant.parse((String) member(day, euro).get("as_of")));
    assertEquals(day.minusDays(1).toString(), usedRate(day).get("date"));
    assertEquals("MANUAL_ESTIMATE", usedRate(day).get("source"));
    assertEquals("1.2", usedRate(day).get("rate"));
    assertEquals(false, point(history, day.minusDays(2)).get("complete"));
    assertEquals("true", member(day.minusDays(2), euro).get("missing_balance"));
    var original = stored();
    db.update("update account set archived=true where id=?", euro);
    observed(cash, day.minusDays(1), LocalTime.NOON, "12345");
    rate(day, "8", "ECB_REFERENCE");
    assertEquals(
        history, snapshots.history(), "Late imports must not reseed or rewrite legacy dates");
    assertEquals(original, stored());
  }

  @Test
  void missingRateRemainsIncompleteAfterFxArrivesAndExportsKeepOriginalPayload() {
    LocalDate day = today().minusDays(3);
    UUID cash = account("CHECKING", "USD", "100");
    UUID euro = account("SAVINGS", "EUR", "50");
    observed(cash, day, LocalTime.NOON, "100");
    observed(euro, day, LocalTime.NOON, "50");
    var history = snapshots.history();
    assertEquals(2, history.size());
    for (var p : history) {
      assertEquals("100", p.get("amount"));
      assertEquals(false, p.get("complete"));
    }
    assertEquals(
        "EUR",
        db.queryForObject(
            "select fx_used->'missing'->0->>'base' from net_worth_snapshot where snapshot_date=?",
            String.class,
            day));
    assertEquals(
        euro.toString(),
        db.queryForObject(
            "select fx_used->'missing'->0->>'accountId' from net_worth_snapshot where"
                + " snapshot_date=?",
            String.class,
            day));
    var before = stored();
    Object exported = api.export().get("net_worth_snapshot");
    rate(day, "1.2", "ECB_REFERENCE");
    var dashboard = reporting.dashboard();
    decimal("160", dashboard.get("assets"));
    assertEquals(true, dashboard.get("complete"), "Live completeness can recover independently");
    assertEquals(history, dashboard.get("history"));
    assertEquals(history, snapshots.history());
    assertEquals(before, stored());
    assertEquals(exported, api.export().get("net_worth_snapshot"));
    assertEquals("50", member(day, euro).get("amount"), "Excluded native money remains auditable");
  }

  @Test
  void latestRateDateWinsAndSourceOrderBreaksOnlySameDateTies() {
    LocalDate day = today().minusDays(4);
    UUID euro = account("SAVINGS", "EUR", "10");
    observed(euro, day, LocalTime.NOON, "10");
    observed(euro, day.plusDays(1), LocalTime.NOON, "10");
    rate(day.minusDays(1), "1.1", "ECB_REFERENCE");
    rate(day, "1.2", "MANUAL_ESTIMATE");
    rate(day.plusDays(1), "1.8", "MANUAL_ESTIMATE");
    rate(day.plusDays(1), "1.3", "ECB_REFERENCE");
    rate(today().plusDays(1), "99", "ECB_REFERENCE");
    var history = snapshots.history();
    assertEquals("12", point(history, day).get("amount"));
    assertEquals("MANUAL_ESTIMATE", usedRate(day).get("source"));
    assertEquals("13", point(history, day.plusDays(1)).get("amount"));
    assertEquals("ECB_REFERENCE", usedRate(day.plusDays(1)).get("source"));
    assertEquals("13", point(history, today()).get("amount"));
  }

  @Test
  void databaseTriggerRejectsUpdatesEvenWhenValuesDoNotChange() {
    account("CHECKING", "USD", "123.45678901");
    snapshots.captureToday();
    var original = stored();
    assertEquals(1, original.size());
    for (String assignment :
        List.of(
            "assets=0",
            "membership='[]'::jsonb",
            "fx_used='{}'::jsonb",
            "complete=not complete",
            "assets=assets")) {
      var failure =
          assertThrows(
              DataIntegrityViolationException.class,
              () -> db.update("update net_worth_snapshot set " + assignment));
      assertInstanceOf(SQLException.class, failure.getMostSpecificCause());
      assertEquals("23514", ((SQLException) failure.getMostSpecificCause()).getSQLState());
      assertEquals(original, stored(), "Rejected UPDATE must leave every persisted field intact");
    }
    assertEquals("123.45678901", point(snapshots.history(), today()).get("amount"));
  }
}
