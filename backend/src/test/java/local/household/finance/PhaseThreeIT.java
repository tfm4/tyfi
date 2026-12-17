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
class PhaseThreeIT {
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
  @Autowired InvestmentService investments;
  @Autowired InvestmentController controller;
  @Autowired WorkspaceController workspace;
  @Autowired ApiController api;

  @BeforeEach
  void clean() {
    api.deleteData(new ApiController.DeleteData("DELETE ALL FINANCIAL DATA"));
    db.update("delete from workspace_preference");
  }

  UUID account(String type, String currency, String balance) {
    return accounts.create(
        new AccountService.CreateAccount(
            "Investment test " + UUID.randomUUID(),
            "Synthetic institution",
            type,
            currency,
            "Joint",
            balance,
            true));
  }

  InvestmentService.Holding holding(String value) {
    return new InvestmentService.Holding("C", "TSP C Fund", "STOCK", "10", value, null);
  }

  InvestmentService.Activity activity(String external, String kind, String amount, LocalDate date) {
    return new InvestmentService.Activity(external, date, kind, amount, "Synthetic " + kind);
  }

  void observation(UUID id, LocalDate date, String amount) {
    db.update(
        "insert into balance_snapshot(id,account_id,amount,as_of,source) values(?,?,?,?,'MANUAL')",
        UUID.randomUUID(),
        id,
        new BigDecimal(amount),
        date.atTime(12, 0).atZone(ZoneId.of("Europe/Berlin")).toOffsetDateTime());
  }

  @Test
  void preferencesPersistWithoutChangingBalancesAndRejectStaleWindows() {
    UUID a = account("TSP", "USD", "1234.56789012");
    var before = db.queryForList("select * from account");
    var p = workspace.get();
    assertEquals("dark", p.theme());
    var saved =
        workspace.save(
            new WorkspaceController.Preferences(
                p.revision(), true, List.of(), List.of("recent", "netWorth"), "dark"));
    assertEquals("dark", workspace.get().theme());
    assertEquals(List.of(), workspace.get().features());
    assertEquals(List.of("recent", "netWorth"), saved.widgets());
    assertEquals(before, db.queryForList("select * from account"));
    assertThrows(
        org.springframework.web.server.ResponseStatusException.class, () -> workspace.save(p));
    var legacy =
        workspace.save(
            new WorkspaceController.Preferences(
                saved.revision(), true, List.of(), List.of("recent")));
    assertEquals("dark", legacy.theme());
    api.deleteData(new ApiController.DeleteData("DELETE ALL FINANCIAL DATA"));
    assertEquals("dark", workspace.get().theme());
  }

