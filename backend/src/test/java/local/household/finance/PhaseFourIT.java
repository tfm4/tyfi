package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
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
class PhaseFourIT {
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
  @Autowired AdvancedService advanced;
  @Autowired AdvancedController controller;
  @Autowired ApiController api;

  @BeforeEach
  void clean() {
    api.deleteData(new ApiController.DeleteData("DELETE ALL FINANCIAL DATA"));
  }

  UUID account(String type, String currency, String balance) {
    return accounts.create(
        new AccountService.CreateAccount(
            "Phase4 " + UUID.randomUUID(), "Synthetic", type, currency, "Joint", balance, true));
  }

  UUID purchase(
      UUID a, String merchant, String amount, LocalDate date, String kind, String status) {
    UUID id = UUID.randomUUID();
    db.update(
        "insert into"
            + " ledger_transaction(id,account_id,source,external_id,booked_on,description,merchant,amount,currency,status,kind,original_kind,category_id)"
            + " values(?,?,'MANUAL',?,?,?, ?,?,'USD',?,?,?,'groceries')",
        id,
        a,
        id.toString(),
        date,
        merchant,
        merchant,
        new BigDecimal(amount),
        status,
        kind,
        kind);
    return id;
  }

  @Test
  void reportUsesNativeEffectiveLedgerAndExactSurplus() {
    UUID a = account("CHECKING", "USD", "1000");
    LocalDate d = LocalDate.now();
    purchase(a, "Grocer", "-100", d, "EXPENSE", "POSTED");
    purchase(a, "Refund", "10", d, "REFUND", "POSTED");
    purchase(a, "Salary", "1000", d, "INCOME", "POSTED");
    purchase(a, "Transfer", "-500", d, "TRANSFER", "POSTED");
    purchase(a, "Pending", "-100", d, "EXPENSE", "PENDING");
    var r = advanced.report(d, d, "USD", null);
    var totals = (Map<?, ?>) r.get("totals");
    assertEquals(0, new BigDecimal("90").compareTo((BigDecimal) totals.get("spending")));
    assertEquals(0, new BigDecimal("910").compareTo((BigDecimal) totals.get("surplus")));
    assertTrue(((List<?>) advanced.report(d, d, "EUR", null).get("monthly")).isEmpty());
  }

  @Test
  void forecastIncludesOnlySelectedCashAccountsAndConfirmedBills() {
    UUID cash = account("CHECKING", "USD", "1000"), card = account("CREDIT_CARD", "USD", "100");
    LocalDate next = LocalDate.now().plusDays(1);
    db.update(
        "insert into"
            + " recurring_item(id,merchant,merchant_key,account_id,amount,currency,frequency,next_date,status,is_subscription)"
            + " values(?,'Rent','rent',?,200,'USD','MONTHLY',?,'ACTIVE',false)",
        UUID.randomUUID(),
        cash,
        next);
    db.update(
        "insert into"
            + " recurring_item(id,merchant,merchant_key,account_id,amount,currency,frequency,next_date,status,is_subscription)"
            + " values(?,'Card purchase','card',?,100,'USD','MONTHLY',?,'ACTIVE',false)",
        UUID.randomUUID(),
        card,
        next);
    advanced.plan(UUID.randomUUID(), cash, "Salary", "500", ForecastMath.Cadence.ONCE, next, true);
    var before = db.queryForList("select balance from account order by id");
    var r = advanced.forecast("USD", 2, List.of(cash));
    assertEquals("1300", ((ForecastMath.Result) r.get("projection")).closingBalance());
    assertEquals(1, r.get("excludedConfirmedBills"));
    assertEquals(before, db.queryForList("select balance from account order by id"));
    assertEquals(0, db.queryForObject("select count(*) from ledger_transaction", Integer.class));
  }

  @Test
  void forecastRejectsCurrenciesDebtAccountsAndZeroPlanAmounts() {
    UUID cash = account("CHECKING", "EUR", "10"), card = account("CREDIT_CARD", "USD", "10");
    assertThrows(IllegalArgumentException.class, () -> advanced.forecast("USD", 30, List.of(cash)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            advanced.plan(
                UUID.randomUUID(),
                card,
                "Card",
                "1",
                ForecastMath.Cadence.ONCE,
                LocalDate.now(),
                true));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            advanced.plan(
                UUID.randomUUID(),
                cash,
                "Zero",
                "0",
                ForecastMath.Cadence.ONCE,
                LocalDate.now(),
                true));
  }

  @Test
  void anomaliesAreExplainableAndFinancialChangesReopenReviews() {
    UUID cash = account("CHECKING", "USD", "1000");
    LocalDate d = LocalDate.now();
    for (int i = 1; i <= 3; i++)
      purchase(cash, "Grocer", "-10", d.minusDays(i * 10), "EXPENSE", "POSTED");
    UUID big = purchase(cash, "Grocer", "-100", d, "EXPENSE", "POSTED");
    var alerts = (List<Map<String, Object>>) advanced.anomalies("USD", false).get("alerts");
    assertEquals(1, alerts.size());
    assertEquals(big, alerts.getFirst().get("id"));
    advanced.review(big, alerts.getFirst().get("signature").toString());
    assertEquals(0, ((List<?>) advanced.anomalies("USD", false).get("alerts")).size());
    db.update("update ledger_transaction set amount=-120 where id=?", big);
    assertEquals(1, ((List<?>) advanced.anomalies("USD", false).get("alerts")).size());
  }

  @Test
  void savedReportsExportsDeletionAndCsvTextProtection() throws Exception {
    UUID cash = account("CHECKING", "USD", "10");
    LocalDate d = LocalDate.now();
    purchase(cash, "=HYPERLINK(1)", "-10", d, "EXPENSE", "POSTED");
    advanced.saveReport("Monthly", d, d, "USD", cash);
    assertEquals(1, advanced.saved().size());
    assertTrue(controller.csv(d, d, "USD", cash).getBody().contains("'=HYPERLINK(1)"));
    var exported = api.export();
    assertEquals(5, exported.get("schemaVersion"));
    assertTrue(exported.containsKey("forecast_plan"));
    api.deleteData(new ApiController.DeleteData("DELETE ALL FINANCIAL DATA"));
    assertTrue(advanced.saved().isEmpty());
  }
}
