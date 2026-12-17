package local.household.finance;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ImportService {
  private final JdbcTemplate db;
  private final LedgerService ledger;
  private final RecurringService recurring;

  public ImportService(JdbcTemplate db, LedgerService ledger, RecurringService recurring) {
    this.db = db;
    this.ledger = ledger;
    this.recurring = recurring;
  }

  public record Result(UUID batch, int inserted, boolean alreadyImported) {}

  @Transactional(rollbackFor = Exception.class)
  public Result importCsv(UUID account, byte[] bytes) throws Exception {
    db.execute("select pg_advisory_xact_lock(418204)");
    var rows = db.queryForList("select currency from account where id=? for update", account);
    if (rows.isEmpty()) throw new IllegalArgumentException("Account not found");
    String currency = (String) rows.getFirst().get("currency");
    String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    var existing =
        db.queryForList(
            "select id,row_count from import_batch where account_id=? and file_hash=?",
            account,
            hash);
    if (!existing.isEmpty()) return new Result((UUID) existing.getFirst().get("id"), 0, true);
    UUID batch = UUID.randomUUID();
    var parsed = new ArrayList<FinancialProvider.Entry>();
    Set<String> ids = new HashSet<>();
    try (var parser =
        CSVFormat.DEFAULT
            .builder()
            .setHeader()
            .setSkipHeaderRecord(true)
            .setIgnoreEmptyLines(true)
            .get()
            .parse(
                new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8))) {
      if (!parser
          .getHeaderMap()
          .keySet()
          .containsAll(
              Set.of(
                  "external_id", "date", "description", "amount", "currency", "kind", "category")))
        throw new IllegalArgumentException(
            "CSV needs external_id,date,description,amount,currency,kind,category headers");
      for (var row : parser) {
        if (parsed.size() >= 10000)
          throw new IllegalArgumentException("Import limit is 10000 rows");
        String id = row.get("external_id").trim(), description = row.get("description").trim();
        if (id.isEmpty()
            || id.length() > 200
            || !ids.add(id)
            || description.isEmpty()
            || description.length() > 500)
          throw new IllegalArgumentException(
              "Each row needs a unique stable external_id and description");
        if (!currency.equals(row.get("currency")))
          throw new IllegalArgumentException("CSV currency must equal account currency");
        String kind = row.get("kind").trim();
        if (!Set.of("EXPENSE", "INCOME", "REFUND", "TRANSFER").contains(kind))
          throw new IllegalArgumentException("Invalid transaction kind");
        String category = row.get("category").trim();
        if (category.isEmpty()) category = categorize(description);
        if (db.queryForObject("select count(*) from category where id=?", Integer.class, category)
            == 0) throw new IllegalArgumentException("Unknown category: " + category);
        var amount = Money.parse(row.get("amount"));
        if (kind.equals("REFUND") && amount.signum() <= 0)
          throw new IllegalArgumentException("Refund amount must be positive");
        // Preserve raw CSV values in a separate source revision without constructing JSON manually.
        String raw =
            db.queryForObject(
                "select jsonb_build_object('row',?::text,'batch',?::text)::text",
                String.class,
                row.toString(),
                batch.toString());
        parsed.add(
            new FinancialProvider.Entry(
                "",
                id,
                null,
                LocalDate.parse(row.get("date")),
                description,
                amount,
                currency,
                "POSTED",
                kind,
                category,
                raw));
      }
    }
    db.update(
        "insert into import_batch(id,account_id,file_hash,row_count) values(?,?,?,?)",
        batch,
        account,
        hash,
        parsed.size());
    for (var e : parsed) ledger.upsert(account, "CSV", e, batch);
    ledger.detectTransfers();
    recurring.detect();
    return new Result(batch, parsed.size(), false);
  }

  static String categorize(String description) {
    String s = description.toLowerCase(Locale.ROOT);
    if (s.contains("grocery")
        || s.contains("whole foods")
        || s.contains("aldi")
        || s.contains("rewe")) return "groceries";
    if (s.contains("restaurant")) return "restaurants";
    return "uncategorized";
  }
}
