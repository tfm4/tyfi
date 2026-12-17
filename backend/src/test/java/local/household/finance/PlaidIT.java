package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

@Testcontainers
@SpringBootTest
class PlaidIT {
  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:17-alpine")
          .withDatabaseName("finance")
          .withUsername("postgres")
          .withPassword("fixture-password")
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
  @Autowired PlaidLinkService links;
  @Autowired PlaidController controller;
  @Autowired SyncRunner runner;
  @Autowired PlaidDisconnectService disconnect;
  @Autowired TokenVault vault;
  @Autowired ApiController api;
  @MockitoBean PlaidClient client;

  @BeforeEach
  void setup() {
    api.deleteData(new ApiController.DeleteData("DELETE ALL FINANCIAL DATA"));
    reset(client);
    when(client.configured()).thenReturn(true);
    when(client.call(anyString(), anyMap()))
        .thenAnswer(
            invocation -> {
              assertFalse(
                  TransactionSynchronizationManager.isActualTransactionActive(),
                  "Provider calls must be outside DB transactions");
              String path = invocation.getArgument(0);
              return json(
                  switch (path) {
                    case "/link/token/create" ->
                        "{\"link_token\":\"fixture-link-secret\",\"hosted_link_url\":\"https://secure.plaid.com/hl/fixture\",\"expiration\":\"2099-01-01T00:00:00Z\"}";
                    case "/link/token/get" ->
                        "{\"link_sessions\":[{\"finished_at\":\"2026-11-20T00:00:00Z\",\"results\":{\"item_add_results\":[{\"public_token\":\"fixture-public-secret\"}]},\"events\":[{\"event_name\":\"HANDOFF\"}]}]}";
                    case "/item/public_token/exchange" ->
                        "{\"access_token\":\"fixture-access-secret\",\"item_id\":\"fixture-item\"}";
                    case "/item/get" ->
                        "{\"item\":{\"item_id\":\"fixture-item\",\"institution_id\":\"fixture-institution\",\"error\":null}}";
                    case "/institutions/get_by_id" ->
                        "{\"institution\":{\"name\":\"Fixture bank\"}}";
                    case "/accounts/get" -> PlaidProviderTest.account("500.12");
                    case "/transactions/sync" ->
                        "{\"added\":["
                            + PlaidProviderTest.transaction("purchase", "10.01", "")
                            + "],\"modified\":[],\"removed\":[],\"has_more\":false,\"next_cursor\":\"committed\"}";
                    case "/item/remove" -> "{}";
                    default -> throw new AssertionError(path);
                  });
            });
  }

  static JsonNode json(String value) {
    return PlaidClient.JSON.readTree(value);
  }

  UUID connect() {
    var session = links.start(null);
    return links.poll(session.id()).connectionId();
  }

  void allowPoll(UUID id) {
    db.update("update plaid_link_session set poll_after=now()-interval '1 second' where id=?", id);
  }

  @Test
  void encryptedEnrollmentSurvivesKeyRotationAndSyncUsesAuthoritativeBalances() {
    var pending = links.start(null);
    assertEquals("WAITING", pending.state());
    String stored =
        db.queryForObject(
            "select encrypted_state from plaid_link_session where id=?",
            String.class,
            pending.id());
    assertFalse(stored.contains("fixture-link-secret"));
    vault.rotate();
    assertEquals(pending.url(), links.current().url());
    var connected = links.poll(pending.id());
    assertEquals("CONNECTED", connected.state());
    UUID connection = connected.connectionId();
    String token =
        db.queryForObject(
            "select encrypted_token from connection where id=?", String.class, connection);
    assertFalse(token.contains("fixture-access-secret"));
    assertEquals("fixture-access-secret", vault.decrypt(connection, token));
    assertTrue(runner.run(connection, true));
    assertEquals(
        "Fixture bank",
        db.queryForObject(
            "select i.name from account a join institution i on i.id=a.institution_id where"
                + " a.connection_id=?",
            String.class,
            connection));
    assertEquals(
        "500.12000000",
        db.queryForObject(
            "select balance::text from account where connection_id=?", String.class, connection));
    assertEquals(
        "-10.01000000",
        db.queryForObject("select amount::text from ledger_transaction", String.class));
    assertEquals(
        "committed",
        db.queryForObject("select cursor from connection where id=?", String.class, connection));
    String exported = PlaidClient.JSON.writeValueAsString(api.export());
    assertFalse(exported.contains("fixture-access-secret"));
    assertFalse(exported.contains("fixture-link-secret"));
    assertFalse(exported.contains("encrypted_state"));
    assertTrue(exported.contains("plaid_link_session"));
    api.deleteData(new ApiController.DeleteData("DELETE ALL FINANCIAL DATA"));
    assertEquals(0, db.queryForObject("select count(*) from plaid_link_session", Integer.class));
  }

