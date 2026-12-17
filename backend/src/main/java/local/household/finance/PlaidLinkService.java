package local.household.finance;

import java.net.URI;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** Every remote call is outside a DB transaction. Durable, fenced polling never exposes tokens. */
@Service
public class PlaidLinkService {
  private final JdbcTemplate db;
  private final TokenVault vault;
  private final PlaidClient client;
  private final TransactionTemplate tx;

  public PlaidLinkService(
      JdbcTemplate db, TokenVault vault, PlaidClient client, TransactionTemplate tx) {
    this.db = db;
    this.vault = vault;
    this.client = client;
    this.tx = tx;
  }

  public record Link(
      UUID id,
      String state,
      String url,
      Instant expiresAt,
      UUID connectionId,
      String errorCode,
      String message) {}

  public Link current() {
    var rows =
        db.queryForList(
            "select * from plaid_link_session where state in ('CREATING','WAITING') order by"
                + " created_at desc limit 1");
    return rows.isEmpty() ? null : view(rows.getFirst());
  }

  public Link start(UUID reconnect) {
    if (!client.configured())
      throw new IllegalArgumentException("Plaid is not configured on this computer.");
    expire();
    UUID id = UUID.randomUUID();
    String access =
        tx.execute(
            status -> {
              db.execute("select pg_advisory_xact_lock(418204)");
              String token = null;
              if (reconnect != null) {
                var rows =
                    db.queryForList(
                        "select encrypted_token from connection where id=? and provider='plaid' and"
                            + " status='REAUTH_REQUIRED' for update",
                        reconnect);
                if (rows.isEmpty())
                  throw new IllegalArgumentException(
                      "This connection does not need reauthorization.");
                token = vault.decrypt(reconnect, (String) rows.getFirst().get("encrypted_token"));
              }
              db.update(
                  "insert into plaid_link_session(id,state,expires_at,connection_id)"
                      + " values(?,'CREATING',now()+interval '30 minutes',?)",
                  id,
                  reconnect);
              return token;
            });
    try {
      Map<String, Object> request = new HashMap<>();
      request.put("client_name", "Tyfi");
      request.put("country_codes", List.of("US"));
      request.put("language", "en");
      // Preserve the established Plaid identity for returning households.
      request.put("user", Map.of("client_user_id", "hearth-household"));
      request.put("hosted_link", Map.of("is_mobile_app", false));
      if (access != null) request.put("access_token", access);
      else {
        request.put("products", List.of("transactions"));
        request.put("transactions", Map.of("days_requested", 730));
      }
      JsonNode result = client.call("/link/token/create", request);
      String url = result.path("hosted_link_url").asString("");
      URI uri = URI.create(url);
      if (!"https".equals(uri.getScheme())
          || !"secure.plaid.com".equals(uri.getHost())
          || uri.getUserInfo() != null
          || uri.getPort() != -1
          || !uri.getPath().startsWith("/hl/"))
        throw new FinancialProvider.ProviderFailure(false, 300);
      Instant expiration = Instant.parse(result.path("expiration").asString());
      String state =
          PlaidClient.JSON.writeValueAsString(
              Map.of("linkToken", result.path("link_token").asString(), "url", url));
      db.update(
          "update plaid_link_session set encrypted_state=?,state='WAITING',expires_at=? where id=?"
              + " and state='CREATING'",
          vault.encrypt(id, state),
          Timestamp.from(expiration),
          id);
      return get(id);
    } catch (RuntimeException failure) {
      db.update("update plaid_link_session set state='FAILED',encrypted_state=null where id=?", id);
      throw failure;
    }
  }

