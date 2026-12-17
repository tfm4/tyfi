package local.household.finance;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SyncApplier {
  private final JdbcTemplate db;
  private final LedgerService ledger;
  private final RecurringService recurring;

  public SyncApplier(JdbcTemplate db, LedgerService ledger, RecurringService recurring) {
    this.db = db;
    this.ledger = ledger;
    this.recurring = recurring;
  }

  @Transactional
  public void apply(UUID connection, UUID job, FinancialProvider.Delta delta) {
    db.execute("select pg_advisory_xact_lock(418204)");
    var lease =
        db.queryForList(
            "select provider from connection where id=? and lease_owner=? and lease_until>now() and"
                + " status not in ('DISCONNECTING','DISCONNECTED') for update",
            connection,
            job);
    if (lease.isEmpty()) throw new IllegalStateException("Synchronization lease expired");
    String source = "mock".equals(lease.getFirst().get("provider")) ? "MOCK" : "API";
    var institutions =
        db.queryForList(
            "select i.id from institution i join connection c on c.label=i.name where c.id=? and"
                + " c.provider='plaid'",
            connection);
    UUID institution = institutions.isEmpty() ? null : (UUID) institutions.getFirst().get("id");
    Map<String, UUID> ids = new HashMap<>();
    for (var a :
        db.queryForList(
            "select id,provider_account_id from account where connection_id=?", connection))
      ids.put((String) a.get("provider_account_id"), (UUID) a.get("id"));
    // Reject an expired worker before it can commit stale data.
    if (db.queryForList(
            "select id from connection where id=? and lease_until>now() for update", connection)
        .isEmpty()) throw new IllegalStateException("Synchronization lease expired");
    for (var a : delta.accounts()) {
      var balance = Money.reportedBalance(a.type(), a.balance());
      UUID id =
          db.queryForObject(
              """
              insert into account(id,connection_id,provider_account_id,name,type,currency,balance,credit_balance,source,balance_source,balance_as_of,institution_id)
              values(?,?,?,?,?,?,?,?,?,?,?,?) on conflict(connection_id,provider_account_id) do update set
              balance=case when excluded.balance_as_of>=account.balance_as_of then excluded.balance else account.balance end,
              credit_balance=case when excluded.balance_as_of>=account.balance_as_of then excluded.credit_balance else account.credit_balance end,
              balance_source=case when excluded.balance_as_of>=account.balance_as_of then excluded.balance_source else account.balance_source end,
              balance_as_of=greatest(account.balance_as_of,excluded.balance_as_of),version=account.version+1 returning id
              """,
              UUID.class,
              UUID.randomUUID(),
              connection,
              a.id(),
              a.name(),
              a.type(),
              a.currency(),
              balance.amount(),
              balance.credit(),
              source,
              source,
              java.sql.Timestamp.from(a.asOf()),
              institution);
      ids.put(a.id(), id);
      saveBalance(id, balance, a.asOf(), source);
    }
    for (var observation : delta.observations()) {
      UUID accountId = ids.get(observation.accountId());
      if (accountId == null)
        throw new IllegalArgumentException("Unknown balance observation account");
      var balance = Money.reportedBalance(
          db.queryForObject("select type from account where id=?", String.class, accountId),
          observation.amount());
      saveBalance(accountId, balance, observation.asOf(), source);
    }
    // Reconcile explicit posted replacements before tombstones; all pages arrive as one delta.
    for (var e : delta.entries()) {
      if (!ids.containsKey(e.accountId()))
        throw new IllegalArgumentException("Unknown provider account");
      ledger.upsert(ids.get(e.accountId()), source, e, null);
    }
    for (var removal : delta.removed())
      ledger.remove(ids.get(removal.accountId()), source, removal.id());
    ledger.detectTransfers();
    recurring.detect();
    db.update(
        "update connection set"
            + " cursor=?,status='CONNECTED',failure_count=0,last_error=null,last_success_at=now(),next_run_at=now()+cadence_hours*interval"
            + " '1 hour',manual_after=now()+interval '1 minute',lease_until=null,lease_owner=null"
            + " where id=? and lease_owner=?",
        delta.cursor(),
        connection,
        job);
    db.update(
        "update sync_history set status='SUCCESS',finished_at=now(),changed_count=? where id=?",
        delta.entries().size(),
        job);
  }

  private void saveBalance(UUID account, Money.ReportedBalance balance, java.time.Instant asOf, String source) {
    db.update(
        "insert into balance_snapshot(id,account_id,amount,credit_balance,as_of,source)"
            + " values(?,?,?,?,?,?) on conflict(account_id,as_of,source) do update"
            + " set amount=excluded.amount,credit_balance=excluded.credit_balance",
        UUID.randomUUID(), account, balance.amount(), balance.credit(), java.sql.Timestamp.from(asOf), source);
  }
}
