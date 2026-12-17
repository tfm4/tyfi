package local.household.finance;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public interface FinancialProvider {
  String id();

  Set<String> capabilities();

  Delta fetch(UUID connection, String token, String cursor);

  record RemoteAccount(
      String id, String name, String type, String currency, BigDecimal balance, Instant asOf) {}

  record Entry(
      String accountId,
      String id,
      String pendingId,
      LocalDate date,
      String description,
      BigDecimal amount,
      String currency,
      String status,
      String kind,
      String category,
      String rawJson) {}

  record Removal(String accountId, String id) {}

  record BalanceObservation(String accountId, BigDecimal amount, Instant asOf) {}

  record Delta(
      List<RemoteAccount> accounts,
      List<Entry> entries,
      List<Removal> removed,
      String cursor,
      List<BalanceObservation> observations) {
    public Delta(
        List<RemoteAccount> accounts, List<Entry> entries, List<Removal> removed, String cursor) {
      this(accounts, entries, removed, cursor, List.of());
    }
  }

  class ProviderFailure extends RuntimeException {
    public final boolean reauthorize;
    public final long retryAfterSeconds;

    public ProviderFailure(boolean reauthorize, long retryAfterSeconds) {
      super("Provider temporarily unavailable");
      this.reauthorize = reauthorize;
      this.retryAfterSeconds = retryAfterSeconds;
    }
  }
}
