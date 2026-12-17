package local.household.finance;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable revocation shares the sync lease; financial history and balances are retained. */
@Service
public class PlaidDisconnectService {
  private final JdbcTemplate db;
  private final TokenVault vault;
  private final PlaidClient client;
  private final TransactionTemplate tx;

  public PlaidDisconnectService(
      JdbcTemplate db, TokenVault vault, PlaidClient client, TransactionTemplate tx) {
    this.db = db;
    this.vault = vault;
    this.client = client;
    this.tx = tx;
  }

  public void request(UUID id) {
    tx.executeWithoutResult(
        status -> {
          db.execute("select pg_advisory_xact_lock(418204)");
          var rows =
              db.queryForList(
                  "select status,lease_until from connection where id=? and provider='plaid' for"
                      + " update",
                  id);
          if (rows.isEmpty()) throw new IllegalArgumentException("Connection not found.");
          var row = rows.getFirst();
          if (Set.of("DISCONNECTED", "DISCONNECTING").contains(row.get("status"))) return;
          if (row.get("lease_until") instanceof Timestamp time
              && time.toInstant().isAfter(Instant.now()))
            throw new IllegalArgumentException(
                "Synchronization is running. Wait for it to finish, then disconnect.");
          if (!db.queryForList(
                  "select id from plaid_link_session where connection_id=? and state in"
                      + " ('CREATING','WAITING')",
                  id)
              .isEmpty())
            throw new IllegalArgumentException(
                "Cancel the pending reauthorization before disconnecting.");
          db.update(
              "update connection set"
                  + " status='DISCONNECTING',failure_count=0,next_run_at=now(),manual_after=now(),last_error='Revocation"
                  + " requested; automatic sync is stopped.' where id=?",
              id);
        });
    attempt(id);
  }

  @Scheduled(fixedDelay = 60000, initialDelay = 15000)
  public void scheduled() {
    for (var row :
        db.queryForList(
            "select id from connection where provider='plaid' and status='DISCONNECTING' and"
                + " next_run_at<=now() and (lease_until is null or lease_until<now())"))
      attempt((UUID) row.get("id"));
  }

  public void attempt(UUID id) {
    UUID owner = UUID.randomUUID();
    var rows =
        db.queryForList(
            "update connection set lease_owner=?,lease_until=now()+interval '5 minutes' where id=?"
                + " and provider='plaid' and status='DISCONNECTING' and next_run_at<=now() and"
                + " (lease_until is null or lease_until<now()) returning"
                + " encrypted_token,failure_count",
            owner,
            id);
    if (rows.isEmpty()) return;
    var row = rows.getFirst();
    try {
      client.call(
          "/item/remove",
          Map.of("access_token", vault.decrypt(id, (String) row.get("encrypted_token"))));
      db.update(
          "update connection set"
              + " status='DISCONNECTED',encrypted_token=null,cursor=null,failure_count=0,last_error=null,lease_owner=null,lease_until=null"
              + " where id=? and lease_owner=? and lease_until>now() and status='DISCONNECTING'",
          id,
          owner);
    } catch (RuntimeException failure) {
      int count = ((Number) row.get("failure_count")).intValue() + 1;
      long retry = failure instanceof FinancialProvider.ProviderFailure p ? p.retryAfterSeconds : 0;
      long seconds =
          Math.max(
              retry,
              Math.min(43200, 60L * (1L << Math.min(count, 9)))
                  + ThreadLocalRandom.current().nextLong(30));
      db.update(
          "update connection set failure_count=?,last_error='Provider revocation is not confirmed."
              + " Sync is stopped; Tyfi will retry while open. Review your Plaid Dashboard if"
              + " needed.',next_run_at=now()+?*interval '1 second',manual_after=now()+?*interval '1"
              + " second',lease_owner=null,lease_until=null where id=? and lease_owner=? and"
              + " status='DISCONNECTING'",
          count,
          seconds,
          seconds,
          id,
          owner);
    }
  }
}