  @Test
  void overpaidCardSyncKeepsCreditSeparateFromAmountsOwedAndCash() {
    UUID connection = connect();
    when(client.call(eq("/accounts/get"), anyMap()))
        .thenReturn(json(PlaidProviderTest.account("-25.50")));
    assertTrue(runner.run(connection, true));

    var account = api.accounts().getFirst();
    assertEquals("0.00000000", account.get("balance"));
    assertEquals("25.50000000", account.get("credit_balance"));
    assertEquals("25.50000000",
        db.queryForObject("select credit_balance::text from balance_snapshot", String.class));
    var dashboard = api.dashboard();
    assertEquals("25.5", dashboard.get("assets"));
    assertEquals("0", dashboard.get("cash"));
    assertEquals("0", dashboard.get("liabilities"));
    assertEquals("25.5", dashboard.get("netWorth"));
    assertEquals("25.500000000000",
        db.queryForObject("select assets::text from net_worth_snapshot", String.class));

    db.update("update connection set manual_after=now() where id=?", connection);
    when(client.call(eq("/accounts/get"), anyMap()))
        .thenReturn(json(PlaidProviderTest.account("12")));
    assertTrue(runner.run(connection, true));
    assertEquals("0.00000000", api.accounts().getFirst().get("credit_balance"));
    assertEquals("12", api.dashboard().get("liabilities"));
    assertEquals("25.500000000000",
        db.queryForObject("select assets::text from net_worth_snapshot", String.class));
  }

  @Test
  void partialRemotePagesNeverCommitAccountsTransactionsOrCursorAndRespectRetryAfter() {
    UUID connection = connect();
    assertTrue(runner.run(connection, true));
    db.update("update connection set manual_after=now() where id=?", connection);
    when(client.call(eq("/accounts/get"), anyMap()))
        .thenReturn(json(PlaidProviderTest.account("999.99")));
    AtomicInteger pages = new AtomicInteger();
    when(client.call(eq("/transactions/sync"), anyMap()))
        .thenAnswer(
            invocation -> {
              assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
              if (pages.getAndIncrement() == 0)
                return json(
                    "{\"added\":["
                        + PlaidProviderTest.transaction("partial", "10", "")
                        + "],\"modified\":[],\"removed\":[],\"has_more\":true,\"next_cursor\":\"partial\"}");
              throw new FinancialProvider.ProviderFailure(false, 900);
            });
    assertFalse(runner.run(connection, true));
    assertEquals(
        "500.12000000", db.queryForObject("select balance::text from account", String.class));
    assertEquals(1, db.queryForObject("select count(*) from ledger_transaction", Integer.class));
    assertEquals(
        "committed",
        db.queryForObject("select cursor from connection where id=?", String.class, connection));
    assertTrue(
        db.queryForObject(
            "select manual_after>now()+interval '890 seconds' from connection where id=?",
            Boolean.class,
            connection));
    assertFalse(runner.run(connection, true));
  }