  public Link poll(UUID id) {
    expire();
    UUID owner = UUID.randomUUID();
    var leased =
        db.queryForList(
            "update plaid_link_session set lease_owner=?,lease_until=now()+interval '2"
                + " minutes',poll_after=now()+interval '5 seconds' where id=? and state='WAITING'"
                + " and poll_after<=now() and (lease_until is null or lease_until<now()) returning"
                + " *",
            owner,
            id);
    if (leased.isEmpty()) return get(id);
    var row = leased.getFirst();
    try {
      JsonNode state =
          PlaidClient.JSON.readTree(vault.decrypt(id, (String) row.get("encrypted_state")));
      String access = state.path("accessToken").asString("");
      String item = state.path("itemId").asString("");
      UUID reconnect = (UUID) row.get("connection_id");
      if (access.isEmpty()) {
        var result =
            client.call(
                "/link/token/get", Map.of("link_token", state.path("linkToken").asString()));
        String publicToken = "";
        boolean updateFinished = false;
        String failureCode = "";
        for (var session : result.path("link_sessions")) {
          for (var added : session.path("results").path("item_add_results")) {
            String found = added.path("public_token").asString("");
            if (!found.isEmpty()) {
              if (!publicToken.isEmpty() && !publicToken.equals(found))
                throw new FinancialProvider.ProviderFailure(false, 300);
              publicToken = found;
            }
          }
          String legacy = session.path("on_success").path("public_token").asString("");
          if (publicToken.isEmpty()) publicToken = legacy;
          // Update mode succeeds without a new public token; require an explicit success event.
          for (var event : session.path("events")) {
            if ("HANDOFF".equals(event.path("event_name").asString())) updateFinished = true;
            String code = event.path("event_metadata").path("error_code").asString("");
            if ("ERROR".equals(event.path("event_name").asString())
                && Set.of("MFA_NOT_SUPPORTED", "ITEM_NOT_SUPPORTED").contains(code))
              failureCode = code;
          }
          if (session.path("on_success").isObject()) updateFinished = true;
          var exit =
              session.path("exit").isObject() ? session.path("exit") : session.path("on_exit");
          String code = exit.path("error").path("error_code").asString("");
          if (Set.of(
                  "MFA_NOT_SUPPORTED",
                  "ITEM_NOT_SUPPORTED",
                  "INVALID_CREDENTIALS",
                  "INVALID_MFA",
                  "PASSWORD_RESET_REQUIRED")
              .contains(code)) failureCode = code;
        }
        if (publicToken.isEmpty() && !updateFinished && !failureCode.isEmpty()) {
          String message =
              failureCode.equals("MFA_NOT_SUPPORTED")
                  ? "Plaid cannot connect using this account's authentication method. Changing"
                      + " Tyfi's phone country or using guest mode will not resolve this error."
                      + " Use manual entry/CSV for now, or review the failed connection in your"
                      + " Plaid Dashboard."
                  : "Plaid could not authorize this account. Review the connection in your Plaid"
                      + " Dashboard or try again after resolving the bank's sign-in"
                      + " requirements.";
          var sanitized = PlaidClient.JSON.createObjectNode();
          sanitized.put("linkToken", state.path("linkToken").asString());
          sanitized.put("url", state.path("url").asString());
          sanitized.put("errorCode", failureCode);
          sanitized.put("message", message);
          // Keep this session resumable if the user returns to Link and resolves the error.
          db.update(
              "update plaid_link_session set encrypted_state=? where id=? and lease_owner=? and"
                  + " lease_until>now()",
              vault.encrypt(id, PlaidClient.JSON.writeValueAsString(sanitized)),
              id,
              owner);
          return get(id);
        }
        if (reconnect != null) {
          if (!updateFinished) return get(id);
          String existingToken =
              vault.decrypt(
                  reconnect,
                  db.queryForObject(
                      "select encrypted_token from connection where id=? and provider='plaid'",
                      String.class,
                      reconnect));
          var checked =
              client.call("/item/get", Map.of("access_token", existingToken)).path("item");
          if (!checked.path("error").isNull() && !checked.path("error").isMissingNode())
            throw new FinancialProvider.ProviderFailure(true, 60);
          return tx.execute(
              status -> {
                lock(id, owner);
                if (db.update(
                        "update connection set"
                            + " status='CONNECTED',failure_count=0,last_error=null,next_run_at=now(),manual_after=now()"
                            + " where id=? and provider='plaid' and status='REAUTH_REQUIRED'",
                        reconnect)
                    != 1)
                  throw new IllegalArgumentException(
                      "Connection changed; refresh before reconnecting.");
                db.update(
                    "update plaid_link_session set"
                        + " state='CONNECTED',encrypted_state=null,lease_owner=null,lease_until=null"
                        + " where id=?",
                    id);
                return get(id);
              });
        }
        if (publicToken.isEmpty()) return get(id);
        var exchange =
            client.call("/item/public_token/exchange", Map.of("public_token", publicToken));
        access = exchange.path("access_token").asString("");
        item = PlaidClient.required(exchange, "item_id");
        if (access.isBlank()) throw new FinancialProvider.ProviderFailure(false, 300);
        var next = PlaidClient.JSON.createObjectNode();
        next.put("accessToken", access);
        next.put("itemId", item);
        String encrypted = vault.encrypt(id, PlaidClient.JSON.writeValueAsString(next));
        // Preserve the exchanged token before the next remote call; failures can resume without
        // exchanging again.
        if (db.update(
                "update plaid_link_session set encrypted_state=? where id=? and lease_owner=? and"
                    + " lease_until>now() and state='WAITING'",
                encrypted,
                id,
                owner)
            != 1) {
          client.call("/item/remove", Map.of("access_token", access));
          throw new IllegalArgumentException("The linking session has ended.");
        }
      }
      var info = client.call("/item/get", Map.of("access_token", access)).path("item");
      String institution = PlaidClient.required(info, "institution_id");
      if (!item.equals(PlaidClient.required(info, "item_id")))
        throw new FinancialProvider.ProviderFailure(false, 300);
      var institutionInfo =
          client
              .call(
                  "/institutions/get_by_id",
                  Map.of("institution_id", institution, "country_codes", List.of("US")))
              .path("institution");
      String name = PlaidClient.required(institutionInfo, "name");
      if (!db.queryForList(
              "select id from connection where provider='plaid' and provider_institution_id=?",
              institution)
          .isEmpty()) {
        client.call("/item/remove", Map.of("access_token", access));
        db.update(
            "update plaid_link_session set state='FAILED',encrypted_state=null where id=? and"
                + " lease_owner=?",
            id,
            owner);
        throw new IllegalArgumentException(
            "This institution is already connected. Its extra authorization was removed to avoid"
                + " duplicate balances. Use the existing connection.");
      }
      String token = access;
      String itemId = item;
      return tx.execute(
          status -> {
            db.execute("select pg_advisory_xact_lock(418204)");
            lock(id, owner);
            UUID connection = UUID.randomUUID();
            var existing =
                db.queryForList(
                    "select id from connection where provider='plaid' and"
                        + " provider_institution_id=?",
                    institution);
            if (!existing.isEmpty())
              throw new IllegalArgumentException(
                  "This institution is already connected. Use its existing connection to avoid"
                      + " duplicate balances.");
            String encrypted = vault.encrypt(connection, token);
            db.update(
                "insert into"
                    + " connection(id,provider,label,encrypted_token,provider_institution_id,provider_item_id)"
                    + " values(?,'plaid',?,?,?,?)",
                connection,
                name.substring(0, Math.min(160, name.length())),
                encrypted,
                institution,
                itemId);
            db.update(
                "insert into institution(id,name) values(?,?) on conflict(name) do nothing",
                UUID.randomUUID(),
                name.substring(0, Math.min(160, name.length())));
            db.update(
                "update plaid_link_session set"
                    + " state='CONNECTED',connection_id=?,encrypted_state=null,lease_owner=null,lease_until=null"
                    + " where id=?",
                connection,
                id);
            return get(id);
          });
    } finally {
      db.update(
          "update plaid_link_session set lease_owner=null,lease_until=null where id=? and"
              + " lease_owner=?",
          id,
          owner);
    }
  }

