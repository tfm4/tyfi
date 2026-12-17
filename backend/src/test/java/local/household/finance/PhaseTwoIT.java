package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Service-level accounting contracts; deliberately independent of evolving HTTP/security code. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PhaseTwoIT {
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
    r.add("finance.zone", () -> "Europe/Berlin");
  }

  @Autowired JdbcTemplate db;
  @Autowired AccountService accounts;
  @Autowired LedgerService ledger;
  @Autowired LedgerExtrasService extras;
  @Autowired PlanningService planning;
  @Autowired RecurringService recurring;
  @Autowired ApiController api;
  @Autowired ReportingService reporting;
  @Autowired MappedImportService imports;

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

  private UUID account(String type, String currency, String balance) {
    return accounts.create(
        new AccountService.CreateAccount(
            "Phase two " + UUID.randomUUID(),
            "Phase two bank",
            type,
            currency,
            "Joint",
            balance,
            true));
  }

  private LocalDate today() {
    return LocalDate.now(ZoneId.of("Europe/Berlin"));
  }

  private FinancialProvider.Entry entry(
      String externalId,
      LocalDate date,
      String value,
      String currency,
      String kind,
      String status,
      String category) {
    return new FinancialProvider.Entry(
        "",
        externalId,
        null,
        date,
        "Phase two fixture",
        new BigDecimal(value),
        currency,
        status,
        kind,
        category,
        "{\"phase\":2}");
  }

  private UUID transaction(
      UUID account,
      LocalDate date,
      String value,
      String currency,
      String kind,
      String status,
      String category) {
    String externalId = UUID.randomUUID().toString();
    ledger.upsert(
        account, "MOCK", entry(externalId, date, value, currency, kind, status, category), null);
    return db.queryForObject(
        "select id from ledger_transaction where account_id=? and external_id=?",
        UUID.class,
        account,
        externalId);
  }

  private UUID transaction(
      UUID account, String value, String currency, String kind, String category) {
    return transaction(account, today(), value, currency, kind, "POSTED", category);
  }

  private void correct(UUID id, String value, String status) {
    var tx = db.queryForMap("select * from ledger_transaction where id=?", id);
    ledger.upsert(
        (UUID) tx.get("account_id"),
        (String) tx.get("source"),
        entry(
            (String) tx.get("external_id"),
            ((java.sql.Date) tx.get("booked_on")).toLocalDate(),
            value,
            (String) tx.get("currency"),
            (String) tx.get("original_kind"),
            status,
            (String) tx.get("category_id")),
        null);
  }

  private LedgerExtrasService.Split split(String value, String category, String kind) {
    return new LedgerExtrasService.Split(value, category, kind);
  }

  private void decimal(String expected, Object actual) {
    assertNotNull(actual);
    assertEquals(
        0,
        new BigDecimal(expected).compareTo(new BigDecimal(actual.toString())),
        () -> "Expected " + expected + " but got " + actual);
  }

  private int count(String table) {
    return db.queryForObject("select count(*) from " + table, Integer.class);
  }

  private void rejectsInvalidDebt(Runnable operation) {
    var failure = assertThrows(RuntimeException.class, operation::run);
    assertTrue(
        failure instanceof IllegalArgumentException
            || failure instanceof org.springframework.dao.DataIntegrityViolationException,
        () -> "Expected input validation or a database constraint, not " + failure);
  }

  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> rows(Map<String, Object> result, String key) {
    return (List<Map<String, Object>>) result.get(key);
  }

  private Map<String, Object> budget(
      String period, String frequency, String category, String currency) {
    return rows(planning.budgets(period, frequency), "rows").stream()
        .filter(r -> category.equals(r.get("category")) && currency.equals(r.get("currency")))
        .findFirst()
        .orElseThrow();
  }

  private Map<String, Object> goal(UUID id) {
    return planning.goals().stream().filter(g -> id.equals(g.get("id"))).findFirst().orElseThrow();
  }

  @Test
  void loanSplitCountsOnlyInterestInReportsAndNativeBudgets() {
    UUID cash = account("CHECKING", "USD", "2000");
    UUID payment = transaction(cash, "-500.00000001", "USD", "EXPENSE", "debt-payments");
    extras.edit(
        payment,
        "Loan payment",
        List.of(" Loan ", "loan", "INTEREST"),
        List.of(
            split("-450", "debt-payments", "TRANSFER"),
            split("-50.00000001", "debt-payments", "EXPENSE")),
        null);

    var details = extras.details(payment);
    assertEquals("Loan payment", details.get("notes"));
    assertEquals(List.of("interest", "loan"), details.get("tags"));
    assertEquals(2, rows(details, "splits").size());
    decimal(
        "-500.00000001",
        db.queryForObject(
            "select amount from ledger_transaction where id=?", BigDecimal.class, payment));
    decimal(
        "2000",
        db.queryForObject("select balance from account where id=?", BigDecimal.class, cash));
    decimal("50.00000001", reporting.dashboard().get("spending"));
    decimal("0", reporting.dashboard().get("income"));
    var month = YearMonth.from(today()).toString();
    planning.saveBudget("debt-payments", "USD", "MONTHLY", month, "100", false);
    decimal("50.00000001", budget(month, "MONTHLY", "debt-payments", "USD").get("spent"));
  }

  @Test
  void invalidSplitReplacementRollsBackNotesTagsAndPriorComponents() {
    UUID tx =
        transaction(account("CHECKING", "USD", "100"), "-0.30", "USD", "EXPENSE", "groceries");
    extras.edit(
        tx,
        "Keep this",
        List.of("keep"),
        List.of(split("-0.10", "groceries", "EXPENSE"), split("-0.20", "shopping", "EXPENSE")),
        null);
    var before = extras.details(tx);
    int revisions = count("ledger_edit_revision");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            extras.edit(
                tx,
                "Do not save",
                List.of("changed"),
                List.of(
                    split("-0.1", "groceries", "EXPENSE"),
                    split("-0.19999999", "shopping", "EXPENSE")),
                null));
    assertEquals(before, extras.details(tx));
    assertEquals(revisions, count("ledger_edit_revision"));
    // A failure after deleting existing components must also roll back the entire edit.
    assertThrows(
        org.springframework.dao.DataIntegrityViolationException.class,
        () ->
            extras.edit(
                tx,
                "Bad category",
                List.of("changed"),
                List.of(split("-0.30", "missing-category", "EXPENSE")),
                null));
    assertEquals(before, extras.details(tx));
    assertEquals(revisions, count("ledger_edit_revision"));
  }

  @Test
  void clearingSplitsRestoresParentClassificationWithoutChangingRawHistory() {
    UUID tx =
        transaction(account("CHECKING", "USD", "1000"), "-100", "USD", "EXPENSE", "groceries");
    extras.edit(
        tx,
        null,
        List.of(),
        List.of(split("-80", "savings", "TRANSFER"), split("-20", "shopping", "EXPENSE")),
        null);
    decimal("20", reporting.dashboard().get("spending"));
    extras.edit(tx, "Unsplit", List.of(), List.of(), null);
    assertTrue(rows(extras.details(tx), "splits").isEmpty());
    decimal("100", reporting.dashboard().get("spending"));
    decimal("100", reporting.dashboard().get("groceries"));
    assertEquals(1, count("raw_transaction_revision"));
    assertEquals(2, count("ledger_edit_revision"));
  }

  @Test
  void reimbursementOffsetsOriginalExpenseInsteadOfCreatingIncome() {
    UUID cash = account("CHECKING", "USD", "1000");
    UUID expense = transaction(cash, "-100", "USD", "EXPENSE", "groceries");
    UUID reimbursement = transaction(cash, "40", "USD", "INCOME", "uncategorized");
    extras.edit(reimbursement, "Shared groceries", List.of("shared"), List.of(), expense);
    assertEquals(expense, extras.details(reimbursement).get("reimbursementOf"));
    decimal("60", reporting.dashboard().get("spending"));
    decimal("60", reporting.dashboard().get("groceries"));
    decimal("0", reporting.dashboard().get("income"));
    extras.edit(reimbursement, null, List.of(), List.of(), null);
    decimal("100", reporting.dashboard().get("spending"));
    decimal("40", reporting.dashboard().get("income"));
    assertNull(extras.details(reimbursement).get("reimbursementOf"));
  }

  @Test
  void reimbursementLimitAndEligibilityFailuresAreAtomic() {
    UUID cash = account("CHECKING", "USD", "1000");
    UUID expense = transaction(cash, "-100", "USD", "EXPENSE", "groceries");
    UUID first = transaction(cash, "60", "USD", "INCOME", "uncategorized");
    UUID second = transaction(cash, "50", "USD", "INCOME", "uncategorized");
    extras.edit(first, "Keep", List.of("keep"), List.of(), expense);
    assertThrows(
        IllegalArgumentException.class,
        () -> extras.edit(second, "Too much", List.of(), List.of(), expense));
    assertEquals(1, count("reimbursement_link"));
    assertNull(extras.details(second).get("notes"));
    UUID eur =
        transaction(account("CHECKING", "EUR", "100"), "10", "EUR", "INCOME", "uncategorized");
    assertThrows(
        IllegalArgumentException.class,
        () -> extras.edit(eur, null, List.of(), List.of(), expense));
    assertThrows(
        IllegalArgumentException.class,
        () -> extras.edit(expense, null, List.of(), List.of(), first));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            extras.edit(
                expense, null, List.of(), List.of(split("-100", "groceries", "EXPENSE")), null));
    assertEquals("Keep", extras.details(first).get("notes"));
    assertEquals(1, count("reimbursement_link"));
  }

  @Test
  void explicitCrossCurrencyTransferUsesActualNativeAmountsAndNeverSeedsReportingFx() {
    UUID usd = account("CHECKING", "USD", "1000"), eur = account("CHECKING", "EUR", "500");
    UUID out = transaction(usd, "-100", "USD", "EXPENSE", "uncategorized");
    UUID in = transaction(eur, "92.50", "EUR", "INCOME", "uncategorized");
    extras.transfer(out, in, null);
    decimal(
        "0.925", db.queryForObject("select actual_rate from explicit_transfer", BigDecimal.class));
    assertEquals(in, extras.details(out).get("transferWith"));
    assertEquals(out, extras.details(in).get("transferWith"));
    decimal(
        "-100",
        db.queryForObject(
            "select amount from ledger_transaction where id=?", BigDecimal.class, out));
    decimal(
        "92.50",
        db.queryForObject(
            "select amount from ledger_transaction where id=?", BigDecimal.class, in));
    assertEquals(
        2,
        db.queryForObject(
            "select count(*) from ledger_transaction where kind='TRANSFER'", Integer.class));
    assertEquals(0, count("exchange_rate"), "Actual transfer rate is not a reporting rate");
    decimal("0", reporting.dashboard().get("spending"));
    decimal("0", reporting.dashboard().get("income"));
    assertEquals(
        false, reporting.dashboard().get("complete"), "EUR balances still need dated reporting FX");
    assertThrows(IllegalArgumentException.class, () -> extras.transfer(out, in, "0.925"));
  }

  @Test
  void explicitTransferRejectsWrongRateSameCurrencySameSignAndSameAccount() {
    UUID usd = account("CHECKING", "USD", "1000"), eur = account("SAVINGS", "EUR", "100");
    UUID out = transaction(usd, "-100", "USD", "EXPENSE", "uncategorized");
    UUID in = transaction(eur, "90", "EUR", "INCOME", "uncategorized");
    assertThrows(IllegalArgumentException.class, () -> extras.transfer(out, in, "1.1"));
    assertEquals(0, count("explicit_transfer"));
    assertEquals(
        "EXPENSE",
        db.queryForObject("select kind from ledger_transaction where id=?", String.class, out));
    UUID sameAccount = transaction(usd, "100", "USD", "INCOME", "uncategorized");
    UUID sameCurrency =
        transaction(account("SAVINGS", "USD", "100"), "100", "USD", "INCOME", "uncategorized");
    UUID sameSign = transaction(eur, "-90", "EUR", "EXPENSE", "uncategorized");
    assertThrows(IllegalArgumentException.class, () -> extras.transfer(out, out, null));
    assertThrows(IllegalArgumentException.class, () -> extras.transfer(out, sameAccount, null));
    assertThrows(IllegalArgumentException.class, () -> extras.transfer(out, sameCurrency, null));
    assertThrows(IllegalArgumentException.class, () -> extras.transfer(out, sameSign, null));
    extras.transfer(out, in, "0.9");
    decimal(
        "0.9", db.queryForObject("select actual_rate from explicit_transfer", BigDecimal.class));
  }

  @Test
  void sourceAmountCorrectionInvalidatesSplitAndPreservesManualAndRawHistory() {
    UUID tx =
        transaction(account("CHECKING", "USD", "1000"), "-100", "USD", "EXPENSE", "groceries");
    extras.edit(
        tx,
        "Keep note",
        List.of("keep"),
        List.of(split("-80", "savings", "TRANSFER"), split("-20", "groceries", "EXPENSE")),
        null);
    int revisions = count("ledger_edit_revision");
    correct(tx, "-120", "POSTED");
    assertTrue(
        rows(extras.details(tx), "splits").isEmpty(),
        "Stale splits must not block or survive source corrections");
    assertEquals("Keep note", extras.details(tx).get("notes"));
    assertEquals(List.of("keep"), extras.details(tx).get("tags"));
    assertEquals(
        true,
        db.queryForObject(
            "select needs_review from ledger_transaction where id=?", Boolean.class, tx));
    assertTrue(
        count("ledger_edit_revision") > revisions, "Archive invalidated split before deleting it");
    assertEquals(2, count("raw_transaction_revision"));
    decimal("120", reporting.dashboard().get("spending"));
  }

  @Test
  void sourceKindCorrectionInvalidatesManualSplitEvenWhenNativeAmountIsUnchanged() {
    UUID cash = account("CHECKING", "USD", "1000");
    UUID tx = transaction(cash, "-100", "USD", "EXPENSE", "groceries");
    extras.edit(
        tx,
        "Keep note",
        List.of("keep"),
        List.of(split("-80", "savings", "TRANSFER"), split("-20", "groceries", "EXPENSE")),
        null);
    var before = db.queryForMap("select * from ledger_transaction where id=?", tx);
    int revisions = count("ledger_edit_revision");

    // Only the source classification changes; amount, status, date and category stay identical.
    ledger.upsert(
        cash,
        (String) before.get("source"),
        entry(
            (String) before.get("external_id"),
            ((java.sql.Date) before.get("booked_on")).toLocalDate(),
            ((BigDecimal) before.get("amount")).toPlainString(),
            (String) before.get("currency"),
            "TRANSFER",
            (String) before.get("status"),
            (String) before.get("category_id")),
        null);

    assertTrue(
        rows(extras.details(tx), "splits").isEmpty(),
        "A source kind correction must invalidate manual splits even if their total still matches");
    var after = db.queryForMap("select * from ledger_transaction where id=?", tx);
    decimal("-100", after.get("amount"));
    assertEquals(before.get("booked_on"), after.get("booked_on"));
    assertEquals(before.get("status"), after.get("status"));
    assertEquals("TRANSFER", after.get("kind"));
    assertEquals("TRANSFER", after.get("original_kind"));
    assertEquals(true, after.get("needs_review"));
    assertEquals("Keep note", extras.details(tx).get("notes"));
    assertEquals(List.of("keep"), extras.details(tx).get("tags"));
    assertEquals(revisions + 1, count("ledger_edit_revision"));
    assertEquals(
        1,
        db.queryForObject(
            "select count(*) from ledger_edit_revision where transaction_id=?"
                + " and reason='SOURCE_CORRECTION' and jsonb_array_length(payload->'splits')=2",
            Integer.class,
            tx),
        "Archive the invalidated split components before clearing them");
    assertEquals(2, count("raw_transaction_revision"));
    decimal("0", reporting.dashboard().get("spending"));
    decimal("0", reporting.dashboard().get("income"));
    decimal(
        "1000",
        db.queryForObject("select balance from account where id=?", BigDecimal.class, cash));
  }

  @Test
  void unchangedSourceRevisionPreservesValidSplit() {
    UUID tx =
        transaction(account("CHECKING", "USD", "1000"), "-100", "USD", "EXPENSE", "groceries");
    extras.edit(
        tx,
        null,
        List.of(),
        List.of(split("-80", "savings", "TRANSFER"), split("-20", "groceries", "EXPENSE")),
        null);
    var before = extras.details(tx);
    correct(tx, "-100", "POSTED");
    assertEquals(
        before,
        extras.details(tx),
        "Repeated unchanged provider records must preserve manual components");
    assertEquals(2, count("raw_transaction_revision"));
  }

  @Test
  void correctingEitherTransferSideUnlinksBothAndRestoresOriginalKinds() {
    UUID out =
        transaction(account("CHECKING", "USD", "1000"), "-100", "USD", "EXPENSE", "uncategorized");
    UUID in = transaction(account("SAVINGS", "EUR", "100"), "90", "EUR", "INCOME", "uncategorized");
    extras.transfer(out, in, "0.9");
    correct(in, "85", "POSTED");
    assertNull(extras.details(out).get("transferWith"));
    assertNull(extras.details(in).get("transferWith"));
    assertEquals(0, count("explicit_transfer"));
    assertEquals(
        "EXPENSE",
        db.queryForObject("select kind from ledger_transaction where id=?", String.class, out));
    assertEquals(
        "INCOME",
        db.queryForObject("select kind from ledger_transaction where id=?", String.class, in));
    assertEquals(
        2,
        db.queryForObject(
            "select count(*) from ledger_transaction where needs_review", Integer.class));
    assertTrue(count("ledger_edit_revision") > 0, "Keep evidence of the actual transfer link");
  }

  @Test
  void expenseCorrectionInvalidatesReimbursementsInsteadOfOverRefunding() {
    UUID cash = account("CHECKING", "USD", "1000");
    UUID expense = transaction(cash, "-100", "USD", "EXPENSE", "groceries");
    UUID refund = transaction(cash, "80", "USD", "INCOME", "uncategorized");
    extras.edit(refund, "Keep", List.of(), List.of(), expense);
    correct(expense, "-50", "POSTED");
    assertNull(extras.details(refund).get("reimbursementOf"));
    assertEquals(0, count("reimbursement_link"));
    assertEquals(
        true,
        db.queryForObject(
            "select needs_review from ledger_transaction where id=?", Boolean.class, refund));
    assertTrue(
        count("ledger_edit_revision") > 1, "Archive the invalidated reimbursement relationship");
    decimal("50", reporting.dashboard().get("spending"));
    decimal("80", reporting.dashboard().get("income"));
  }

  @Test
  void removingPairedSourceRecordUnlinksSurvivingSide() {
    UUID out =
        transaction(account("CHECKING", "USD", "1000"), "-100", "USD", "EXPENSE", "uncategorized");
    UUID in = transaction(account("SAVINGS", "EUR", "100"), "90", "EUR", "INCOME", "uncategorized");
    extras.transfer(out, in, null);
    var tx =
        db.queryForMap(
            "select account_id,source,external_id from ledger_transaction where id=?", in);
    ledger.remove(
        (UUID) tx.get("account_id"), (String) tx.get("source"), (String) tx.get("external_id"));
    assertEquals(0, count("explicit_transfer"));
    assertNull(extras.details(out).get("transferWith"));
    assertEquals(
        "EXPENSE",
        db.queryForObject("select kind from ledger_transaction where id=?", String.class, out));
    assertEquals(
        "REMOVED",
        db.queryForObject("select status from ledger_transaction where id=?", String.class, in));
    decimal("100", reporting.dashboard().get("spending"));
    assertEquals(2, count("raw_transaction_revision"));
  }

  @Test
  void monthlyRolloverCarriesSignedSurplusAndDeficitAndStopsAtGaps() {
    UUID cash = account("CHECKING", "USD", "1000");
    transaction(cash, LocalDate.of(2026, 1, 5), "-130", "USD", "EXPENSE", "POSTED", "groceries");
    transaction(cash, LocalDate.of(2026, 2, 5), "-40", "USD", "EXPENSE", "POSTED", "groceries");
    transaction(cash, LocalDate.of(2026, 2, 7), "10", "USD", "REFUND", "POSTED", "groceries");
    planning.saveBudget("groceries", "USD", "MONTHLY", "2026-01", "100", true);
    planning.saveBudget("groceries", "USD", "MONTHLY", "2026-02", "100", true);
    planning.saveBudget("groceries", "USD", "MONTHLY", "2026-03", "100", true);
    decimal("-30", budget("2026-02", "MONTHLY", "groceries", "USD").get("rollover"));
    decimal("70", budget("2026-02", "MONTHLY", "groceries", "USD").get("available"));
    decimal("30", budget("2026-02", "MONTHLY", "groceries", "USD").get("spent"));
    decimal("40", budget("2026-03", "MONTHLY", "groceries", "USD").get("rollover"));
    decimal("140", budget("2026-03", "MONTHLY", "groceries", "USD").get("remaining"));
    planning.saveBudget("groceries", "USD", "MONTHLY", "2026-05", "100", true);
    decimal("0", budget("2026-05", "MONTHLY", "groceries", "USD").get("rollover"));
    planning.saveBudget("groceries", "USD", "MONTHLY", "2026-02", "100", false);
    decimal("70", budget("2026-02", "MONTHLY", "groceries", "USD").get("remaining"));
    decimal("0", budget("2026-03", "MONTHLY", "groceries", "USD").get("rollover"));
  }

  @Test
  void editingBudgetPreservesIdentityAndRecalculatesSignedContiguousCarry() {
    UUID account = account("CHECKING", "USD", "1000");
    transaction(
        account, LocalDate.of(2026, 1, 10), "-130", "USD", "EXPENSE", "POSTED", "groceries");
    transaction(account, LocalDate.of(2026, 2, 10), "-30", "USD", "EXPENSE", "POSTED", "groceries");
    planning.saveBudget("groceries", "USD", "MONTHLY", "2026-01", "100", true);
    planning.saveBudget("groceries", "USD", "MONTHLY", "2026-02", "100", false);
    planning.saveBudget("groceries", "USD", "MONTHLY", "2026-03", "100", true);
    UUID id = (UUID) budget("2026-02", "MONTHLY", "groceries", "USD").get("id");
    decimal("0", budget("2026-03", "MONTHLY", "groceries", "USD").get("rollover"));
    planning.updateBudget(id, "100", true);
    decimal("-30", budget("2026-02", "MONTHLY", "groceries", "USD").get("rollover"));
    decimal("40", budget("2026-03", "MONTHLY", "groceries", "USD").get("rollover"));
    planning.updateBudget(id, "120.00000001", true);
    decimal("60.00000001", budget("2026-03", "MONTHLY", "groceries", "USD").get("rollover"));
    assertEquals(id, budget("2026-02", "MONTHLY", "groceries", "USD").get("id"));
    assertEquals(3, count("budget"));
    assertEquals(
        "2026-02-01",
        db.queryForObject("select period_start::text from budget where id=?", String.class, id));
    assertEquals(
        "1000.00000000",
        db.queryForObject("select balance::text from account where id=?", String.class, account));
    assertThrows(IllegalArgumentException.class, () -> planning.updateBudget(id, "-1", true));
    planning.saveBudget("groceries", "USD", "ANNUAL", "2026", "1000", false);
    UUID annual = (UUID) budget("2026", "ANNUAL", "groceries", "USD").get("id");
    assertThrows(IllegalArgumentException.class, () -> planning.updateBudget(annual, "900", true));
    decimal("1000", budget("2026", "ANNUAL", "groceries", "USD").get("planned"));
  }

  @Test
  void emptyBudgetHistoryHasOnlyUsdButActualLegacyCurrencyIsRetained() {
    var history = rows(planning.budgets("2026-07", "MONTHLY"), "history");
    assertEquals(6, history.size());
    assertTrue(history.stream().allMatch(row -> "USD".equals(row.get("currency"))));
    planning.saveBudget("groceries", "EUR", "MONTHLY", "2026-06", "10", false);
    history = rows(planning.budgets("2026-07", "MONTHLY"), "history");
    assertEquals(1, history.stream().filter(row -> "EUR".equals(row.get("currency"))).count());
    assertEquals(
        "2026-06",
        history.stream()
            .filter(row -> "EUR".equals(row.get("currency")))
            .findFirst()
            .orElseThrow()
            .get("period"));
  }

  @Test
  void annualBudgetsAndHistoryStayNativeAndExcludePendingRemovedDuplicatesAndTransfers() {
    UUID usd = account("CHECKING", "USD", "1000"), eur = account("CHECKING", "EUR", "1000");
    LocalDate january = LocalDate.of(2026, 1, 10), february = LocalDate.of(2026, 2, 10);
    UUID original = transaction(usd, january, "-100", "USD", "EXPENSE", "POSTED", "groceries");
    transaction(usd, february, "-40", "USD", "EXPENSE", "POSTED", "groceries");
    transaction(usd, february, "20", "USD", "REFUND", "POSTED", "groceries");
    transaction(usd, february, "-999", "USD", "EXPENSE", "PENDING", "groceries");
    transaction(usd, february, "-888", "USD", "EXPENSE", "REMOVED", "groceries");
    transaction(usd, february, "-777", "USD", "TRANSFER", "POSTED", "groceries");
    UUID duplicate = transaction(usd, january, "-100", "USD", "EXPENSE", "POSTED", "groceries");
    db.update("update ledger_transaction set duplicate_of=? where id=?", original, duplicate);
    transaction(eur, january, "-70", "EUR", "EXPENSE", "POSTED", "groceries");
    transaction(usd, february, "-15", "USD", "EXPENSE", "POSTED", "shopping");
    planning.saveBudget("groceries", "USD", "ANNUAL", "2026", "1000", false);
    decimal("120", budget("2026", "ANNUAL", "groceries", "USD").get("spent"));
    decimal("880", budget("2026", "ANNUAL", "groceries", "USD").get("remaining"));
    assertThrows(
        IllegalArgumentException.class,
        () -> planning.saveBudget("groceries", "USD", "ANNUAL", "2026", "1000", true));
    var result = planning.budgets("2026", "ANNUAL");
    decimal(
        "135",
        rows(result, "history").stream()
            .filter(r -> "2026".equals(r.get("period")) && "USD".equals(r.get("currency")))
            .findFirst()
            .orElseThrow()
            .get("spent"));
    decimal(
        "70",
        rows(result, "unbudgeted").stream()
            .filter(r -> "groceries".equals(r.get("category")) && "EUR".equals(r.get("currency")))
            .findFirst()
            .orElseThrow()
            .get("spent"));
    decimal(
        "15",
        rows(result, "unbudgeted").stream()
            .filter(r -> "shopping".equals(r.get("category")))
            .findFirst()
            .orElseThrow()
            .get("spent"));
    assertEquals(0, count("exchange_rate"));
  }

  @Test
  void allocationsReplacePriorAmountWithoutDoubleCountingAndFlagLaterShortfalls() {
    UUID cash = account("SAVINGS", "USD", "100");
    UUID first = planning.createGoal("Emergency", "200", "USD", today().plusMonths(6));
    UUID second = planning.createGoal("Travel", "100", "USD", today().plusMonths(6));
    planning.allocate(first, cash, "60");
    planning.allocate(first, cash, "70");
    planning.allocate(second, cash, "30");
    assertEquals(2, count("goal_allocation"));
    decimal("70", goal(first).get("allocated"));
    decimal("30", goal(second).get("allocated"));
    assertThrows(
        IllegalArgumentException.class, () -> planning.allocate(second, cash, "30.00000001"));
    decimal("30", goal(second).get("allocated"));
    assertEquals(false, goal(first).get("fundingShortfall"));
    accounts.updateBalance(cash, new AccountService.BalanceUpdate("80", Instant.now()));
    assertEquals(true, goal(first).get("fundingShortfall"));
    assertEquals(true, goal(second).get("fundingShortfall"));
    decimal("70", goal(first).get("allocated"));
    accounts.archive(cash, true);
    assertThrows(IllegalArgumentException.class, () -> planning.allocate(first, cash, "10"));
  }

  @Test
  void updatingGoalPreservesFundingAndRejectsCurrencyChangeAtomically() {
    UUID savings = account("SAVINGS", "USD", "100");
    UUID checking = account("CHECKING", "USD", "200");
    UUID id = planning.createGoal("Emergency", "250", "USD", today().plusMonths(3));
    planning.allocate(id, savings, "60");
    planning.allocate(id, checking, "40");
    var allocations = db.queryForList("select * from goal_allocation order by id");
    var balances = db.queryForList("select * from account order by id");
    var observations = db.queryForList("select * from balance_snapshot order by id");
    LocalDate revisedDate = today().plusMonths(9);

    planning.updateGoal(id, "House deposit", "500.12345678", "USD", revisedDate);

    var updated = goal(id);
    assertEquals("House deposit", updated.get("name"));
    decimal("500.12345678", updated.get("target"));
    assertEquals("USD", updated.get("currency"));
    assertEquals(revisedDate.toString(), updated.get("targetDate"));
    decimal("100", updated.get("allocated"));
    assertEquals(allocations, db.queryForList("select * from goal_allocation order by id"));
    assertEquals(balances, db.queryForList("select * from account order by id"));
    assertEquals(observations, db.queryForList("select * from balance_snapshot order by id"));
    var persisted = db.queryForMap("select * from savings_goal where id=?", id);

    assertThrows(
        IllegalArgumentException.class,
        () -> planning.updateGoal(id, "Must not persist", "999", "EUR", revisedDate.plusMonths(1)));

    assertEquals(persisted, db.queryForMap("select * from savings_goal where id=?", id));
    assertEquals(
        updated, goal(id), "Rejected currency changes must leave the entire goal unchanged");
    assertEquals(allocations, db.queryForList("select * from goal_allocation order by id"));
    assertEquals(balances, db.queryForList("select * from account order by id"));
    assertEquals(observations, db.queryForList("select * from balance_snapshot order by id"));
  }

  @Test
  void allocationsRejectWrongCurrencyLiabilitiesInvestmentsAndNonpositiveAmounts() {
    UUID goal = planning.createGoal("Goal", "100", "USD", today().plusMonths(1));
    for (UUID account :
        List.of(
            account("SAVINGS", "EUR", "100"),
            account("CREDIT_CARD", "USD", "100"),
            account("BROKERAGE", "USD", "100"))) {
      assertThrows(IllegalArgumentException.class, () -> planning.allocate(goal, account, "10"));
    }
    UUID cash = account("CHECKING", "USD", "100");
    assertThrows(IllegalArgumentException.class, () -> planning.allocate(goal, cash, "0"));
    assertThrows(IllegalArgumentException.class, () -> planning.allocate(goal, cash, "-1"));
    assertEquals(0, count("goal_allocation"));
  }

  @Test
  void concurrentGoalsCannotAllocateTheSameFundsTwice() throws Exception {
    UUID cash = account("SAVINGS", "USD", "100");
    UUID first = planning.createGoal("First", "100", "USD", today().plusMonths(1));
    UUID second = planning.createGoal("Second", "100", "USD", today().plusMonths(1));
    CountDownLatch ready = new CountDownLatch(2), start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      List<Future<Boolean>> results = new ArrayList<>();
      for (UUID id : List.of(first, second))
        results.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(10, TimeUnit.SECONDS))
                    throw new AssertionError("Allocation start timed out");
                  try {
                    planning.allocate(id, cash, "60");
                    return true;
                  } catch (IllegalArgumentException expectedInsufficientFunds) {
                    return false;
                  }
                }));
      try {
        assertTrue(ready.await(10, TimeUnit.SECONDS), "Both allocation workers must be ready");
      } finally {
        start.countDown();
      }
      int successes = 0;
      try {
        for (var result : results) if (result.get(20, TimeUnit.SECONDS)) successes++;
        assertEquals(1, successes, "Exactly one competing allocation can consume these funds");
      } finally {
        for (var result : results) result.cancel(true);
        executor.shutdownNow();
      }
    }
    assertEquals(1, count("goal_allocation"));
    decimal("60", db.queryForObject("select sum(amount) from goal_allocation", BigDecimal.class));
    decimal(
        "100", db.queryForObject("select balance from account where id=?", BigDecimal.class, cash));
  }

  @Test
  void debtDetailsUseLiabilityBalancesForUtilizationAndPreserveBalanceHistory() {
    UUID card = account("CREDIT_CARD", "USD", "250");
    planning.debt(card, "19.99", "25", 15, "1000");
    accounts.updateBalance(card, new AccountService.BalanceUpdate("200", Instant.now()));
    var debt =
        planning.debts().stream()
            .filter(d -> card.equals(d.get("accountId")))
            .findFirst()
            .orElseThrow();
    decimal("200", debt.get("balance"));
    decimal("19.99", debt.get("apr"));
    decimal("25", debt.get("minimumPayment"));
    decimal("1000", debt.get("creditLimit"));
    decimal("20", debt.get("utilization"));
    assertEquals(15, debt.get("dueDay"));
    assertEquals(2, rows(debt, "history").size());
    planning.debt(card, "0", "10", 1, null);
    assertEquals(1, count("debt_details"));
    assertNull(planning.debts().getFirst().get("utilization"));
    UUID asset = account("CHECKING", "USD", "100");
    assertThrows(IllegalArgumentException.class, () -> planning.debt(asset, "10", "5", 1, null));
    rejectsInvalidDebt(() -> planning.debt(card, "-1", "10", 1, null));
    rejectsInvalidDebt(() -> planning.debt(card, "1", "-10", 1, null));
    rejectsInvalidDebt(() -> planning.debt(card, "1", "10", 32, null));
    rejectsInvalidDebt(() -> planning.debt(card, "1", "10", 1, "0"));
    decimal("0", planning.debts().getFirst().get("apr"));
    accounts.archive(card, true);
    assertTrue(planning.debts().isEmpty());
    assertEquals(
        2,
        db.queryForObject(
            "select count(*) from balance_snapshot where account_id=?", Integer.class, card),
        "Archiving must preserve liability observations");
  }

  @Test
  void balanceCsvIsIdempotentAndNeverAddsTransactionsToObservedBalances() throws Exception {
    UUID cash = account("CHECKING", "USD", "1000");
    // Make these historical CSV observations newer than the account's authoritative observation.
    db.update(
        "update account set balance_as_of=? where id=?",
        java.sql.Timestamp.from(Instant.parse("2025-01-01T00:00:00Z")),
        cash);
    byte[] csv =
        "date,balance,currency\n2026-01-10,900,USD\n2026-02-10,800.12345678,USD\n"
            .getBytes(StandardCharsets.UTF_8);
    assertEquals(2, imports.importBalances(cash, csv, null).inserted());
    assertTrue(imports.importBalances(cash, csv, null).alreadyImported());
    assertEquals(1, count("import_batch"));
    decimal(
        "800.12345678",
        db.queryForObject("select balance from account where id=?", BigDecimal.class, cash));
    assertEquals(
        "CSV",
        db.queryForObject("select balance_source from account where id=?", String.class, cash));
    transaction(cash, "-50", "USD", "EXPENSE", "groceries");
    decimal(
        "800.12345678",
        db.queryForObject("select balance from account where id=?", BigDecimal.class, cash));
    byte[] older = "date,balance,currency\n2026-01-09,999,USD\n".getBytes(StandardCharsets.UTF_8);
    imports.importBalances(cash, older, null);
    decimal(
        "800.12345678",
        db.queryForObject("select balance from account where id=?", BigDecimal.class, cash));
  }

  @Test
  void mappedBalanceCsvAndConflictingBatchAreAtomic() throws Exception {
    UUID cash = account("CHECKING", "EUR", "1000");
    var mapping =
        new MappedImportService.BalanceMapping(
            "Buchungstag", "Saldo", "Waehrung", MappedImportService.DateFormat.DE, ";");
    byte[] csv =
        "Buchungstag;Saldo;Waehrung\n10.01.2026;900.12345678;EUR\n"
            .getBytes(StandardCharsets.UTF_8);
    imports.importBalances(cash, csv, mapping);
    int snapshots = count("balance_snapshot");
    byte[] conflict =
        ("Buchungstag;Saldo;Waehrung\n09.01.2026;950;EUR\n" + "10.01.2026;901;EUR\n")
            .getBytes(StandardCharsets.UTF_8);
    assertThrows(
        IllegalArgumentException.class, () -> imports.importBalances(cash, conflict, mapping));
    assertEquals(
        snapshots, count("balance_snapshot"), "Earlier rows in a failed batch must roll back");
    assertEquals(1, count("import_batch"));
    byte[] wrongCurrency =
        "Buchungstag;Saldo;Waehrung\n11.01.2026;900;USD\n".getBytes(StandardCharsets.UTF_8);
    assertThrows(
        IllegalArgumentException.class, () -> imports.importBalances(cash, wrongCurrency, mapping));
    decimal(
        "1000",
        db.queryForObject("select balance from account where id=?", BigDecimal.class, cash));
    assertEquals(0, count("ledger_transaction"));
  }

  @Test
  void customTransactionMappingPreservesNativePrecisionAndStableSourceIdentity() throws Exception {
    UUID cash = account("CHECKING", "USD", "1000");
    var mapping =
        new MappedImportService.TransactionMapping(
            "Reference",
            "Date",
            "Memo",
            "Debit",
            "Currency",
            null,
            "",
            "",
            "EXPENSE",
            MappedImportService.DateFormat.US,
            ";",
            true);
    byte[] csv =
        "Reference;Date;Memo;Debit;Currency\nbank-1;01/10/2026;REWE;12.12345678;USD\n"
            .getBytes(StandardCharsets.UTF_8);
    assertEquals(1, imports.importTransactions(cash, csv, mapping).inserted());
    assertTrue(imports.importTransactions(cash, csv, mapping).alreadyImported());
    assertEquals(1, count("ledger_transaction"));
    assertEquals(1, count("raw_transaction_revision"));
    decimal(
        "-12.12345678",
        db.queryForObject("select amount from ledger_transaction", BigDecimal.class));
    assertEquals(
        "groceries", db.queryForObject("select category_id from ledger_transaction", String.class));
    decimal(
        "1000",
        db.queryForObject("select balance from account where id=?", BigDecimal.class, cash));
  }

  private void recurringPayments(
      UUID account, String merchant, LocalDate last, int months, String amount) {
    for (int i = 0; i < 3; i++)
      ledger.upsert(
          account,
          "MANUAL",
          new FinancialProvider.Entry(
              "manual",
              UUID.randomUUID().toString(),
              null,
              last.minusMonths((long) i * months),
              merchant,
              new BigDecimal(amount),
              "USD",
              "POSTED",
              "EXPENSE",
              "uncategorized",
              "{}"),
          null);
  }

  @Test
  void recurringRecencyIsCadenceAwareAndDismissalEndingRetainHistory() {
    UUID account = account("CHECKING", "USD", "1000");
    LocalDate now = LocalDate.now(ZoneOffset.UTC);
    recurringPayments(account, "Recent monthly", now, 1, "-12");
    recurringPayments(account, "Old monthly", now.minusDays(76), 1, "-12");
    recurringPayments(account, "Annual renewal", now.minusMonths(13), 12, "-120");
    recurringPayments(account, "Future monthly", now.plusMonths(1), 1, "-12");
    assertEquals(2, recurring.detect());
    var rows = recurring.list();
    assertEquals(2, rows.size());
    var monthly =
        rows.stream()
            .filter(r -> r.merchant().equalsIgnoreCase("Recent monthly"))
            .findFirst()
            .orElseThrow();
    var annual =
        rows.stream()
            .filter(r -> r.merchant().equalsIgnoreCase("Annual renewal"))
            .findFirst()
            .orElseThrow();
    assertEquals("RECENT", annual.activity());
    assertEquals(425, annual.recencyDays());
    recurring.review(monthly.id(), "DISMISS");
    recurring.review(annual.id(), "DISMISS");
    assertEquals(0, recurring.detect());
    assertEquals(2, recurring.list().size());
    assertTrue(recurring.list().stream().allMatch(r -> r.status().equals("DISMISSED")));
    assertEquals(12, count("ledger_transaction"));
    assertEquals(6, count("recurring_price_history"));
    db.update("update ledger_transaction set status='REMOVED' where merchant='recent monthly'");
    var dismissed =
        recurring.list().stream()
            .filter(r -> r.id().equals(monthly.id()))
            .findFirst()
            .orElseThrow();
    assertNull(dismissed.lastObservedOn());
    assertEquals(3, dismissed.priceHistory().size());
    assertEquals("DISMISSED", dismissed.status());
    db.update("update recurring_item set status='ACTIVE' where id=?", annual.id());
    recurring.review(annual.id(), "END");
    recurring.detect();
    assertEquals(
        "CANCELED",
        recurring.list().stream()
            .filter(r -> r.id().equals(annual.id()))
            .findFirst()
            .orElseThrow()
            .status());
    assertThrows(IllegalArgumentException.class, () -> recurring.review(annual.id(), "DISMISS"));
  }

  @Test
  void recurringUsesSplitExpenseComponentsAndUncategorizedCountCoversAllPagesAndSplits() {
    UUID account = account("CHECKING", "USD", "1000");
    recurringPayments(account, "Loan interest", LocalDate.now(ZoneOffset.UTC), 1, "-100");
    for (var row : db.queryForList("select id from ledger_transaction")) {
      extras.edit(
          (UUID) row.get("id"),
          null,
          List.of(),
          List.of(
              split("-75", "debt-payments", "TRANSFER"), split("-25", "uncategorized", "EXPENSE")),
          null);
    }
    assertEquals(3L, api.uncategorizedCount().get("count"));
    recurring.detect();
    decimal("25", recurring.list().getFirst().amount());
    assertTrue(
        recurring.list().getFirst().priceHistory().stream()
            .allMatch(p -> new BigDecimal(p.amount()).compareTo(new BigDecimal("25")) == 0));
    for (int i = 0; i < 105; i++) transaction(account, "-1", "USD", "EXPENSE", "uncategorized");
    assertEquals(108L, api.uncategorizedCount().get("count"));
    db.update(
        "update ledger_transaction set status='REMOVED' where id=(select id from ledger_transaction"
            + " order by id limit 1)");
    assertEquals(107L, api.uncategorizedCount().get("count"));
  }
}
