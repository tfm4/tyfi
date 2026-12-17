package local.household.finance;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {
  static final Set<String> TYPES =
      Set.of(
          "CHECKING",
          "SAVINGS",
          "CREDIT_CARD",
          "TSP",
          "BROKERAGE",
          "RETIREMENT",
          "PERSONAL_LOAN",
          "AUTO_LOAN",
          "MORTGAGE",
          "OTHER_DEBT",
          "CASH",
          "MANUAL_ASSET");

  public record CreateAccount(
      @NotBlank @Size(max = 160) String name,
      @NotBlank @Size(max = 160) String institution,
      @NotBlank String type,
      @NotBlank String currency,
      @Size(max = 80) String ownerLabel,
      @NotBlank String balance,
      boolean included,
      UUID requestId) {
    public CreateAccount(
        String name, String institution, String type, String currency, String ownerLabel,
        String balance, boolean included) {
      this(name, institution, type, currency, ownerLabel, balance, included, null);
    }
  }

  public record BalanceUpdate(@NotBlank String balance, @NotNull Instant asOf) {}

  private final AccountRepository accounts;
  private final JdbcTemplate db;

  public AccountService(AccountRepository accounts, JdbcTemplate db) {
    this.accounts = accounts;
    this.db = db;
  }

  @Transactional
  public UUID create(CreateAccount r) {
    db.execute("select pg_advisory_xact_lock(418204)");
    if (r.requestId() != null) {
      var existing = accounts.findById(r.requestId());
      if (existing.isPresent()) {
        if (!"MANUAL".equals(existing.get().source))
          throw new IllegalArgumentException("Account request identifier is already in use");
        return r.requestId();
      }
    }
    if (!TYPES.contains(r.type()) || !Set.of("USD", "EUR").contains(r.currency()))
      throw new IllegalArgumentException("Unsupported account type or currency");
    BigDecimal balance = Money.parse(r.balance());
    Money.contribution(r.type(), balance);
    UUID institution =
        db.queryForObject(
            "insert into institution(id,name) values(?,?) on conflict(name) do update set"
                + " name=excluded.name returning id",
            UUID.class,
            UUID.randomUUID(),
            r.institution().trim());
    Account a = new Account();
    a.id = r.requestId() == null ? UUID.randomUUID() : r.requestId();
    a.institutionId = institution;
    a.name = r.name().trim();
    a.type = r.type();
    a.currency = r.currency();
    a.ownerLabel = r.ownerLabel();
    a.balance = balance;
    a.source = "MANUAL";
    a.included = r.included();
    a.balanceAsOf = Instant.now();
    accounts.saveAndFlush(a);
    snapshot(a);
    audit("ACCOUNT_CREATED", a.id);
    return a.id;
  }

  @Transactional
  public void updateBalance(UUID id, BalanceUpdate r) {
    db.execute("select pg_advisory_xact_lock(418204)");
    var a =
        accounts.findById(id).orElseThrow(() -> new IllegalArgumentException("Account not found"));
    if (r.asOf().isAfter(Instant.now().plusSeconds(60)))
      throw new IllegalArgumentException("Balance observation cannot be in the future");
    BigDecimal n = Money.parse(r.balance());
    Money.contribution(a.type, n);
    // CSV and manual fallback observations coexist with provider observations by timestamp.
    db.update(
        "insert into balance_snapshot(id,account_id,amount,as_of,source) values(?,?,?,?,'MANUAL')"
            + " on conflict(account_id,as_of,source) do update set amount=excluded.amount",
        UUID.randomUUID(),
        id,
        n,
        java.sql.Timestamp.from(r.asOf()));
    if (!r.asOf().isBefore(a.balanceAsOf)) {
      a.balance = n;
      a.creditBalance = BigDecimal.ZERO;
      a.balanceAsOf = r.asOf();
      a.balanceSource = "MANUAL";
      accounts.save(a);
    }
    audit("BALANCE_UPDATED", id);
  }

  @Transactional
  public void archive(UUID id, boolean archived) {
    db.execute("select pg_advisory_xact_lock(418204)");
    var a =
        accounts.findById(id).orElseThrow(() -> new IllegalArgumentException("Account not found"));
    a.archived = archived;
    accounts.save(a);
    audit("ACCOUNT_ARCHIVED", id);
  }

  private void snapshot(Account a) {
    db.update(
        "insert into balance_snapshot(id,account_id,amount,as_of,source) values(?,?,?,?,?)",
        UUID.randomUUID(),
        a.id,
        a.balance,
        java.sql.Timestamp.from(a.balanceAsOf),
        a.source);
  }

  private void audit(String action, UUID id) {
    db.update(
        "insert into audit_event(id,action,entity_id) values(?,?,?)",
        UUID.randomUUID(),
        action,
        id);
  }
}