  @Test
  void postedReplacementsCorrectionsAndRepeatSyncPreserveSourceIdentityAndManualCategory() {
    UUID connection = connect();
    when(client.call(eq("/transactions/sync"), anyMap()))
        .thenReturn(
            json(
                "{\"added\":["
                    + PlaidProviderTest.transaction("pending", "10", "")
                        .replace("\"pending\":false", "\"pending\":true")
                    + "],\"modified\":[],\"removed\":[],\"next_cursor\":\"pending-cursor\",\"has_more\":false}"));
    assertTrue(runner.run(connection, true));
    UUID pending =
        db.queryForObject(
            "select id from ledger_transaction where external_id='pending'", UUID.class);
    db.update(
        "update ledger_transaction set category_id='shopping',category_manual=true,notes='Keep my"
            + " note' where id=?",
        pending);
    when(client.call(eq("/transactions/sync"), anyMap()))
        .thenReturn(
            json(
                "{\"added\":["
                    + PlaidProviderTest.transaction(
                        "posted", "11.02", ",\"pending_transaction_id\":\"pending\"")
                    + "],\"modified\":[],\"removed\":[{\"account_id\":\"card\",\"transaction_id\":\"pending\"}],\"next_cursor\":\"posted-cursor\",\"has_more\":false}"));
    db.update("update connection set manual_after=now() where id=?", connection);
    assertTrue(runner.run(connection, true));
    UUID posted =
        db.queryForObject(
            "select id from ledger_transaction where external_id='posted'", UUID.class);
    assertEquals(pending, posted);
    assertEquals(
        "shopping",
        db.queryForObject(
            "select category_id from ledger_transaction where id=?", String.class, posted));
    assertEquals(
        "Keep my note",
        db.queryForObject("select notes from ledger_transaction where id=?", String.class, posted));
    when(client.call(eq("/transactions/sync"), anyMap()))
        .thenReturn(
            json(
                "{\"added\":[],\"modified\":["
                    + PlaidProviderTest.transaction("posted", "12.03", "")
                    + "],\"removed\":[],\"next_cursor\":\"corrected-cursor\",\"has_more\":false}"));
    for (int retry = 0; retry < 2; retry++) {
      db.update("update connection set manual_after=now() where id=?", connection);
      assertTrue(runner.run(connection, true));
    }
    assertEquals(
        posted,
        db.queryForObject(
            "select id from ledger_transaction where external_id='posted'", UUID.class));
    assertEquals(
        "shopping",
        db.queryForObject(
            "select category_id from ledger_transaction where id=?", String.class, posted));
    assertEquals(
        "-12.03000000",
        db.queryForObject(
            "select amount::text from ledger_transaction where id=?", String.class, posted));
    assertEquals(
        1,
        db.queryForObject(
            "select count(*) from ledger_transaction where status='POSTED'", Integer.class));
    assertEquals(
        0,
        db.queryForObject(
            "select count(*) from ledger_transaction where external_id='pending'", Integer.class));
    assertEquals(
        1,
        db.queryForObject(
            "select count(*) from raw_transaction_revision where external_id='pending'",
            Integer.class));
    assertEquals(
        4, db.queryForObject("select count(*) from raw_transaction_revision", Integer.class));
    assertEquals(
        "500.12000000", db.queryForObject("select balance::text from account", String.class));
  }

  @Test
  void exchangedTokenResumesAfterInterruptionWithoutAnotherExchange() {
    var pending = links.start(null);
    when(client.call(eq("/item/get"), anyMap()))
        .thenThrow(new FinancialProvider.ProviderFailure(false, 60));
    assertThrows(FinancialProvider.ProviderFailure.class, () -> links.poll(pending.id()));
    assertThrows(IllegalArgumentException.class, () -> links.cancel(pending.id()));
    vault.rotate();
    when(client.call(eq("/item/get"), anyMap()))
        .thenReturn(
            json(
                "{\"item\":{\"item_id\":\"fixture-item\",\"institution_id\":\"fixture-institution\"}}"));
    allowPoll(pending.id());
    assertEquals("CONNECTED", links.poll(pending.id()).state());
    verify(client, times(1)).call(eq("/item/public_token/exchange"), anyMap());
  }

  @Test
  void reauthorizationReusesItemCursorAccountsAndConnectionIdentity() {
    UUID connection = connect();
    assertTrue(runner.run(connection, true));
    db.update("update connection set status='REAUTH_REQUIRED' where id=?", connection);
    var pending = links.start(connection);
    var result = links.poll(pending.id());
    assertEquals(connection, result.connectionId());
    assertEquals("CONNECTED", result.state());
    assertEquals(
        "committed",
        db.queryForObject("select cursor from connection where id=?", String.class, connection));
    assertEquals(1, db.queryForObject("select count(*) from account", Integer.class));
    verify(client, times(1)).call(eq("/item/public_token/exchange"), anyMap());
  }

  @Test
  void successfulLinkImmediatelySyncsWithoutAnotherManualAction() {
    var pending = links.start(null);
    var connected = controller.check(pending.id());
    assertEquals("CONNECTED", connected.state());
    assertEquals("SYNCED", connected.sync().phase());
    assertEquals(1, db.queryForObject("select count(*) from account", Integer.class));
    assertEquals(1, db.queryForObject("select count(*) from ledger_transaction", Integer.class));
    controller.check(pending.id());
    verify(client, times(1)).call(eq("/transactions/sync"), anyMap());
  }

  @Test
  void unsupportedMfaSurfacesSafeErrorAndPreservesResumableEncryptedLink() {
    var pending = links.start(null);
    when(client.call(eq("/link/token/get"), anyMap()))
        .thenReturn(
            json(
                "{\"link_sessions\":[{\"exit\":{\"error\":{\"error_code\":\"MFA_NOT_SUPPORTED\",\"error_message\":\"sensitive"
                    + " provider payload\"}}}]}"));
    var result = controller.check(pending.id());
    assertEquals("MFA_NOT_SUPPORTED", result.errorCode());
    assertFalse(result.message().contains("sensitive"));
    assertEquals(pending.url(), result.url());
    assertEquals("WAITING", result.state());
    assertEquals("MFA_NOT_SUPPORTED", links.current().errorCode());
    verify(client, never()).call(eq("/item/public_token/exchange"), anyMap());
    assertEquals(0, db.queryForObject("select count(*) from connection", Integer.class));
    allowPoll(pending.id());
    when(client.call(eq("/link/token/get"), anyMap()))
        .thenReturn(
            json(
                "{\"link_sessions\":[{\"events\":[{\"event_name\":\"ERROR\",\"event_metadata\":{\"error_code\":\"MFA_NOT_SUPPORTED\"}}]}]}"));
    assertEquals("MFA_NOT_SUPPORTED", controller.check(pending.id()).errorCode());
    links.cancel(pending.id());
  }

