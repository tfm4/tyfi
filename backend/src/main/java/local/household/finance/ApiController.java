package local.household.finance;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.time.Instant;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class ApiController {
  private final JdbcTemplate db;
  private final AccountService accounts;
  private final ReportingService reports;
  private final ImportService imports;
  private final SyncRunner sync;
  private final LedgerService ledger;

  public ApiController(
      JdbcTemplate db,
      AccountService accounts,
      ReportingService reports,
      ImportService imports,
      SyncRunner sync,
      LedgerService ledger) {
    this.db = db;
    this.accounts = accounts;
    this.reports = reports;
    this.imports = imports;
    this.sync = sync;
    this.ledger = ledger;
  }

  @GetMapping("/csrf")
  public Map<String, String> csrf(CsrfToken token) {
    return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
  }

  @GetMapping("/session")
  public Map<String, String> session(Principal principal) {
    return Map.of("username", principal.getName());
  }

  @PostMapping("/session/extend")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void extendSession() {
    // SessionDeadline renews an authenticated, unexpired session; Spring enforces CSRF.
  }

  @GetMapping("/dashboard")
  public Map<String, Object> dashboard() {
    return reports.dashboard();
  }

  @GetMapping("/accounts")
  public List<Map<String, Object>> accounts() {
    return db.queryForList(
        """
        select a.id,a.name,a.type,a.currency,a.owner_label,a.balance::text as balance,a.credit_balance::text as credit_balance,a.available_balance::text as available_balance,
        a.source,a.balance_source,a.included,a.archived,a.balance_as_of,i.name as institution,c.last_success_at,c.status as connection_status
        from account a left join institution i on i.id=a.institution_id left join connection c on c.id=a.connection_id order by a.archived,a.name
        """);
  }

  @PostMapping("/accounts")
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, UUID> create(@Valid @RequestBody AccountService.CreateAccount request) {
    return Map.of("id", accounts.create(request));
  }

  @PutMapping("/accounts/{id}/balance")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void balance(
      @PathVariable UUID id, @Valid @RequestBody AccountService.BalanceUpdate request) {
    accounts.updateBalance(id, request);
  }

  public record Archive(boolean archived) {}

  @PutMapping("/accounts/{id}/archive")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void archive(@PathVariable UUID id, @RequestBody Archive request) {
    accounts.archive(id, request.archived());
  }

  @GetMapping("/categories")
  public List<Map<String, Object>> categories() {
    return db.queryForList("select id,name from category order by name");
  }

  @GetMapping("/transactions")
  public List<Map<String, Object>> transactions(
      @RequestParam(defaultValue = "") String search,
      @RequestParam(defaultValue = "0") int offset,
      @RequestParam(required = false) java.time.LocalDate from,
      @RequestParam(required = false) java.time.LocalDate to,
      @RequestParam(required = false) UUID accountId,
      @RequestParam(required = false) String category,
      @RequestParam(required = false) String currency,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String tag) {
    if (offset < 0
        || offset > 1000000
        || search.length() > 200
        || from != null && to != null && from.isAfter(to))
      throw new IllegalArgumentException("Invalid ledger filters");
    StringBuilder sql =
        new StringBuilder(
            "select t.id,t.account_id,a.name as account,t.booked_on::text as"
                + " booked_on,t.description,t.amount::text as"
                + " amount,t.currency,t.status,t.kind,t.category_id,t.source,t.notes,t.duplicate_of,t.needs_review,exists(select"
                + " 1 from transaction_split s where s.transaction_id=t.id) as has_splits from"
                + " ledger_transaction t join account a on a.id=t.account_id where"
                + " t.status<>'REMOVED' and (t.description ilike ? or coalesce(t.notes,'') ilike"
                + " ?)");
    var args = new ArrayList<Object>();
    args.add("%" + search + "%");
    args.add("%" + search + "%");
    if (from != null) {
      sql.append(" and t.booked_on>=?");
      args.add(from);
    }
    if (to != null) {
      sql.append(" and t.booked_on<=?");
      args.add(to);
    }
    if (accountId != null) {
      sql.append(" and t.account_id=?");
      args.add(accountId);
    }
    if (category != null && !category.isBlank()) {
      sql.append(
          " and exists(select 1 from ledger_component c where c.transaction_id=t.id and"
              + " c.category_id=?)");
      args.add(category);
    }
    if (currency != null && !currency.isBlank()) {
      sql.append(" and t.currency=?");
      args.add(currency);
    }
    if (state != null && !state.isBlank()) {
      sql.append(" and t.status=?");
      args.add(state);
    }
    if (tag != null && !tag.isBlank()) {
      sql.append(
          " and exists(select 1 from transaction_tag x where x.transaction_id=t.id and x.tag=?)");
      args.add(tag.trim().toLowerCase(Locale.ROOT));
    }
    sql.append(" order by t.booked_on desc,t.id limit 100 offset ?");
    args.add(offset);
    return db.queryForList(sql.toString(), args.toArray());
  }

  @GetMapping("/transactions/uncategorized-count")
  public Map<String, Long> uncategorizedCount() {
    return Map.of(
        "count",
        db.queryForObject(
            "select count(*) from ledger_transaction t where t.status<>'REMOVED' and exists(select"
                + " 1 from ledger_component c where c.transaction_id=t.id and"
                + " c.category_id='uncategorized')",
            Long.class));
  }

  public record CategoryRule(@NotBlank @Size(min = 2, max = 200) String containsText) {}

  public record CategoryEdit(
      @NotBlank String category, @Size(max = 2000) String notes, @Valid CategoryRule rule) {
    public CategoryEdit(String category, String notes) {
      this(category, notes, null);
    }
  }

  @PutMapping("/transactions/{id}/category")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void category(@PathVariable UUID id, @Valid @RequestBody CategoryEdit r) {
    ledger.categorize(
        id, r.category(), r.notes(), r.rule() == null ? null : r.rule().containsText());
  }

  public record ManualTransaction(
      @NotNull UUID accountId,
      @NotBlank @Size(max = 200) String externalId,
      @NotBlank String date,
      @NotBlank @Size(max = 500) String description,
      @NotBlank String amount,
      @NotBlank String kind,
      @NotBlank String category) {}

  @PostMapping("/transactions")
  @Transactional
  @ResponseStatus(HttpStatus.CREATED)
  public void manual(@Valid @RequestBody ManualTransaction r) {
    db.queryForList(
        "select pg_advisory_xact_lock(hashtextextended(?,0))",
        "manual:" + r.accountId() + ":" + r.externalId());
    if (!db.queryForList(
            "select id from ledger_transaction where account_id=? and source='MANUAL'"
                + " and external_id=?",
            r.accountId(), r.externalId()).isEmpty()) return;
    var rows = db.queryForList("select currency from account where id=?", r.accountId());
    if (rows.isEmpty()) throw new IllegalArgumentException("Account not found");
    if (!Set.of("INCOME", "EXPENSE", "REFUND", "TRANSFER").contains(r.kind()))
      throw new IllegalArgumentException("Invalid transaction kind");
    var amount = Money.parse(r.amount());
    if (amount.signum() == 0
        || ("EXPENSE".equals(r.kind()) && amount.signum() > 0)
        || (Set.of("INCOME", "REFUND").contains(r.kind()) && amount.signum() < 0))
      throw new IllegalArgumentException(
          "Enter a negative expense, a positive income or refund, or a nonzero transfer.");
    ledger.upsert(
        r.accountId(),
        "MANUAL",
        new FinancialProvider.Entry(
            "",
            r.externalId(),
            null,
            java.time.LocalDate.parse(r.date()),
            r.description(),
            amount,
            (String) rows.getFirst().get("currency"),
            "POSTED",
            r.kind(),
            r.category(),
            "{}"),
        null);
    ledger.detectTransfers();
  }

  @PostMapping(value = "/accounts/{id}/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ImportService.Result csv(@PathVariable UUID id, @RequestParam("file") MultipartFile file)
      throws Exception {
    return imports.importCsv(id, file.getBytes());
  }

  @GetMapping("/imports")
  public List<Map<String, Object>> imports() {
    return db.queryForList(
        "select id,account_id,imported_at,row_count from import_batch order by imported_at desc"
            + " limit 100");
  }

  @GetMapping("/connections")
  public List<Map<String, Object>> connections() {
    return db.queryForList(
        "select"
            + " id,provider,label,status,cadence_hours,last_success_at,next_run_at,manual_after,last_error"
            + " from connection order by created_at");
  }

  @PostMapping("/connections/{id}/sync")
  public ResponseEntity<Map<String, String>> sync(@PathVariable UUID id) {
    return sync.run(id, true)
        ? ResponseEntity.ok(Map.of("status", "SUCCESS"))
        : ResponseEntity.status(409)
            .body(
                Map.of(
                    "status",
                    "DEFERRED_OR_FAILED",
                    "message",
                    "Check connection status and retry time."));
  }

  @GetMapping("/connections/{id}/history")
  public List<Map<String, Object>> history(@PathVariable UUID id) {
    return db.queryForList(
        "select id,started_at,finished_at,status,changed_count,message from sync_history where"
            + " connection_id=? order by started_at desc limit 100",
        id);
  }

  @GetMapping("/transfers")
  public List<Map<String, Object>> transfers() {
    return db.queryForList(
        "select c.id,c.left_id,c.right_id,a.description as left_description,b.description as"
            + " right_description,a.amount::text as amount,a.currency,aa.name as"
            + " left_account,bb.name as right_account from transfer_candidate c join"
            + " ledger_transaction a on a.id=c.left_id join ledger_transaction b on b.id=c.right_id"
            + " join account aa on aa.id=a.account_id join account bb on bb.id=b.account_id where"
            + " c.status='SUGGESTED' and a.status='POSTED' and b.status='POSTED' and"
            + " a.kind<>'TRANSFER' and b.kind<>'TRANSFER' and a.duplicate_of is null and"
            + " b.duplicate_of is null limit 100");
  }

  @PostMapping("/transfers/{id}/confirm")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void confirm(@PathVariable UUID id) {
    ledger.confirmTransfer(id);
  }

  @GetMapping("/export")
  @Transactional(
      readOnly = true,
      isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public Map<String, Object> export() {
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("schemaVersion", 5);
    result.put("connections", connections());
    result.put(
        "plaid_link_session",
        db.queryForList(
            "select id,state,expires_at,connection_id,created_at from plaid_link_session"));
    result.put("workspace_preference", db.queryForList("select * from workspace_preference"));
    result.put("exportedAt", Instant.now().toString());
    for (String table :
        List.of(
            "anomaly_review",
            "forecast_plan",
            "saved_report",
            "investment_activity_revision",
            "investment_activity",
            "investment_holding",
            "holding_revision",
            "holding_set",
            "investment_contribution_plan",
            "retirement_scenario",
            "budget",
            "savings_goal",
            "goal_allocation",
            "debt_details",
            "transaction_split",
            "transaction_tag",
            "reimbursement_link",
            "explicit_transfer",
            "ledger_edit_revision",
            "net_worth_snapshot",
            "recurring_item",
            "recurring_price_history",
            "institution",
            "account",
            "balance_snapshot",
            "category",
            "ledger_transaction",
            "raw_transaction_revision",
            "import_batch",
            "transfer_candidate",
            "categorization_rule",
            "duplicate_candidate",
            "exchange_rate",
            "sync_history",
            "audit_event")) {
      // Money is emitted as strings by the shared serializer. Secrets and password hashes are
      // deliberately excluded.
      result.put(table, db.queryForList("select * from " + table));
    }
    return result;
  }

  @GetMapping(value = "/export/transactions.csv", produces = "text/csv")
  public ResponseEntity<String> csvExport() throws Exception {
    var out = new java.io.StringWriter();
    try (var printer =
        new org.apache.commons.csv.CSVPrinter(
            out,
            org.apache.commons.csv.CSVFormat.DEFAULT
                .builder()
                .setHeader(
                    "external_id",
                    "date",
                    "description",
                    "amount",
                    "currency",
                    "kind",
                    "category",
                    "account_id",
                    "status",
                    "source")
                .get())) {
      for (var row : db.queryForList("select * from ledger_transaction order by booked_on,id"))
        printer.printRecord(
            safeCsv(row.get("external_id").toString()),
            row.get("booked_on"),
            safeCsv(row.get("description").toString()),
            row.get("amount"),
            row.get("currency"),
            row.get("kind"),
            row.get("category_id"),
            row.get("account_id"),
            row.get("status"),
            row.get("source"));
    }
    return ResponseEntity.ok()
        .header("Content-Disposition", "attachment; filename=transactions.csv")
        .body(out.toString());
  }

  public record Rule(
      @NotBlank @Size(max = 200) String containsText, @NotBlank String category, int priority) {}

  @GetMapping("/rules")
  public List<Map<String, Object>> rules() {
    return db.queryForList("select * from categorization_rule order by priority,id");
  }

  @PostMapping("/rules")
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, UUID> rule(@Valid @RequestBody Rule r) {
    UUID id = UUID.randomUUID();
    db.update(
        "insert into categorization_rule(id,contains_text,category_id,priority) values(?,?,?,?)",
        id,
        r.containsText().trim(),
        r.category(),
        r.priority());
    return Map.of("id", id);
  }

  @DeleteMapping("/rules/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void deleteRule(@PathVariable UUID id) {
    db.update("delete from categorization_rule where id=?", id);
  }

  @GetMapping("/duplicates")
  public List<Map<String, Object>> duplicates() {
    return db.queryForList(
        "select c.id,c.left_id,c.right_id,a.description,a.amount::text as"
            + " amount,a.currency,a.source as left_source,b.source as right_source from"
            + " duplicate_candidate c join ledger_transaction a on a.id=c.left_id join"
            + " ledger_transaction b on b.id=c.right_id where c.status='SUGGESTED' and"
            + " a.duplicate_of is null and b.duplicate_of is null limit 100");
  }

  public record Duplicate(@NotNull UUID keepId) {}

  @PostMapping("/duplicates/{id}/confirm")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void duplicate(@PathVariable UUID id, @Valid @RequestBody Duplicate r) {
    ledger.confirmDuplicate(id, r.keepId());
  }

  @PutMapping("/connections/{id}/cadence")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void cadence(@PathVariable UUID id, @RequestBody Map<String, Integer> r) {
    Integer hours = r.get("hours");
    if (hours == null || hours < 1 || hours > 168)
      throw new IllegalArgumentException("Hours must be between 1 and 168");
    db.update("update connection set cadence_hours=? where id=?", hours, id);
  }

  public record Include(boolean included) {}

  @PutMapping("/accounts/{id}/included")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  public void include(@PathVariable UUID id, @RequestBody Include r) {
    db.execute("select pg_advisory_xact_lock(418204)");
    db.update("update account set included=?,version=version+1 where id=?", r.included(), id);
  }

  public record NewCategory(
      @NotBlank @Size(max = 60) String id,
      @NotBlank @Size(max = 100) String name,
      @Size(max = 60) String parentId) {}

  @PostMapping("/categories")
  @ResponseStatus(HttpStatus.CREATED)
  public void newCategory(@Valid @RequestBody NewCategory r) {
    if (!r.id().matches("[a-z0-9-]+") || r.id().equals(r.parentId()))
      throw new IllegalArgumentException(
          "Category id must use lowercase letters, digits and hyphens");
    db.update(
        "insert into category(id,name,parent_id) values(?,?,?)", r.id(), r.name(), r.parentId());
  }

  public record DeleteData(@NotBlank String confirmation) {}

  @DeleteMapping("/data")
  @Transactional
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void deleteData(@Valid @RequestBody DeleteData r) {
    if (!r.confirmation().equals("DELETE ALL FINANCIAL DATA"))
      throw new IllegalArgumentException("Explicit deletion phrase is required");
    db.execute("select pg_advisory_xact_lock(418204)");
    // Lock every connection before removal so an in-flight worker cannot repopulate a deleted
    // household.
    db.queryForList("select id from connection for update");
    for (String table :
        List.of(
            "plaid_link_session",
            "recurring_price_history",
            "recurring_item",
            "goal_allocation",
            "savings_goal",
            "anomaly_review",
            "forecast_plan",
            "saved_report",
            "investment_activity_revision",
            "investment_activity",
            "investment_holding",
            "holding_revision",
            "holding_set",
            "investment_contribution_plan",
            "retirement_scenario",
            "budget",
            "debt_details",
            "reimbursement_link",
            "explicit_transfer",
            "transaction_tag",
            "transaction_split",
            "ledger_edit_revision",
            "net_worth_snapshot",
            "duplicate_candidate",
            "categorization_rule",
            "transfer_candidate",
            "raw_transaction_revision",
            "ledger_transaction",
            "import_batch",
            "balance_snapshot",
            "sync_history",
            "account",
            "institution",
            "connection",
            "audit_event",
            "exchange_rate")) db.update("delete from " + table);
    db.update(
        "insert into audit_event(id,action) values(?,'FINANCIAL_DATA_DELETED')", UUID.randomUUID());
  }

  static String safeCsv(String s) {
    String trimmed = s.stripLeading();
    return !trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0 ? "'" + s : s;
  }
}
