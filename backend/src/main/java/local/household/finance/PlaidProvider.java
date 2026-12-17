package local.household.finance;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class PlaidProvider implements FinancialProvider {
  private final PlaidClient client;

  public PlaidProvider(PlaidClient client) {
    this.client = client;
  }

  public String id() {
    return "plaid";
  }

  public Set<String> capabilities() {
    return Set.of("transactions", "cached-balances");
  }

  public Delta fetch(UUID connection, String token, String cursor) {
    // Accounts/Get includes selected accounts with no transactions. It does not purchase a live
    // balance refresh.
    var response = client.call("/accounts/get", Map.of("access_token", token));
    if (!response.path("accounts").isArray()) throw new ProviderFailure(false, 300);
    Instant retrieved = Instant.now();
    List<RemoteAccount> accounts = new ArrayList<>();
    Set<String> included = new HashSet<>();
    Set<String> excluded = new HashSet<>();
    for (var a : response.path("accounts")) {
      String type = type(a);
      if (type == null) {
        excluded.add(PlaidClient.required(a, "account_id"));
        continue;
      } // Investment positions/activity require their own product and journal.
      var balance = a.path("balances");
      usd(balance);
      if (!balance.path("current").isNumber()) throw new ProviderFailure(false, 3600);
      BigDecimal current = money(balance.get("current"));
      Instant asOf =
          balance.path("last_updated_datetime").isString()
              ? Instant.parse(balance.get("last_updated_datetime").asString())
              : retrieved;
      String id = PlaidClient.required(a, "account_id");
      included.add(id);
      String name = a.path("name").asString("Account");
      accounts.add(
          new RemoteAccount(
              id, name.substring(0, Math.min(160, name.length())), type, "USD", current, asOf));
    }
    if (accounts.isEmpty()) throw new ProviderFailure(false, 3600);
    Delta delta =
        PagedSync.collect(
            cursor,
            pageCursor -> {
              Map<String, Object> request = new HashMap<>();
              request.put("access_token", token);
              request.put("count", 500);
              if (pageCursor != null) request.put("cursor", pageCursor);
              var page = client.call("/transactions/sync", request);
              if ("NOT_READY".equals(page.path("transactions_update_status").asString()))
                throw new ProviderFailure(false, 60);
              for (String group : List.of("added", "modified", "removed"))
                if (!page.path(group).isArray()) throw new ProviderFailure(false, 300);
              List<Entry> entries = new ArrayList<>();
              List<Removal> removals = new ArrayList<>();
              for (String group : List.of("added", "modified"))
                for (var t : page.path(group)) {
                  String account = PlaidClient.required(t, "account_id");
                  if (excluded.contains(account)) continue;
                  if (!included.contains(account)) throw new ProviderFailure(false, 300);
                  entries.add(entry(t));
                }
              for (var t : page.path("removed")) {
                String account = PlaidClient.required(t, "account_id");
                // Previously imported accounts can disappear from /accounts/get; removals must
                // still apply.
                removals.add(new Removal(account, PlaidClient.required(t, "transaction_id")));
              }
              if (!page.path("next_cursor").isString()
                  || page.get("next_cursor").asString().length() > 8192)
                throw new ProviderFailure(false, 300);
              String next = page.get("next_cursor").asString();
              if (!page.path("has_more").isBoolean()) throw new ProviderFailure(false, 300);
              return new PagedSync.Page(
                  new Delta(List.of(), entries, removals, next), page.get("has_more").asBoolean());
            });
    return new Delta(accounts, delta.entries(), delta.removed(), delta.cursor());
  }

  static String type(JsonNode account) {
    String type = account.path("type").asString("");
    String subtype = account.path("subtype").asString("");
    return switch (type) {
      case "depository" ->
          switch (subtype) {
            case "checking" -> "CHECKING";
            case "savings", "money market", "cd" -> "SAVINGS";
            default -> "CASH";
          };
      case "credit" -> "CREDIT_CARD";
      case "loan" ->
          switch (subtype) {
            case "auto" -> "AUTO_LOAN";
            case "mortgage" -> "MORTGAGE";
            case "personal" -> "PERSONAL_LOAN";
            default -> "OTHER_DEBT";
          };
      default -> null;
    };
  }

  static Entry entry(JsonNode t) {
    usd(t);
    if (!t.path("pending").isBoolean()) throw new ProviderFailure(false, 300);
    BigDecimal amount = money(t.get("amount")).negate();
    String primary = t.path("personal_finance_category").path("primary").asString("");
    String detail = t.path("personal_finance_category").path("detailed").asString("");
    String kind =
        amount.signum() > 0 ? (primary.equals("INCOME") ? "INCOME" : "REFUND") : "EXPENSE";
    // Only an explicit card-payment label is treated as a payment; ambiguous transfer pairs stay
    // suggestions.
    if (detail.equals("LOAN_PAYMENTS_CREDIT_CARD_PAYMENT")) kind = "TRANSFER";
    String category =
        switch (primary) {
          case "FOOD_AND_DRINK" ->
              detail.equals("FOOD_AND_DRINK_GROCERIES") ? "groceries" : "restaurants";
          case "TRANSPORTATION" -> "transportation";
          case "TRAVEL" -> "travel";
          case "MEDICAL" -> "healthcare";
          case "ENTERTAINMENT" -> "entertainment";
          case "RENT_AND_UTILITIES" -> "housing";
          case "GENERAL_MERCHANDISE" -> "shopping";
          default -> "uncategorized";
        };
    String description = t.path("merchant_name").asString(t.path("name").asString("Transaction"));
    if (description.isBlank()) description = "Transaction";
    return new Entry(
        PlaidClient.required(t, "account_id"),
        PlaidClient.required(t, "transaction_id"),
        t.path("pending_transaction_id").isString()
            ? PlaidClient.required(t, "pending_transaction_id")
            : null,
        LocalDate.parse(PlaidClient.required(t, "date")),
        description.substring(0, Math.min(500, description.length())),
        amount,
        "USD",
        t.path("pending").asBoolean() ? "PENDING" : "POSTED",
        kind,
        category,
        PlaidClient.JSON.writeValueAsString(t));
  }

  static void usd(JsonNode value) {
    if (!"USD".equals(value.path("iso_currency_code").asString())
        || !value.path("unofficial_currency_code").isMissingNode()
            && !value.path("unofficial_currency_code").isNull())
      throw new ProviderFailure(false, 3600);
  }

  static BigDecimal money(JsonNode node) {
    if (node == null || !node.isNumber()) throw new ProviderFailure(false, 300);
    return Money.parse(node.decimalValue().toPlainString());
  }
}
