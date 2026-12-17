package local.household.finance;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class SyncRunner {
  private final JdbcTemplate db;
  private final TokenVault vault;
  private final SyncApplier applier;
  private final Map<String, FinancialProvider> providers = new HashMap<>();

  public SyncRunner(
      JdbcTemplate db, TokenVault vault, SyncApplier applier, List<FinancialProvider> providers) {
    this.db = db;
    this.vault = vault;
    this.applier = applier;
    providers.forEach(p -> this.providers.put(p.id(), p));
  }

  public record State(
      String phase, java.time.Instant lastSuccessAt, java.time.Instant retryAt, String message) {}

  public State state(UUID id) {
    var rows =
        db.queryForList(
            "select status,last_success_at,next_run_at,last_error,lease_until>now() as running from"
                + " connection where id=?",
            id);
    if (rows.isEmpty()) throw new IllegalArgumentException("Connection not found.");
    var row = rows.getFirst();
    String phase =
        Set.of("DISCONNECTING", "DISCONNECTED").contains(row.get("status"))
            ? row.get("status").toString()
            : Boolean.TRUE.equals(row.get("running"))
                ? "RUNNING"
                : "REAUTH_REQUIRED".equals(row.get("status"))
                    ? "REAUTH_REQUIRED"
                    : "PAUSED".equals(row.get("status"))
                        ? "PAUSED"
                        : "ERROR".equals(row.get("status"))
                            ? "RETRY_SCHEDULED"
                            : row.get("last_success_at") != null ? "SYNCED" : "PENDING";
    return new State(
        phase,
        row.get("last_success_at") instanceof java.sql.Timestamp value ? value.toInstant() : null,
        row.get("next_run_at") instanceof java.sql.Timestamp value ? value.toInstant() : null,
        (String) row.get("last_error"));
  }

  @Scheduled(fixedDelay = 60000, initialDelay = 15000)
  public void scheduled() {
    for (var row :
        db.queryForList(
            "select id from connection where next_run_at<=now() and status not in"
                + " ('REAUTH_REQUIRED','PAUSED','DISCONNECTING','DISCONNECTED') and"
                + " (lease_until"
                + " is null"
                + " or lease_until<now())")) run((UUID) row.get("id"), false);
  }

  public boolean run(UUID id, boolean manual) {
    UUID job = UUID.randomUUID();
    String timing = manual ? "manual_after" : "next_run_at";
    var rows =
        db.queryForList(
            "update connection set lease_until=now()+interval '5 minutes',lease_owner=? where id=?"
                + " and status not in ('REAUTH_REQUIRED','PAUSED','DISCONNECTING','DISCONNECTED')"
                + " and "
                + timing
                + "<=now() and (lease_until is null or lease_until<now()) returning *",
            job,
            id);
    if (rows.isEmpty()) return false;
    var row = rows.getFirst();
    db.update(
        "update sync_history set status='FAILED',finished_at=now(),message='Interrupted"
            + " synchronization; retrying' where connection_id=? and status='RUNNING'",
        id);
    db.update("insert into sync_history(id,connection_id,status) values(?,?,'RUNNING')", job, id);
    try {
      var provider = providers.get(row.get("provider").toString());
      if (provider == null) throw new FinancialProvider.ProviderFailure(false, 3600);
      FinancialProvider.Delta delta;
      var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
      var task =
          executor.submit(
              () ->
                  provider.fetch(
                      id,
                      vault.decrypt(id, (String) row.get("encrypted_token")),
                      (String) row.get("cursor")));
      try {
        delta = task.get(90, java.util.concurrent.TimeUnit.SECONDS);
      } catch (java.util.concurrent.ExecutionException wrapped) {
        if (wrapped.getCause() instanceof RuntimeException cause) throw cause;
        throw wrapped;
      } finally {
        task.cancel(true);
        executor.shutdownNow();
      }
      applier.apply(id, job, delta);
      return true;
    } catch (Exception failure) {
      boolean reauth = failure instanceof FinancialProvider.ProviderFailure f && f.reauthorize;
      long retry = failure instanceof FinancialProvider.ProviderFailure f ? f.retryAfterSeconds : 0;
      int count = ((Number) row.get("failure_count")).intValue() + 1;
      long seconds =
          Math.max(
              retry,
              Math.min(43200, 60L * (1L << Math.min(count, 9)))
                  + ThreadLocalRandom.current().nextLong(30));
      String message =
          reauth
              ? "Connection authorization expired. Reconnect your provider."
              : "Synchronization failed. Stored data remains available; a retry is scheduled.";
      db.update(
          "update connection set status=?,failure_count=?,last_error=?,next_run_at=now()+?*interval"
              + " '1 second',manual_after=now()+?*interval '1"
              + " second',lease_until=null,lease_owner=null where id=? and lease_owner=?",
          reauth ? "REAUTH_REQUIRED" : "ERROR",
          count,
          message,
          seconds,
          seconds,
          id,
          job);
      db.update(
          "update sync_history set status='FAILED',finished_at=now(),message=? where id=?",
          message,
          job);
      return false;
    }
  }
}
