package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class PlaidProviderTest {
  static JsonNode json(String text) {
    return PlaidClient.JSON.readTree(text);
  }

  static String account(String balance) {
    return "{\"accounts\":[{\"account_id\":\"card\",\"name\":\"Test"
        + " card\",\"type\":\"credit\",\"subtype\":\"credit"
        + " card\",\"balances\":{\"current\":"
        + balance
        + ",\"iso_currency_code\":\"USD\",\"unofficial_currency_code\":null}}]}";
  }

  static String transaction(String id, String amount, String extra) {
    return "{\"account_id\":\"card\",\"transaction_id\":\""
        + id
        + "\",\"date\":\"2026-11-19\",\"name\":\"Test purchase\",\"amount\":"
        + amount
        + ",\"iso_currency_code\":\"USD\",\"pending\":false"
        + extra
        + "}";
  }

  @Test
  void exactSignPrecisionRefundIncomeAndExplicitPayments() {
    var purchase = PlaidProvider.entry(json(transaction("p", "1234567890123456.12345678", "")));
    assertEquals(new BigDecimal("-1234567890123456.12345678"), purchase.amount());
    assertEquals("EXPENSE", purchase.kind());
    assertEquals("REFUND", PlaidProvider.entry(json(transaction("r", "-12.34", ""))).kind());
    assertEquals(
        "INCOME",
        PlaidProvider.entry(
                json(
                    transaction(
                        "i", "-12.34", ",\"personal_finance_category\":{\"primary\":\"INCOME\"}")))
            .kind());
    assertEquals(
        "TRANSFER",
        PlaidProvider.entry(
                json(
                    transaction(
                        "pay",
                        "12.34",
                        ",\"personal_finance_category\":{\"detailed\":\"LOAN_PAYMENTS_CREDIT_CARD_PAYMENT\"}")))
            .kind());
    assertEquals(
        "EXPENSE",
        PlaidProvider.entry(
                json(
                    transaction(
                        "ambiguous",
                        "12.34",
                        ",\"personal_finance_category\":{\"primary\":\"TRANSFER_OUT\"}")))
            .kind());
    assertThrows(
        FinancialProvider.ProviderFailure.class,
        () -> PlaidProvider.entry(json(transaction("eu", "12.34", "").replace("USD", "EUR"))));
    assertThrows(
        IllegalArgumentException.class,
        () -> PlaidProvider.entry(json(transaction("precision", "0.123456789", ""))));
  }

  @Test
  void completePagesAndMutationRestartKeepOriginalCursorAndProviderBalances() {
    var client = mock(PlaidClient.class);
    when(client.call(eq("/accounts/get"), anyMap())).thenReturn(json(account("500.12")));
    AtomicInteger pages = new AtomicInteger();
    List<String> cursors = new ArrayList<>();
    when(client.call(eq("/transactions/sync"), anyMap()))
        .thenAnswer(
            invocation -> {
              Map<String, Object> request = invocation.getArgument(1);
              cursors.add((String) request.get("cursor"));
              return switch (pages.getAndIncrement()) {
                case 0, 2 ->
                    json(
                        "{\"added\":["
                            + transaction("pending", "10.01", ",\"pending\":true")
                            + "],\"modified\":[],\"removed\":[],\"has_more\":true,\"next_cursor\":\"page2\"}");
                case 1 -> throw new PagedSync.PaginationMutation();
                default ->
                    json(
                        "{\"added\":["
                            + transaction(
                                "posted", "11.02", ",\"pending_transaction_id\":\"pending\"")
                            + "],\"modified\":[],\"removed\":[{\"account_id\":\"card\",\"transaction_id\":\"pending\"}],\"has_more\":false,\"next_cursor\":\"complete\"}");
              };
            });
    var delta = new PlaidProvider(client).fetch(UUID.randomUUID(), "fixture-access", "original");
    assertEquals(List.of("original", "page2", "original", "page2"), cursors);
    assertEquals("complete", delta.cursor());
    assertEquals(2, delta.entries().size());
    assertEquals("pending", delta.entries().getLast().pendingId());
    assertEquals(new BigDecimal("500.12"), delta.accounts().getFirst().balance());
    assertEquals("CREDIT_CARD", delta.accounts().getFirst().type());
  }

  @Test
  void missingDebtBalanceFailsAndOverpaymentKeepsItsSign() {
    var client = mock(PlaidClient.class);
    var provider = new PlaidProvider(client);
    when(client.call(eq("/accounts/get"), anyMap())).thenReturn(json(account("null")));
    assertThrows(
        FinancialProvider.ProviderFailure.class,
        () -> provider.fetch(UUID.randomUUID(), "fixture", null));
    verify(client, never()).call(eq("/transactions/sync"), anyMap());
    when(client.call(eq("/accounts/get"), anyMap())).thenReturn(json(account("-5")));
    when(client.call(eq("/transactions/sync"), anyMap()))
        .thenReturn(json("""
            {"added":[],"modified":[],"removed":[],"has_more":false,"next_cursor":"done"}
            """));
    assertEquals(new BigDecimal("-5"),
        provider.fetch(UUID.randomUUID(), "fixture", null).accounts().getFirst().balance());
  }

  @Test
  void unexpectedAccountOnLaterPageRefusesWholeDelta() {
    var client = mock(PlaidClient.class);
    when(client.call(eq("/accounts/get"), anyMap())).thenReturn(json(account("100")));
    when(client.call(eq("/transactions/sync"), anyMap()))
        .thenReturn(
            json(
                "{\"added\":["
                    + transaction("p", "1", "").replace("card", "new-account")
                    + "],\"modified\":[],\"removed\":[],\"next_cursor\":\"new\",\"has_more\":false}"));
    assertThrows(
        FinancialProvider.ProviderFailure.class,
        () -> new PlaidProvider(client).fetch(UUID.randomUUID(), "fixture", "old"));
  }

  @Test
  void incompleteOrNotReadyResponsesCannotAdvanceTheCursor() {
    var client = mock(PlaidClient.class);
    when(client.call(eq("/accounts/get"), anyMap())).thenReturn(json(account("100")));
    var provider = new PlaidProvider(client);
    when(client.call(eq("/transactions/sync"), anyMap()))
        .thenReturn(json("{\"added\":[],\"next_cursor\":\"partial\",\"has_more\":false}"));
    assertThrows(
        FinancialProvider.ProviderFailure.class,
        () -> provider.fetch(UUID.randomUUID(), "fixture", "old"));
    when(client.call(eq("/transactions/sync"), anyMap()))
        .thenReturn(
            json(
                "{\"added\":[],\"modified\":[],\"removed\":[],\"next_cursor\":\"\",\"has_more\":false,\"transactions_update_status\":\"NOT_READY\"}"));
    assertThrows(
        FinancialProvider.ProviderFailure.class,
        () -> provider.fetch(UUID.randomUUID(), "fixture", null));
  }

  @Test
  void httpErrorsNeverExposeProviderPayloadAndHonorRetryAfter() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    AtomicInteger count = new AtomicInteger();
    server.createContext(
        "/test",
        exchange -> {
          count.incrementAndGet();
          byte[] body =
              "{\"error_code\":\"ITEM_LOGIN_REQUIRED\",\"error_message\":\"sensitive fixture payload\"}"
                  .getBytes();
          exchange.getResponseHeaders().set("Retry-After", "270");
          exchange.sendResponseHeaders(429, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    try {
      var client =
          new PlaidClient(
              URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
              "fixture-client",
              "fixture-secret");
      var error =
          assertThrows(
              FinancialProvider.ProviderFailure.class, () -> client.call("/test", Map.of()));
      assertTrue(error.reauthorize);
      assertEquals(270, error.retryAfterSeconds);
      assertFalse(error.getMessage().contains("sensitive"));
      assertEquals(1, count.get()); // Runner owns retries, not HTTP transport.
    } finally {
      server.stop(0);
    }
  }

  @Test
  void nativeCredentialPairRequiresOwnerOnlyRegularFile(
      @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
    assumeTrue(java.nio.file.Files.getFileStore(dir).supportsFileAttributeView("posix"));
    var pair = dir.resolve("plaid_credentials");
    java.nio.file.Files.writeString(pair, "a".repeat(24) + "\n" + "b".repeat(64));
    java.nio.file.Files.setPosixFilePermissions(
        pair, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    assertTrue(new PlaidClient(dir.toString()).configured());
    java.nio.file.Files.setPosixFilePermissions(
        pair, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----"));
    assertFalse(new PlaidClient(dir.toString()).configured());
    java.nio.file.Files.setPosixFilePermissions(
        pair, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    var target = dir.resolve("saved-pair");
    java.nio.file.Files.move(pair, target);
    java.nio.file.Files.createSymbolicLink(pair, target);
    assertFalse(new PlaidClient(dir.toString()).configured());
  }

  @Test
  void alreadyRemovedItemIsSuccessfulOnlyForRemovalEndpoint() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          byte[] body = "{\"error_code\":\"ITEM_NOT_FOUND\"}".getBytes();
          exchange.sendResponseHeaders(400, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    try {
      var client =
          new PlaidClient(
              URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
              "fixture-client",
              "fixture-secret");
      assertDoesNotThrow(
          () -> client.call("/item/remove", Map.of("access_token", "fixture-access")));
      assertThrows(
          FinancialProvider.ProviderFailure.class, () -> client.call("/accounts/get", Map.of()));
    } finally {
      server.stop(0);
    }
  }
}
