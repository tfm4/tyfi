package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AccountingIT {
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
  }

  @Autowired JdbcTemplate db;
  @Autowired AccountService accounts;
  @Autowired LedgerService ledger;
  @Autowired ImportService imports;
  @Autowired ReportingService reporting;
  @Autowired SyncRunner runner;
  @Autowired TokenVault vault;
  @Autowired SyncApplier applier;
  @LocalServerPort int port;

  @BeforeEach
  void clean() {
    for (String table :
        List.of(
            "anomaly_review",
            "forecast_plan",
            "saved_report",
            "investment_activity_revision",
            "investment_activity",
            "investment_holding",
            "holding_revision",
            "holding_set",
            "investment_contribution_plan",
            "retirement_scenario",
            "recurring_price_history",
            "recurring_item",
            "goal_allocation",
            "savings_goal",
            "budget",
            "debt_details",
            "reimbursement_link",
            "explicit_transfer",
            "transaction_tag",
            "transaction_split",
            "ledger_edit_revision",
            "net_worth_snapshot",
            "duplicate_candidate",
            "categorization_rule",
            "transfer_candidate",
            "raw_transaction_revision",
            "ledger_transaction",
            "import_batch",
            "balance_snapshot",
            "sync_history",
            "account",
            "institution",
            "connection",
            "audit_event",
            "exchange_rate")) db.update("delete from " + table);
  }

  UUID account(String type, String currency, String balance) {
    return accounts.create(
        new AccountService.CreateAccount(
            "Test " + UUID.randomUUID(), "Test bank", type, currency, "Joint", balance, true));
  }

  FinancialProvider.Entry entry(
      String id, String pending, String amount, String kind, String status) {
    return new FinancialProvider.Entry(
        "",
        id,
        pending,
        LocalDate.now(ZoneId.of("Europe/Berlin")),
        "Grocery store",
        new BigDecimal(amount),
        "USD",
        status,
        kind,
        "groceries",
        "{\"test\":true}");
  }

  @Test
  void manualCategoryAndMerchantRuleAreAtomicAndSurviveProviderUpdates() {
    UUID account = account("CHECKING", "USD", "1000");
    db.update(
        "insert into categorization_rule(id,contains_text,category_id,priority)"
            + " values(?,'grocery','shopping',0)",
        UUID.randomUUID());
    ledger.upsert(account, "API", entry("first", null, "-10", "EXPENSE", "POSTED"), null);
    ledger.upsert(account, "API", entry("existing", null, "-5", "EXPENSE", "POSTED"), null);
    UUID first =
        db.queryForObject(
            "select id from ledger_transaction where external_id='first'", UUID.class);
    ledger.categorize(first, "groceries", "My note", "Grocery store");
    ledger.categorize(first, "groceries", null, "  gRoCeRy StOrE  ");
    assertEquals(2, db.queryForObject("select count(*) from categorization_rule", Integer.class));
    assertEquals(
        "shopping",
        db.queryForObject(
            "select category_id from ledger_transaction where external_id='existing'",
            String.class));
    ledger.upsert(account, "API", entry("future", null, "-11", "EXPENSE", "POSTED"), null);
    assertEquals(
        "groceries",
        db.queryForObject(
            "select category_id from ledger_transaction where external_id='future'", String.class));
    UUID future =
        db.queryForObject(
            "select id from ledger_transaction where external_id='future'", UUID.class);
    ledger.categorize(future, "pets", null, null);
    ledger.upsert(account, "API", entry("future", null, "-12", "EXPENSE", "POSTED"), null);
    assertEquals(
        "pets",
        db.queryForObject(
            "select category_id from ledger_transaction where id=?", String.class, future));
    assertEquals(
        "My note",
        db.queryForObject("select notes from ledger_transaction where id=?", String.class, first));
    assertEquals(
        first,
        db.queryForObject(
            "select id from ledger_transaction where external_id='first'", UUID.class));
    assertEquals(
        4, db.queryForObject("select count(*) from raw_transaction_revision", Integer.class));
    assertEquals(
        3,
        db.queryForObject(
            "select count(*) from ledger_edit_revision where reason='CATEGORY_CHANGED'",
            Integer.class));
    assertEquals(
        "1000.00000000",
        db.queryForObject("select balance::text from account where id=?", String.class, account));
  }

  @Test
  void invalidRuleCannotPartiallyChangeACategoryOrCreateAnAuditRecord() {
    UUID account = account("CHECKING", "USD", "1000");
    ledger.upsert(account, "API", entry("first", null, "-10", "EXPENSE", "POSTED"), null);
    UUID id = db.queryForObject("select id from ledger_transaction", UUID.class);
    assertThrows(
        IllegalArgumentException.class,
        () -> ledger.categorize(id, "restaurants", "New note", "different merchant"));
    assertThrows(
        IllegalArgumentException.class, () -> ledger.categorize(id, "restaurants", null, " "));
    assertThrows(
        IllegalArgumentException.class,
        () -> ledger.categorize(id, "missing-category", null, "Grocery store"));
    assertEquals(
        "groceries", db.queryForObject("select category_id from ledger_transaction", String.class));
    assertFalse(db.queryForObject("select category_manual from ledger_transaction", Boolean.class));
    assertEquals(0, db.queryForObject("select count(*) from categorization_rule", Integer.class));
    assertEquals(0, db.queryForObject("select count(*) from ledger_edit_revision", Integer.class));
  }

  @Test
  void repeatedCsvDoesNotDuplicateAndInvalidBatchRollsBack() throws Exception {
    UUID id = account("CHECKING", "USD", "2000");
    byte[] csv =
        "external_id,date,description,amount,currency,kind,category\na,2026-01-01,REWE,-12.34,USD,EXPENSE,groceries\n"
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    assertEquals(1, imports.importCsv(id, csv).inserted());
    assertTrue(imports.importCsv(id, csv).alreadyImported());
    assertEquals(1, db.queryForObject("select count(*) from ledger_transaction", Integer.class));
    byte[] invalid =
        new String(csv, java.nio.charset.StandardCharsets.UTF_8)
            .replace("groceries\n", "not-a-category\n")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    assertThrows(IllegalArgumentException.class, () -> imports.importCsv(id, invalid));
    assertEquals(1, db.queryForObject("select count(*) from import_batch", Integer.class));
  }

  @Test
  void pendingPostedCorrectionsAndManualCategories() {
    UUID id = account("CREDIT_CARD", "USD", "100");
    ledger.upsert(id, "MOCK", entry("pending", null, "-20", "EXPENSE", "PENDING"), null);
    ledger.upsert(id, "MOCK", entry("posted", "pending", "-22", "EXPENSE", "POSTED"), null);
    ledger.upsert(id, "MOCK", entry("posted", "pending", "-22", "EXPENSE", "POSTED"), null);
    assertEquals(
        1,
        db.queryForObject(
            "select count(*) from ledger_transaction where status='POSTED'", Integer.class));
    db.update(
        "update ledger_transaction set category_id='shopping',category_manual=true where"
            + " external_id='posted'");
    ledger.upsert(id, "MOCK", entry("posted", null, "-24", "EXPENSE", "POSTED"), null);
    assertEquals(
        "shopping",
        db.queryForObject(
            "select category_id from ledger_transaction where external_id='posted'", String.class));
    assertEquals(
        4, db.queryForObject("select count(*) from raw_transaction_revision", Integer.class));
    assertEquals("24", reporting.dashboard().get("spending"));
  }

  @Test
  void netWorthTransfersRefundsAndCorrections() {
    UUID cash = account("CHECKING", "USD", "1000"), card = account("CREDIT_CARD", "USD", "200");
    ledger.upsert(cash, "MANUAL", entry("payment", null, "-50", "EXPENSE", "POSTED"), null);
    ledger.upsert(card, "MOCK", entry("received", null, "50", "INCOME", "POSTED"), null);
    ledger.detectTransfers();
    UUID pair = db.queryForObject("select id from transfer_candidate", UUID.class);
    ledger.confirmTransfer(pair);
    ledger.upsert(card, "MOCK", entry("purchase", null, "-100", "EXPENSE", "POSTED"), null);
    ledger.upsert(card, "MOCK", entry("refund", null, "20", "REFUND", "POSTED"), null);
    var report = reporting.dashboard();
    assertEquals("800", report.get("netWorth"));
    assertEquals("80", report.get("spending"));
    assertEquals("0", report.get("income"));
    // A provider correction breaks the transfer; restore the original classifications on both
    // sides.
    ledger.upsert(card, "MOCK", entry("received", null, "45", "INCOME", "POSTED"), null);
    assertEquals(
        "REJECTED",
        db.queryForObject("select status from transfer_candidate where id=?", String.class, pair));
    assertEquals("130", reporting.dashboard().get("spending"));
    assertEquals("45", reporting.dashboard().get("income"));
  }

  @Test
  @org.springframework.transaction.annotation.Transactional
  void candidateMatchingStaysSelectiveAndCanonicalOnLargeRepeatedHistories() {
    UUID cash = account("CHECKING", "USD", "1000");
    UUID savings = account("SAVINGS", "USD", "1000");
    db.execute("SET LOCAL statement_timeout='5s'");
    db.update(
        """
        insert into ledger_transaction(id,account_id,source,external_id,booked_on,description,merchant,amount,currency,status,kind,category_id,original_kind)
        select gen_random_uuid(),?,'CSV','large-'||n,current_date,'Synthetic repeated purchase','same merchant',-12.34,'USD','POSTED','EXPENSE','groceries','EXPENSE'
        from generate_series(1,50000) n
        """,
        cash);
    ledger.upsert(cash, "MANUAL", entry("positive-first", null, "17", "INCOME", "POSTED"), null);
    ledger.upsert(
        savings, "MANUAL", entry("negative-last", null, "-17", "EXPENSE", "POSTED"), null);
    ledger.upsert(cash, "MANUAL", entry("positive-last", null, "29", "INCOME", "POSTED"), null);
    ledger.upsert(
        savings, "MANUAL", entry("negative-first", null, "-29", "EXPENSE", "POSTED"), null);
    ledger.upsert(cash, "CSV", entry("duplicate-csv", null, "-50", "EXPENSE", "POSTED"), null);
    ledger.upsert(cash, "MOCK", entry("duplicate-mock", null, "-50", "EXPENSE", "POSTED"), null);
    for (var pair :
        List.of(
            List.of("positive-first", "00000000-0000-0000-0000-000000000001"),
            List.of("negative-last", "00000000-0000-0000-0000-000000000099"),
            List.of("positive-last", "00000000-0000-0000-0000-000000000098"),
            List.of("negative-first", "00000000-0000-0000-0000-000000000002"),
            List.of("duplicate-csv", "00000000-0000-0000-0000-000000000097"),
            List.of("duplicate-mock", "00000000-0000-0000-0000-000000000003"))) {
      db.update(
          "update ledger_transaction set id=? where external_id=?",
          UUID.fromString(pair.get(1)),
          pair.get(0));
    }
    db.update(
        "update ledger_transaction set booked_on=booked_on-3 where external_id='negative-last'");
    db.update("ANALYZE ledger_transaction");
    ledger.detectTransfers();
    ledger.detectTransfers();
    assertEquals(2, db.queryForObject("select count(*) from transfer_candidate", Integer.class));
    assertEquals(1, db.queryForObject("select count(*) from duplicate_candidate", Integer.class));
    assertEquals(
        0,
        db.queryForObject(
            "select count(*) from transfer_candidate where left_id>=right_id", Integer.class));
    assertEquals(
        50006, db.queryForObject("select count(*) from ledger_transaction", Integer.class));
    assertEquals(
        0,
        db.queryForObject(
            "select count(*) from ledger_transaction where kind='TRANSFER' or duplicate_of is not"
                + " null",
            Integer.class));
    db.update(
        "update ledger_transaction set booked_on=booked_on-1 where external_id='negative-last'");
    db.update("delete from transfer_candidate");
    ledger.detectTransfers();
    assertEquals(1, db.queryForObject("select count(*) from transfer_candidate", Integer.class));
  }

  @Test
  void missingFxIsVisibleAndHistoricalRatesAreDated() {
    account("SAVINGS", "EUR", "100");
    assertEquals(false, reporting.dashboard().get("complete"));
    db.update(
        "insert into exchange_rate values('EUR','USD',?,1.08,'MANUAL_ESTIMATE')",
        LocalDate.now().minusDays(1));
    assertEquals("108", reporting.dashboard().get("assets"));
  }

  @Test
  void repeatedMockSyncKeepsLedgerStableAndRespectsCooldown() {
    UUID id = UUID.randomUUID();
    db.update(
        "insert into connection(id,provider,label,encrypted_token) values(?,'mock','test',?)",
        id,
        vault.encrypt(id, "synthetic-only"));
    assertTrue(runner.run(id, true));
    int count = db.queryForObject("select count(*) from ledger_transaction", Integer.class);
    assertFalse(runner.run(id, true));
    db.update("update connection set manual_after=now()-interval '1 minute' where id=?", id);
    assertTrue(runner.run(id, true));
    assertEquals(
        count, db.queryForObject("select count(*) from ledger_transaction", Integer.class));
    assertEquals(4, db.queryForObject("select count(*) from account", Integer.class));
  }

  @Test
  void duplicateReviewPreservesRawRecordsAndExcludesOnlyConfirmedCopy() {
    UUID id = account("CHECKING", "USD", "100");
    ledger.upsert(id, "CSV", entry("csv", null, "-10", "EXPENSE", "POSTED"), null);
    ledger.upsert(id, "MOCK", entry("api", null, "-10", "EXPENSE", "POSTED"), null);
    ledger.detectTransfers();
    assertEquals("20", reporting.dashboard().get("spending"));
    UUID keep =
        db.queryForObject("select id from ledger_transaction where source='MOCK'", UUID.class);
    ledger.confirmDuplicate(
        db.queryForObject("select id from duplicate_candidate", UUID.class), keep);
    assertEquals("10", reporting.dashboard().get("spending"));
    assertEquals(
        2, db.queryForObject("select count(*) from raw_transaction_revision", Integer.class));
  }

  @Test
  void incompleteSyncRollsBackAccountsLedgerAndCursor() {
    UUID connection = UUID.randomUUID(), job = UUID.randomUUID();
    db.update(
        "insert into connection(id,provider,label,cursor,lease_owner,lease_until)"
            + " values(?,'mock','test','before',?,now()+interval '5 minutes')",
        connection,
        job);
    db.update(
        "insert into sync_history(id,connection_id,status) values(?,?,'RUNNING')", job, connection);
    var remote =
        new FinancialProvider.RemoteAccount(
            "checking", "test", "CHECKING", "USD", new BigDecimal("200"), Instant.now());
    var invalid =
        new FinancialProvider.Entry(
            "checking",
            "bad",
            null,
            LocalDate.now(),
            "invalid category",
            new BigDecimal("-5"),
            "USD",
            "POSTED",
            "EXPENSE",
            "missing-category",
            "{}");
    assertThrows(
        org.springframework.dao.DataIntegrityViolationException.class,
        () ->
            applier.apply(
                connection,
                job,
                new FinancialProvider.Delta(
                    List.of(remote), List.of(invalid), List.of(), "after")));
    assertEquals(0, db.queryForObject("select count(*) from account", Integer.class));
    assertEquals(
        0, db.queryForObject("select count(*) from raw_transaction_revision", Integer.class));
    assertEquals(
        "before",
        db.queryForObject("select cursor from connection where id=?", String.class, connection));
  }

  @Test
  void sourceCorrectionInvalidatesDuplicateConfirmation() {
    UUID id = account("CHECKING", "USD", "100");
    ledger.upsert(id, "CSV", entry("csv", null, "-10", "EXPENSE", "POSTED"), null);
    ledger.upsert(id, "MOCK", entry("api", null, "-10", "EXPENSE", "POSTED"), null);
    ledger.detectTransfers();
    UUID keep =
        db.queryForObject("select id from ledger_transaction where source='MOCK'", UUID.class);
    ledger.confirmDuplicate(
        db.queryForObject("select id from duplicate_candidate", UUID.class), keep);
    ledger.upsert(id, "MOCK", entry("api", null, "-15", "EXPENSE", "POSTED"), null);
    assertEquals("25", reporting.dashboard().get("spending"));
    assertEquals(
        0,
        db.queryForObject(
            "select count(*) from ledger_transaction where duplicate_of is not null",
            Integer.class));
  }

  @Test
  void customRulesNeverOverrideManualCategories() {
    UUID id = account("CHECKING", "USD", "100");
    db.update(
        "insert into categorization_rule(id,contains_text,category_id)"
            + " values(?,'grocery','shopping')",
        UUID.randomUUID());
    ledger.upsert(id, "MOCK", entry("a", null, "-10", "EXPENSE", "POSTED"), null);
    assertEquals(
        "shopping", db.queryForObject("select category_id from ledger_transaction", String.class));
    db.update("update ledger_transaction set category_manual=true,category_id='pets'");
    ledger.upsert(id, "MOCK", entry("a", null, "-10", "EXPENSE", "POSTED"), null);
    assertEquals(
        "pets", db.queryForObject("select category_id from ledger_transaction", String.class));
  }

  @Test
  void httpRequiresAuthenticationAndCsrf() throws Exception {
    HttpClient client = HttpClient.newHttpClient();
    var get =
        client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/accounts"))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(401, get.statusCode());
    var post =
        client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        "username=household&password=test-household-password-long"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(403, post.statusCode());
  }
}