  @Test
  void preferencesRejectUnknownDuplicateAndNullFeatures() {
    var p = workspace.get();
    assertThrows(
        IllegalArgumentException.class,
        () ->
            workspace.save(
                new WorkspaceController.Preferences(
                    p.revision(), true, List.of(), List.of(), "unsupported")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            workspace.save(
                new WorkspaceController.Preferences(
                    p.revision(), true, List.of("unknown"), List.of())));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            workspace.save(
                new WorkspaceController.Preferences(
                    p.revision(), true, List.of("debt", "debt"), List.of())));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            workspace.save(
                new WorkspaceController.Preferences(p.revision(), true, null, List.of())));
  }

  @Test
  void holdingsAreDatedIdempotentAndNeverDoubleCountAssets() {
    UUID a = account("TSP", "USD", "1000");
    var h = holding("1000");
    UUID set = investments.holdings(a, LocalDate.now(), List.of(h), "MANUAL", false);
    assertEquals(set, investments.holdings(a, LocalDate.now(), List.of(h), "MANUAL", false));
    assertEquals(1, db.queryForObject("select count(*) from investment_holding", Integer.class));
    assertEquals(
        0,
        new BigDecimal("1000")
            .compareTo(
                db.queryForObject("select balance from account where id=?", BigDecimal.class, a)));
    assertEquals(
        0,
        BigDecimal.ZERO.compareTo((BigDecimal) investments.overview(a).get("holdingsDifference")));
    assertEquals(1, db.queryForObject("select count(*) from holding_revision", Integer.class));
  }

  @Test
  void correctionsPreserveHoldingRevisionsAndRejectImplicitOverwrite() {
    UUID a = account("BROKERAGE", "EUR", "200");
    investments.holdings(a, LocalDate.now(), List.of(holding("200")), "CSV", false);
    assertThrows(
        IllegalArgumentException.class,
        () -> investments.holdings(a, LocalDate.now(), List.of(holding("250")), "CSV", false));
    investments.holdings(a, LocalDate.now(), List.of(holding("250")), "MANUAL", true);
    assertEquals(2, db.queryForObject("select count(*) from holding_revision", Integer.class));
    assertEquals("EUR", investments.overview(a).get("currency"));
    assertEquals(
        0,
        new BigDecimal("50")
            .compareTo((BigDecimal) investments.overview(a).get("holdingsDifference")));
  }

  @Test
  void holdingsRejectNonInvestmentAccountsDuplicatesAndInvalidRowsAtomically() {
    UUID cash = account("CHECKING", "USD", "1000"), a = account("TSP", "USD", "1000");
    assertThrows(
        IllegalArgumentException.class,
        () -> investments.holdings(cash, LocalDate.now(), List.of(holding("10")), "MANUAL", false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            investments.holdings(
                a, LocalDate.now(), List.of(holding("10"), holding("20")), "MANUAL", false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            investments.holdings(
                a,
                LocalDate.now(),
                List.of(
                    holding("10"),
                    new InvestmentService.Holding("S", "S", "STOCK", "1", "-1", null)),
                "MANUAL",
                false));
    assertEquals(0, db.queryForObject("select count(*) from holding_set", Integer.class));
  }

  @Test
  void activitiesRollbackWholeBatchOnConflictingIdentity() {
    UUID a = account("TSP", "USD", "1000");
    LocalDate d = LocalDate.now();
    investments.activities(a, List.of(activity("a", "CONTRIBUTION", "100", d)), "CSV");
    assertEquals(
        0, investments.activities(a, List.of(activity("a", "CONTRIBUTION", "100.00", d)), "CSV"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            investments.activities(
                a,
                List.of(
                    activity("b", "DIVIDEND", "10", d), activity("a", "CONTRIBUTION", "200", d)),
                "CSV"));
    assertEquals(1, db.queryForObject("select count(*) from investment_activity", Integer.class));
    assertEquals(0, db.queryForObject("select count(*) from ledger_transaction", Integer.class));
  }

  @Test
  void investmentPerformanceRequiresFlowsAndBothDatedObservations() {
    UUID a = account("TSP", "USD", "1550");
    LocalDate start = LocalDate.now().minusDays(30), end = LocalDate.now().minusDays(1);
    assertTrue(investments.performance(a, start, end, false).containsKey("unavailable"));
    assertTrue(investments.performance(a, start, end, true).containsKey("unavailable"));
    observation(a, start, "1000");
    observation(a, end, "1550");
    investments.activities(
        a,
        List.of(
            activity("deposit", "CONTRIBUTION", "500", start.plusDays(10)),
            activity("dividend", "DIVIDEND", "50", start.plusDays(15))),
        "MANUAL");
    var result =
        (InvestmentMath.Performance) investments.performance(a, start, end, true).get("result");
    assertEquals("50", result.gain());
    assertEquals("500", result.externalFlows());
  }

  @Test
  void correctionRemovalAndContributionPlansDoNotMutateBalances() {
    UUID a = account("TSP", "USD", "1000");
    LocalDate d = LocalDate.now();
    investments.activities(a, List.of(activity("c", "CONTRIBUTION", "50", d)), "MANUAL");
    UUID id = db.queryForObject("select id from investment_activity", UUID.class);
    investments.correctActivity(id, activity("c", "CONTRIBUTION", "60", d));
    investments.removeActivity(id);
    assertEquals(
        0,
        db.queryForObject(
            "select count(*) from investment_activity where not removed", Integer.class));
    assertEquals(
        4, db.queryForObject("select count(*) from investment_activity_revision", Integer.class));
    investments.plan(a, "100", "Monthly plan");
    assertEquals(
        0,
        new BigDecimal("1000")
            .compareTo(
                db.queryForObject("select balance from account where id=?", BigDecimal.class, a)));
    assertThrows(IllegalArgumentException.class, () -> investments.plan(a, "-1", "Invalid"));
  }

  @Test
  void csvIsAtomicAndIdempotent() throws Exception {
    UUID a = account("BROKERAGE", "USD", "100");
    String csv =
        "external_id,date,kind,amount,description\nrow1,"
            + LocalDate.now()
            + ",DIVIDEND,10,Dividend\n";
    var file =
        new org.springframework.mock.web.MockMultipartFile(
            "file", "activity.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
    assertEquals(1, controller.csv(a, "activity", null, false, file).get("added"));
    assertEquals(0, controller.csv(a, "activity", null, false, file).get("added"));
  }

  @Test
  void csvRejectsCurrencyConflictsAndDuplicateHeadersWithoutPartialWrites() throws Exception {
    UUID a = account("BROKERAGE", "USD", "100");
    String wrong =
        "external_id,date,kind,amount,description,currency\nwrong,"
            + LocalDate.now()
            + ",DIVIDEND,10,Dividend,EUR\n";
    var bad =
        new org.springframework.mock.web.MockMultipartFile(
            "file", "activity.csv", "text/csv", wrong.getBytes(StandardCharsets.UTF_8));
    assertThrows(
        IllegalArgumentException.class, () -> controller.csv(a, "activity", null, false, bad));
    String duplicate =
        "external_id,date,kind,amount,amount,description\nx,"
            + LocalDate.now()
            + ",DIVIDEND,10,20,Dividend\n";
    var dup =
        new org.springframework.mock.web.MockMultipartFile(
            "file", "activity.csv", "text/csv", duplicate.getBytes(StandardCharsets.UTF_8));
    assertThrows(
        IllegalArgumentException.class, () -> controller.csv(a, "activity", null, false, dup));
    assertEquals(0, db.queryForObject("select count(*) from investment_activity", Integer.class));
    String holdings =
        "symbol,name,asset_class,quantity,market_value,cost_basis,currency\n"
            + "C,C Fund,STOCK,10,100,50,USD\n";
    var good =
        new org.springframework.mock.web.MockMultipartFile(
            "file", "holdings.csv", "text/csv", holdings.getBytes(StandardCharsets.UTF_8));
    controller.csv(a, "holdings", LocalDate.now(), false, good);
    assertEquals(1, db.queryForObject("select count(*) from investment_holding", Integer.class));
  }

  @Test
  void savedScenariosRoundTripAndExportsAndDeletionCoverNewFinancialTables() {
    var a =
        new InvestmentMath.Assumptions(
            "USD", 40, 41, 43, "1000", "100", "0", "0", "4", "100", "0", 65, "0", 67);
    var id =
        controller
            .createScenario(new InvestmentController.Scenario("Synthetic scenario", a))
            .get("id");
    assertEquals(1, controller.scenarios().size());
    var exported = api.export();
    assertEquals(5, exported.get("schemaVersion"));
    assertTrue(exported.containsKey("holding_revision"));
    assertTrue(exported.containsKey("workspace_preference"));
    api.deleteData(new ApiController.DeleteData("DELETE ALL FINANCIAL DATA"));
    assertEquals(0, controller.scenarios().size());
    assertNotNull(workspace.get());
  }
}
