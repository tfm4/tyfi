package local.household.finance;

import java.math.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LedgerExtrasService {
  private final JdbcTemplate db;

  public LedgerExtrasService(JdbcTemplate db) {
    this.db = db;
  }

  public record Split(String amount, String category, String kind) {}

  public Map<String, Object> details(UUID id) {
    var rows = db.queryForList("select id,notes from ledger_transaction where id=?", id);
    if (rows.isEmpty()) throw new IllegalArgumentException("Transaction not found");
    var r = new LinkedHashMap<String, Object>(rows.getFirst());
    r.put(
        "tags",
        db.query(
            "select tag from transaction_tag where transaction_id=? order by tag",
            (rs, i) -> rs.getString(1),
            id));
    r.put(
        "splits",
        db.queryForList(
            "select amount::text as amount,category_id as category,kind from transaction_split"
                + " where transaction_id=? order by id",
            id));
    var links =
        db.queryForList("select expense_id from reimbursement_link where reimbursement_id=?", id);
    r.put("reimbursementOf", links.isEmpty() ? null : links.getFirst().get("expense_id"));
    var transfer =
        db.queryForList(
            "select case when left_id=? then right_id else left_id end as partner from"
                + " explicit_transfer where left_id=? or right_id=?",
            id,
            id,
            id);
    r.put("transferWith", transfer.isEmpty() ? null : transfer.getFirst().get("partner"));
    return r;
  }

  @Transactional
  public void edit(
      UUID id, String notes, List<String> tags, List<Split> splits, UUID reimbursement) {
    db.execute("select pg_advisory_xact_lock(418204)");
    var tx = db.queryForList("select * from ledger_transaction where id=? for update", id);
    if (tx.isEmpty()) throw new IllegalArgumentException("Transaction not found");
    var parent = tx.getFirst();
    if (!"POSTED".equals(parent.get("status")) || parent.get("duplicate_of") != null)
      throw new IllegalArgumentException("Edit a posted, nonduplicate transaction");
    if (notes != null && notes.length() > 2000 || tags.size() > 30 || splits.size() > 100)
      throw new IllegalArgumentException("Too many tags or split rows");
    var normalized = new TreeSet<String>();
    for (String tag : tags) {
      String t = tag.trim().toLowerCase(Locale.ROOT);
      if (t.isEmpty() || t.length() > 60)
        throw new IllegalArgumentException("Tags must contain 1–60 characters");
      normalized.add(t);
    }
    BigDecimal total = BigDecimal.ZERO;
    for (var split : splits) {
      if (!Set.of("EXPENSE", "INCOME", "TRANSFER", "REFUND").contains(split.kind()))
        throw new IllegalArgumentException("Invalid split kind");
      BigDecimal amount = Money.parse(split.amount());
      if ("REFUND".equals(split.kind()) && amount.signum() <= 0)
        throw new IllegalArgumentException("Refund components must be positive");
      total = total.add(amount);
    }
    if (!splits.isEmpty() && total.compareTo((BigDecimal) parent.get("amount")) != 0)
      throw new IllegalArgumentException(
          "Split amounts must exactly equal the original transaction");
    if (!splits.isEmpty()
        && ("TRANSFER".equals(parent.get("kind")) || reimbursement != null || hasReimbursement(id)))
      throw new IllegalArgumentException("Unlink reimbursements or transfers before splitting");
    revision(id, "MANUAL_EDIT");
    db.update("delete from transaction_split where transaction_id=?", id);
    db.update("delete from transaction_tag where transaction_id=?", id);
    db.update("delete from reimbursement_link where reimbursement_id=?", id);
    for (var split : splits)
      db.update(
          "insert into transaction_split(id,transaction_id,amount,category_id,kind)"
              + " values(?,?,?,?,?)",
          UUID.randomUUID(),
          id,
          Money.parse(split.amount()),
          split.category(),
          split.kind());
    for (String tag : normalized)
      db.update("insert into transaction_tag(transaction_id,tag) values(?,?)", id, tag);
    if (reimbursement != null) {
      var expenses =
          db.queryForList("select * from ledger_transaction where id=? for update", reimbursement);
      if (expenses.isEmpty()) throw new IllegalArgumentException("Original expense not found");
      var expense = expenses.getFirst();
      if (id.equals(reimbursement)
          || ((BigDecimal) parent.get("amount")).signum() <= 0
          || "TRANSFER".equals(parent.get("kind"))
          || !"POSTED".equals(expense.get("status"))
          || !"EXPENSE".equals(expense.get("kind"))
          || expense.get("duplicate_of") != null
          || !expense.get("currency").equals(parent.get("currency"))
          || ((BigDecimal) expense.get("amount")).signum() >= 0
          || db.queryForObject(
                  "select count(*) from transaction_split where transaction_id=?",
                  Integer.class,
                  reimbursement)
              > 0)
        throw new IllegalArgumentException(
            "Link an unsplit expense in the same currency to a positive reimbursement");
      BigDecimal existing =
          db.queryForObject(
              "select coalesce(sum(t.amount),0) from reimbursement_link r join ledger_transaction t"
                  + " on t.id=r.reimbursement_id where r.expense_id=?",
              BigDecimal.class,
              reimbursement);
      if (existing
              .add((BigDecimal) parent.get("amount"))
              .compareTo(((BigDecimal) expense.get("amount")).abs())
          > 0)
        throw new IllegalArgumentException("Reimbursements cannot exceed the original expense");
      db.update(
          "insert into reimbursement_link(reimbursement_id,expense_id) values(?,?)",
          id,
          reimbursement);
    }
    db.update(
        "update ledger_transaction set notes=?,needs_review=false,updated_at=now() where id=?",
        notes,
        id);
  }

  private boolean hasReimbursement(UUID id) {
    return db.queryForObject(
            "select count(*) from reimbursement_link where expense_id=? or reimbursement_id=?",
            Integer.class,
            id,
            id)
        > 0;
  }

  void revision(UUID id, String reason) {
    db.update(
        "insert into ledger_edit_revision(id,transaction_id,payload,reason) select"
            + " ?,?,jsonb_build_object('splits',(select"
            + " coalesce(jsonb_agg(to_jsonb(s)),'[]'::jsonb) from transaction_split s where"
            + " s.transaction_id=?),'reimbursements',(select"
            + " coalesce(jsonb_agg(to_jsonb(r)),'[]'::jsonb) from reimbursement_link r where"
            + " r.expense_id=? or r.reimbursement_id=?),'transfers',(select"
            + " coalesce(jsonb_agg(to_jsonb(x)),'[]'::jsonb) from explicit_transfer x where"
            + " x.left_id=? or x.right_id=?)),?",
        UUID.randomUUID(),
        id,
        id,
        id,
        id,
        id,
        id,
        reason);
  }

  @Transactional
  public void transfer(UUID left, UUID right, String rateText) {
    db.execute("select pg_advisory_xact_lock(418204)");
    if (left.equals(right)) throw new IllegalArgumentException("Choose different transactions");
    var rows =
        db.queryForList(
            "select * from ledger_transaction where id in (?,?) order by id for update",
            left,
            right);
    if (rows.size() != 2) throw new IllegalArgumentException("Both transactions must exist");
    var a = rows.stream().filter(t -> left.equals(t.get("id"))).findFirst().orElseThrow();
    var b = rows.stream().filter(t -> right.equals(t.get("id"))).findFirst().orElseThrow();
    BigDecimal x = (BigDecimal) a.get("amount"), y = (BigDecimal) b.get("amount");
    if (a.get("account_id").equals(b.get("account_id"))
        || x.signum() * y.signum() != -1
        || rows.stream()
            .anyMatch(
                t ->
                    !"POSTED".equals(t.get("status"))
                        || t.get("duplicate_of") != null
                        || "TRANSFER".equals(t.get("kind"))))
      throw new IllegalArgumentException(
          "Choose posted opposite inflow/outflow records from distinct accounts");
    if (a.get("currency").equals(b.get("currency")))
      throw new IllegalArgumentException("Use the same-currency transfer review flow");
    if (hasReimbursement(left)
        || hasReimbursement(right)
        || db.queryForObject(
                "select count(*) from transaction_split where transaction_id in (?,?)",
                Integer.class,
                left,
                right)
            > 0)
      throw new IllegalArgumentException(
          "Remove splits/reimbursement links before pairing a transfer");
    BigDecimal rate = y.abs().divide(x.abs(), 12, RoundingMode.HALF_EVEN);
    if (rateText != null
        && !rateText.isBlank()
        && Money.parse(rateText).subtract(rate).abs().compareTo(new BigDecimal("0.00000001")) > 0)
      throw new IllegalArgumentException(
          "Actual rate must equal the ratio of the two native amounts");
    db.update(
        "insert into explicit_transfer(id,left_id,right_id,actual_rate) values(?,?,?,?)",
        UUID.randomUUID(),
        left,
        right,
        rate);
    db.update(
        "update ledger_transaction set kind='TRANSFER',needs_review=false,updated_at=now() where id"
            + " in (?,?)",
        left,
        right);
  }
}