  @Test
  void duplicateInstitutionIsRemovedBeforeItCanDoubleCountBalances() {
    UUID original = connect();
    var pending = links.start(null);
    when(client.call(eq("/item/public_token/exchange"), anyMap()))
        .thenReturn(
            json("{\"access_token\":\"fixture-extra-access\",\"item_id\":\"fixture-extra-item\"}"));
    when(client.call(eq("/item/get"), anyMap()))
        .thenReturn(
            json(
                "{\"item\":{\"item_id\":\"fixture-extra-item\",\"institution_id\":\"fixture-institution\"}}"));
    assertThrows(IllegalArgumentException.class, () -> links.poll(pending.id()));
    assertEquals(List.of(original), db.queryForList("select id from connection", UUID.class));
    verify(client).call("/item/remove", Map.of("access_token", "fixture-extra-access"));
    assertEquals(
        "FAILED",
        db.queryForObject(
            "select state from plaid_link_session where id=?", String.class, pending.id()));
  }

  @Test
  void revocationRetainsFinancialHistoryAndPreventsFurtherSyncOrDuplicateRelinking() {
    UUID connection = connect();
    assertTrue(runner.run(connection, true));
    var accounts = db.queryForList("select * from account");
    var ledger = db.queryForList("select * from ledger_transaction");
    disconnect.request(connection);
    assertEquals("DISCONNECTED", runner.state(connection).phase());
    assertNull(
        db.queryForObject(
            "select encrypted_token from connection where id=?", String.class, connection));
    assertEquals(accounts, db.queryForList("select * from account"));
    assertEquals(ledger, db.queryForList("select * from ledger_transaction"));
    assertFalse(runner.run(connection, true));
    disconnect.request(connection);
    verify(client, times(1)).call(eq("/item/remove"), anyMap());
    var extra = links.start(null);
    assertThrows(IllegalArgumentException.class, () -> links.poll(extra.id()));
    assertEquals(1, db.queryForObject("select count(*) from connection", Integer.class));
    assertThrows(IllegalArgumentException.class, () -> links.start(connection));
  }

  @Test
  void revocationFailuresAreDurableHonorRetryAfterAndDoNotResumeSync() {
    UUID connection = connect();
    when(client.call(eq("/item/remove"), anyMap()))
        .thenThrow(new FinancialProvider.ProviderFailure(false, 3600));
    disconnect.request(connection);
    assertEquals("DISCONNECTING", runner.state(connection).phase());
    assertNotNull(
        db.queryForObject(
            "select encrypted_token from connection where id=?", String.class, connection));
    assertTrue(
        db.queryForObject(
            "select next_run_at>=now()+interval '3590 seconds' from connection where id=?",
            Boolean.class,
            connection));
    assertFalse(runner.run(connection, true));
    disconnect.request(connection);
    verify(client, times(1)).call(eq("/item/remove"), anyMap());
    db.update("update connection set next_run_at=now() where id=?", connection);
    when(client.call(eq("/item/remove"), anyMap())).thenReturn(json("{}"));
    disconnect.scheduled();
    assertEquals("DISCONNECTED", runner.state(connection).phase());
  }

  @Test
  void revocationCannotRaceSyncOrPendingReauthorizationAndStaleWorkersCannotApply() {
    UUID connection = connect();
    UUID owner = UUID.randomUUID();
    db.update(
        "update connection set lease_owner=?,lease_until=now()+interval '5 minutes' where id=?",
        owner,
        connection);
    assertThrows(IllegalArgumentException.class, () -> disconnect.request(connection));
    verify(client, never()).call(eq("/item/remove"), anyMap());
    db.update(
        "update connection set lease_owner=null,lease_until=null,status='REAUTH_REQUIRED' where"
            + " id=?",
        connection);
    var pending = links.start(connection);
    assertThrows(IllegalArgumentException.class, () -> disconnect.request(connection));
    links.cancel(pending.id());
    disconnect.request(connection);
    assertEquals("DISCONNECTED", runner.state(connection).phase());
  }
}
