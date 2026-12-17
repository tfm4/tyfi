package local.household.finance;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LedgerService {
  private final JdbcTemplate db;
  private final LedgerExtrasService extras;

  public LedgerService(JdbcTemplate db, LedgerExtrasService extras) {
    this.db = db;
    this.extras = extras;
  }

  @Transactional
  public void categorize(UUID id, String category, String notes, String ruleText) {
    db.execute("select pg_advisory_xact_lock(418204)");
    var transactions =
        db.queryForList("select description from ledger_transaction where id=? for update", id);
    if (transactions.isEmpty()) throw new IllegalArgumentException("Transaction not found.");
    if (category == null
        || db.queryForObject("select count(*) from category where id=?", Integer.class, category)
            != 1) throw new IllegalArgumentException("Choose a valid category.");
    UUID rule = null;
    int priority = 0;
    String text = ruleText == null ? null : ruleText.trim();
    if (text != null) {
      if (text.length() < 2
          || text.length() > 200
          || !Boolean.TRUE.equals(
              db.queryForObject(
                  "select position(lower(?) in lower(?))>0",
                  Boolean.class,
                  text,
                  transactions.getFirst().get("description"))))
        throw new IllegalArgumentException(
            "Rule text must contain 2–200 characters and match this transaction's description.");
      Integer minimum =
          db.queryForObject(
              "select coalesce(min(priority),100) from categorization_rule where enabled",
              Integer.class);
      if (minimum == Integer.MIN_VALUE)
        throw new IllegalArgumentException(
            "Review existing rule priorities before adding this rule.");
      priority = minimum - 1;
      var matches =
          db.queryForList(
              "select id from categorization_rule where lower(btrim(contains_text))=lower(?) order"
                  + " by enabled desc,priority,id limit 1 for update",
              text);
      rule = matches.isEmpty() ? UUID.randomUUID() : (UUID) matches.getFirst().get("id");
    }
    db.update(
        "insert into ledger_edit_revision(id,transaction_id,payload,reason) select"
            + " ?,id,jsonb_build_object('previousCategory',category_id,'previousManual',category_manual,'previousNotes',notes,'newCategory',?::text,'newNotes',coalesce(?::text,notes),'ruleMatch',?::text,'ruleBefore',(select"
            + " to_jsonb(r) from categorization_rule r where r.id=?)),'CATEGORY_CHANGED' from"
            + " ledger_transaction where id=?",
        UUID.randomUUID(),
        category,
        notes,
        text,
        rule,
        id);
    db.update(
        "update ledger_transaction set"
            + " category_id=?,category_manual=true,notes=coalesce(?,notes),updated_at=now() where"
            + " id=?",
        category,
        notes,
        id);
    if (rule != null) {
      db.update(
          "insert into categorization_rule(id,contains_text,category_id,priority,enabled)"
              + " values(?,?,?,?,true) on conflict(id) do update set"
              + " contains_text=excluded.contains_text,category_id=excluded.category_id,priority=excluded.priority,enabled=true",
          rule,
          text,
          category,
          priority);
    }
  }

  @Transactional
  public void upsert(UUID account, String source, FinancialProvider.Entry e, UUID batch) {
    Money.parse(e.amount().toPlainString());
    db.execute("select pg_advisory_xact_lock(418204)");
    // A provider's explicit pending reference identifies the same purchase, not a fuzzy match.
    // Keep its normalized UUID, notes and manual category when its stable posted ID arrives.
    if (e.pendingId() != null && !e.pendingId().equals(e.id())) {
      db.update(
          """
          update ledger_transaction set external_id=?,pending_external_id=?
          where account_id=? and source=? and external_id=? and status in ('PENDING','REMOVED')
          and not exists(select 1 from ledger_transaction where account_id=? and source=? and external_id=?)
          """,
          e.id(),
          e.pendingId(),
          account,
          source,
          e.pendingId(),
          account,
          source,
          e.id());
    }
    var previous =
        db.queryForList(
            "select id,amount,status,kind,original_kind,booked_on from ledger_transaction where"
                + " account_id=? and source=? and external_id=? for update",
            account,
            source,
            e.id());
    if (!previous.isEmpty()) {
      var old = previous.getFirst();
      boolean corrected =
          !old.get("original_kind").equals(e.kind())
              || ((java.math.BigDecimal) old.get("amount")).compareTo(e.amount()) != 0
              || !old.get("status").equals(e.status())
              || !old.get("booked_on").equals(java.sql.Date.valueOf(e.date()));
      if (corrected) {
        invalidateFinancialEdits((UUID) old.get("id"));
        invalidateDuplicates((UUID) old.get("id"));
        if (old.get("kind").equals("TRANSFER")) invalidateTransfer((UUID) old.get("id"));
      }
    }
    var rules =
        db.queryForList(
            "select category_id from categorization_rule where enabled and"
                + " position(lower(contains_text) in lower(?))>0 order by priority,id limit 1",
            e.description());
    String category = rules.isEmpty() ? e.category() : (String) rules.getFirst().get("category_id");
    String currency =
        db.queryForObject("select currency from account where id=?", String.class, account);
    if (!e.currency().equals(currency))
      throw new IllegalArgumentException("Transaction currency must match its account");
    db.update(
        "insert into raw_transaction_revision(id,account_id,source,external_id,payload)"
            + " values(?,?,?,?,?::jsonb)",
        UUID.randomUUID(),
        account,
        source,
        e.id(),
        e.rawJson());
    if (e.pendingId() != null) remove(account, source, e.pendingId());
    db.update(
        """
        insert into ledger_transaction(id,account_id,source,external_id,pending_external_id,booked_on,description,merchant,amount,currency,status,kind,original_kind,category_id,import_batch_id)
        values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) on conflict(account_id,source,external_id) do update set
        booked_on=excluded.booked_on,description=excluded.description,merchant=excluded.merchant,amount=excluded.amount,
        status=excluded.status,original_kind=excluded.original_kind,kind=case when ledger_transaction.kind='TRANSFER' then 'TRANSFER' else excluded.kind end,
        category_id=case when ledger_transaction.category_manual then ledger_transaction.category_id else excluded.category_id end,updated_at=now()
        """,
        UUID.randomUUID(),
        account,
        source,
        e.id(),
        e.pendingId(),
        e.date(),
        e.description(),
        normalizeMerchant(e.description()),
        e.amount(),
        e.currency(),
        e.status(),
        e.kind(),
        e.kind(),
        category,
        batch);
  }

  @Transactional
  public void detectTransfers() {
    db.update(
        """
        insert into transfer_candidate(id,left_id,right_id)
        select gen_random_uuid(),least(a.id,b.id),greatest(a.id,b.id) from ledger_transaction a join ledger_transaction b
         on a.account_id<>b.account_id and a.currency=b.currency and a.amount=-b.amount
         and b.amount<0 and b.booked_on between a.booked_on-3 and a.booked_on+3
        where a.amount>0 and a.status='POSTED' and b.status='POSTED' and a.duplicate_of is null and b.duplicate_of is null and a.kind<>'TRANSFER' and b.kind<>'TRANSFER'
        on conflict(left_id,right_id) do nothing
        """);
    // Compare distinct source partitions explicitly. A self-join on source inequality can
    // compare billions of identical same-source purchases before rejecting them.
    var sources =
        db.queryForList(
            "select distinct source from ledger_transaction where status='POSTED' and duplicate_of"
                + " is null order by source",
            String.class);
    for (int i = 0; i < sources.size(); i++) {
      for (int j = i + 1; j < sources.size(); j++) {
        db.update(
            """
            insert into duplicate_candidate(id,left_id,right_id)
            select gen_random_uuid(),least(a.id,b.id),greatest(a.id,b.id)
            from ledger_transaction a join ledger_transaction b
             on a.account_id=b.account_id and a.currency=b.currency and a.amount=b.amount
             and b.booked_on between a.booked_on-3 and a.booked_on+3 and a.merchant=b.merchant
            where a.source=? and b.source=? and a.status='POSTED' and b.status='POSTED'
             and a.duplicate_of is null and b.duplicate_of is null
            on conflict(left_id,right_id) do nothing
            """,
            sources.get(i),
            sources.get(j));
      }
    }
  }

  private static String normalizeMerchant(String description) {
    String value = description.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    return value.substring(
        0, value.offsetByCodePoints(0, Math.min(200, value.codePointCount(0, value.length()))));
  }

  private void invalidateFinancialEdits(UUID transaction) {
    int affected =
        db.queryForObject(
            "select (select count(*) from transaction_split where transaction_id=?)+(select"
                + " count(*) from reimbursement_link where expense_id=? or"
                + " reimbursement_id=?)+(select count(*) from explicit_transfer where left_id=? or"
                + " right_id=?)",
            Integer.class,
            transaction,
            transaction,
            transaction,
            transaction,
            transaction);
    if (affected == 0) return;
    extras.revision(transaction, "SOURCE_CORRECTION");
    for (var pair :
        db.queryForList(
            "select left_id,right_id from explicit_transfer where left_id=? or right_id=?",
            transaction,
            transaction))
      db.update(
          "update ledger_transaction set kind=original_kind,needs_review=true where id in (?,?)",
          pair.get("left_id"),
          pair.get("right_id"));
    db.update(
        "update ledger_transaction set needs_review=true where id in (select reimbursement_id from"
            + " reimbursement_link where expense_id=? or reimbursement_id=?)",
        transaction,
        transaction);
    db.update("delete from transaction_split where transaction_id=?", transaction);
    db.update(
        "delete from reimbursement_link where expense_id=? or reimbursement_id=?",
        transaction,
        transaction);
    db.update(
        "delete from explicit_transfer where left_id=? or right_id=?", transaction, transaction);
    db.update("update ledger_transaction set needs_review=true where id=?", transaction);
  }

  private void invalidateDuplicates(UUID transaction) {
    var pairs =
        db.queryForList(
            "select id,left_id,right_id from duplicate_candidate where status='CONFIRMED' and"
                + " (left_id=? or right_id=?) for update",
            transaction,
            transaction);
    for (var pair : pairs) {
      db.update(
          "update ledger_transaction set duplicate_of=null where id in (?,?)",
          pair.get("left_id"),
          pair.get("right_id"));
      db.update("update duplicate_candidate set status='REJECTED' where id=?", pair.get("id"));
    }
  }

  private void invalidateTransfer(UUID transaction) {
    for (var match :
        db.queryForList(
            "select id,left_id,right_id from transfer_candidate where status='CONFIRMED' and"
                + " (left_id=? or right_id=?) for update",
            transaction,
            transaction)) {
      db.update(
          "update ledger_transaction set kind=original_kind,updated_at=now() where id in (?,?)",
          match.get("left_id"),
          match.get("right_id"));
      db.update("update transfer_candidate set status='REJECTED' where id=?", match.get("id"));
    }
  }

  @Transactional
  public void remove(UUID account, String source, String externalId) {
    db.execute("select pg_advisory_xact_lock(418204)");
    for (UUID id :
        db.query(
            "select id from ledger_transaction where account_id=? and source=? and external_id=?",
            (rs, i) -> rs.getObject(1, UUID.class),
            account,
            source,
            externalId)) {
      invalidateFinancialEdits(id);
      invalidateTransfer(id);
      invalidateDuplicates(id);
      db.update("update ledger_transaction set status='REMOVED',updated_at=now() where id=?", id);
    }
  }

  @Transactional
  public void confirmDuplicate(UUID candidate, UUID keep) {
    db.execute("select pg_advisory_xact_lock(418204)");
    var rows =
        db.queryForList(
            "select left_id,right_id from duplicate_candidate where id=? and status='SUGGESTED' for"
                + " update",
            candidate);
    if (rows.isEmpty()) throw new IllegalArgumentException("Duplicate suggestion unavailable");
    var row = rows.getFirst();
    UUID left = (UUID) row.get("left_id"), right = (UUID) row.get("right_id");
    if (!keep.equals(left) && !keep.equals(right))
      throw new IllegalArgumentException("Choose a transaction in this pair");
    UUID discard = keep.equals(left) ? right : left;
    var tx =
        db.queryForList(
            "select account_id,currency,amount,status,duplicate_of from ledger_transaction where id"
                + " in (?,?) for update",
            keep,
            discard);
    if (tx.size() != 2
        || tx.stream()
            .anyMatch(t -> t.get("duplicate_of") != null || !"POSTED".equals(t.get("status")))
        || !tx.get(0).get("account_id").equals(tx.get(1).get("account_id"))
        || !tx.get(0).get("currency").equals(tx.get(1).get("currency"))
        || ((java.math.BigDecimal) tx.get(0).get("amount"))
                .compareTo((java.math.BigDecimal) tx.get(1).get("amount"))
            != 0)
      throw new IllegalArgumentException("Duplicate records have changed; review again");
    invalidateTransfer(discard);
    db.update("update ledger_transaction set duplicate_of=? where id=?", keep, discard);
    db.update("update duplicate_candidate set status='CONFIRMED' where id=?", candidate);
    db.update(
        "insert into audit_event(id,action,entity_id) values(?,'DUPLICATE_CONFIRMED',?)",
        UUID.randomUUID(),
        candidate);
  }

  @Transactional
  public void confirmTransfer(UUID id) {
    // Global transaction advisory lock prevents one transaction joining two confirmed pairs.
    db.execute("select pg_advisory_xact_lock(418204)");
    var rows =
        db.queryForList(
            "select left_id,right_id from transfer_candidate where id=? and status='SUGGESTED' for"
                + " update",
            id);
    if (rows.isEmpty()) throw new IllegalArgumentException("Transfer suggestion is unavailable");
    Object a = rows.getFirst().get("left_id"), b = rows.getFirst().get("right_id");
    if (db.queryForObject(
            "select (select count(*) from transaction_split where transaction_id in (?,?))+(select"
                + " count(*) from reimbursement_link where reimbursement_id in (?,?) or expense_id"
                + " in (?,?))",
            Integer.class,
            a,
            b,
            a,
            b,
            a,
            b)
        > 0)
      throw new IllegalArgumentException(
          "Remove splits or reimbursement links before confirming a transfer");
    if (db.queryForObject(
            "select (select count(*) from transaction_split where transaction_id in (?,?))+(select"
                + " count(*) from reimbursement_link where expense_id in (?,?) or reimbursement_id"
                + " in (?,?))",
            Integer.class,
            a,
            b,
            a,
            b,
            a,
            b)
        > 0)
      throw new IllegalArgumentException(
          "Remove splits or reimbursement links before confirming a transfer");
    var tx =
        db.queryForList(
            "select id,account_id,currency,amount,status,kind,duplicate_of from ledger_transaction"
                + " where id in (?,?) for update",
            a,
            b);
    if (tx.size() != 2
        || tx.stream()
            .anyMatch(
                t ->
                    t.get("duplicate_of") != null
                        || !"POSTED".equals(t.get("status"))
                        || "TRANSFER".equals(t.get("kind"))))
      throw new IllegalArgumentException("Transfer is no longer eligible");
    if (tx.get(0).get("account_id").equals(tx.get(1).get("account_id"))
        || !tx.get(0).get("currency").equals(tx.get(1).get("currency"))
        || ((java.math.BigDecimal) tx.get(0).get("amount"))
                .add((java.math.BigDecimal) tx.get(1).get("amount"))
                .signum()
            != 0) throw new IllegalArgumentException("Transfer amounts do not match");
    db.update(
        "update ledger_transaction set kind='TRANSFER',updated_at=now() where id in (?,?)", a, b);
    db.update("update transfer_candidate set status='CONFIRMED' where id=?", id);
    db.update(
        "insert into audit_event(id,action,entity_id) values(?,'TRANSFER_CONFIRMED',?)",
        UUID.randomUUID(),
        id);
  }
}
