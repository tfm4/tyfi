package local.household.finance;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/planning")
public class PlanningController {
  private final PlanningService service;
  private final JdbcTemplate db;
  private final ZoneId zone;

  public PlanningController(
      PlanningService service, JdbcTemplate db, @Value("${finance.zone}") String zone) {
    this.service = service;
    this.db = db;
    this.zone = ZoneId.of(zone);
  }

  @GetMapping("/budgets")
  public Map<String, Object> budgets(
      @RequestParam String period, @RequestParam(defaultValue = "MONTHLY") String frequency) {
    return service.budgets(period, frequency);
  }

  public record Budget(
      @NotBlank String category,
      @NotBlank String currency,
      @NotBlank String frequency,
      @NotBlank String period,
      @NotBlank String amount,
      boolean rollover) {}

  @PostMapping("/budgets")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void budget(@Valid @RequestBody Budget r) {
    service.saveBudget(
        r.category(), r.currency(), r.frequency(), r.period(), r.amount(), r.rollover());
  }

  @DeleteMapping("/budgets/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void deleteBudget(@PathVariable UUID id) {
    db.update("delete from budget where id=?", id);
  }

  public record BudgetEdit(@NotBlank @Size(max = 64) String amount, boolean rollover) {}

  @PutMapping("/budgets/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void updateBudget(@PathVariable UUID id, @Valid @RequestBody BudgetEdit request) {
    service.updateBudget(id, request.amount(), request.rollover());
  }

  @GetMapping("/goals")
  public List<Map<String, Object>> goals() {
    return service.goals();
  }

  public record Goal(
      @NotBlank @Size(max = 160) String name,
      @NotBlank String target,
      @NotBlank String currency,
      @NotNull LocalDate targetDate) {}

  @PostMapping("/goals")
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, UUID> goal(@Valid @RequestBody Goal r) {
    return Map.of("id", service.createGoal(r.name(), r.target(), r.currency(), r.targetDate()));
  }

  @PutMapping("/goals/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void updateGoal(@PathVariable UUID id, @Valid @RequestBody Goal r) {
    service.updateGoal(id, r.name(), r.target(), r.currency(), r.targetDate());
  }

  public record Allocation(@NotNull UUID accountId, @NotBlank String amount) {}

  @PostMapping("/goals/{id}/allocations")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void allocation(@PathVariable UUID id, @Valid @RequestBody Allocation r) {
    service.allocate(id, r.accountId(), r.amount());
  }

  @DeleteMapping("/goals/{id}/allocations/{allocation}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void removeAllocation(@PathVariable UUID id, @PathVariable UUID allocation) {
    db.update("delete from goal_allocation where id=? and goal_id=?", allocation, id);
  }

  @DeleteMapping("/goals/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void removeGoal(@PathVariable UUID id) {
    db.update("delete from savings_goal where id=?", id);
  }

  @GetMapping("/debts")
  public List<Map<String, Object>> debts() {
    return service.debts();
  }

  public record Debt(
      @NotBlank String apr,
      @NotBlank String minimumPayment,
      @Min(1) @Max(31) int dueDay,
      String creditLimit) {}

  @PutMapping("/debts/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void debt(@PathVariable UUID id, @Valid @RequestBody Debt r) {
    service.debt(id, r.apr(), r.minimumPayment(), r.dueDay(), r.creditLimit());
  }

  public record Projection(
      @NotBlank String strategy, @NotBlank String extraPayment, @NotBlank String currency) {}

  @PostMapping("/debts/project")
  public Map<String, Object> project(@Valid @RequestBody Projection r) {
    if (!Set.of("USD", "EUR").contains(r.currency()))
      throw new IllegalArgumentException("Choose one currency for a projection");
    var debts = new ArrayList<DebtCalculator.Debt>();
    var accounts = service.debts();
    for (var account : accounts)
      if (r.currency().equals(account.get("currency"))
          && Money.parse(account.get("balance").toString()).signum() > 0
          && !Boolean.TRUE.equals(account.get("detailsConfigured")))
        throw new IllegalArgumentException(
            "Set APR and minimum payment for each debt before projecting payoff");
    for (var a : accounts)
      if (r.currency().equals(a.get("currency")))
        debts.add(
            new DebtCalculator.Debt(
                a.get("accountId").toString(),
                Money.parse(a.get("balance").toString()),
                Money.parse(a.get("apr").toString()).movePointLeft(2),
                Money.parse(a.get("minimumPayment").toString())));
    var estimate =
        DebtCalculator.calculate(
            new DebtCalculator.Request(
                debts,
                DebtCalculator.Strategy.valueOf(r.strategy()),
                Money.parse(r.extraPayment()),
                1200,
                8));
    var result = new LinkedHashMap<String, Object>();
    boolean paid = estimate.status() == DebtCalculator.Status.PAID_OFF;
    result.put("paidOff", paid);
    result.put(
        "payoffDate", paid ? LocalDate.now(zone).plusMonths(estimate.months()).toString() : null);
    result.put("months", estimate.months());
    result.put("totalInterest", Money.text(estimate.totalInterest()));
    result.put("totalPaid", Money.text(estimate.totalPaid()));
    result.put("remainingBalance", Money.text(estimate.remainingBalance()));
    result.put("status", estimate.status());
    result.put("currency", r.currency());
    result.put(
        "assumptions",
        "Estimated monthly interest at APR/12; fixed minimums and extra payment continue after"
            + " debts are cleared; no fees, new borrowing or interest-rate changes; rounded to"
            + " eight decimal places per account/month. Maximum 100 years.");
    result.put(
        "debts",
        estimate.accounts().stream()
            .map(
                d -> {
                  var row = new LinkedHashMap<String, Object>();
                  row.put("id", d.debtId());
                  row.put(
                      "name",
                      accounts.stream()
                          .filter(a -> a.get("accountId").toString().equals(d.debtId()))
                          .findFirst()
                          .orElseThrow()
                          .get("name"));
                  row.put("remainingBalance", Money.text(d.remainingBalance()));
                  row.put("payoffMonth", d.payoffMonth());
                  return row;
                })
            .toList());
    result.put("timeline", estimate.timeline());
    return result;
  }

  public record Metadata(
      @NotBlank @Size(max = 160) String name,
      @NotBlank @Size(max = 160) String institution,
      @Size(max = 80) String ownerLabel,
      boolean included) {}

  @PutMapping("/accounts/{id}")
  @Transactional
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void metadata(@PathVariable UUID id, @Valid @RequestBody Metadata r) {
    db.execute("select pg_advisory_xact_lock(418204)");
    db.execute("select pg_advisory_xact_lock(418204)");
    UUID institution =
        db.queryForObject(
            "insert into institution(id,name) values(?,?) on conflict(name) do update set"
                + " name=excluded.name returning id",
            UUID.class,
            UUID.randomUUID(),
            r.institution().trim());
    if (db.update(
            "update account set name=?,institution_id=?,owner_label=?,included=?,version=version+1"
                + " where id=?",
            r.name().trim(),
            institution,
            r.ownerLabel(),
            r.included(),
            id)
        == 0) throw new IllegalArgumentException("Account not found");
  }
}