  public void cancel(UUID id) {
    // Do not discard an exchanged access token while it is being persisted/retried.
    tx.executeWithoutResult(
        status -> {
          var rows =
              db.queryForList(
                  "select encrypted_state,lease_until from plaid_link_session where id=? and state"
                      + " in ('CREATING','WAITING') for update",
                  id);
          if (rows.isEmpty()) return;
          var row = rows.getFirst();
          if (row.get("lease_until") != null
              && ((Timestamp) row.get("lease_until")).toInstant().isAfter(Instant.now()))
            throw new IllegalArgumentException("Linking is being checked. Try again in a moment.");
          if (row.get("encrypted_state") != null
              && PlaidClient.JSON
                  .readTree(vault.decrypt(id, (String) row.get("encrypted_state")))
                  .has("accessToken"))
            throw new IllegalArgumentException(
                "Authorization completed. Check completion again to save the connection.");
          db.update(
              "update plaid_link_session set state='EXPIRED',encrypted_state=null where id=?", id);
        });
  }

  private void expire() {
    // Retain exchanged tokens for recovery until saved; other pending links expire normally.
    for (var row :
        db.queryForList(
            "select id,encrypted_state from plaid_link_session where state in"
                + " ('CREATING','WAITING') and expires_at<now() and (lease_until is null or"
                + " lease_until<now())")) {
      UUID id = (UUID) row.get("id");
      if (row.get("encrypted_state") != null
          && PlaidClient.JSON
              .readTree(vault.decrypt(id, (String) row.get("encrypted_state")))
              .has("accessToken")) continue;
      db.update(
          "update plaid_link_session set state='EXPIRED',encrypted_state=null where id=? and"
              + " encrypted_state is not distinct from ? and expires_at<now() and (lease_until is"
              + " null or lease_until<now())",
          id,
          row.get("encrypted_state"));
    }
    db.update(
        "delete from plaid_link_session where state in ('EXPIRED','FAILED','CONNECTED') and"
            + " created_at<now()-interval '1 day'");
  }

  private void lock(UUID id, UUID owner) {
    if (db.queryForList(
            "select id from plaid_link_session where id=? and lease_owner=? and lease_until>now()"
                + " and state='WAITING' for update",
            id,
            owner)
        .isEmpty()) throw new IllegalArgumentException("The linking session has ended.");
  }

  private Link get(UUID id) {
    var rows = db.queryForList("select * from plaid_link_session where id=?", id);
    if (rows.isEmpty()) throw new IllegalArgumentException("The linking session has ended.");
    return view(rows.getFirst());
  }

  private Link view(Map<String, Object> row) {
    UUID id = (UUID) row.get("id");
    String url = null;
    if ("WAITING".equals(row.get("state")) && row.get("encrypted_state") != null)
      url =
          PlaidClient.JSON
              .readTree(vault.decrypt(id, (String) row.get("encrypted_state")))
              .path("url")
              .asString(null);
    return new Link(
        id,
        (String) row.get("state"),
        url,
        ((Timestamp) row.get("expires_at")).toInstant(),
        (UUID) row.get("connection_id"),
        row.get("encrypted_state") != null
            ? PlaidClient.JSON
                .readTree(vault.decrypt(id, (String) row.get("encrypted_state")))
                .path("errorCode")
                .asString(null)
            : null,
        row.get("encrypted_state") != null
            ? PlaidClient.JSON
                .readTree(vault.decrypt(id, (String) row.get("encrypted_state")))
                .path("message")
                .asString(null)
            : null);
  }
}
