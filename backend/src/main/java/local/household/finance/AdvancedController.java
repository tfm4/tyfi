package local.household.finance;

import java.io.*;
import java.time.LocalDate;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/advanced")
public class AdvancedController {
  private final AdvancedService service;

  public AdvancedController(AdvancedService service) {
    this.service = service;
  }

  @GetMapping("/report")
  public Map<String, Object> report(
      @RequestParam LocalDate from,
      @RequestParam LocalDate to,
      @RequestParam String currency,
      @RequestParam(required = false) UUID account) {
    return service.report(from, to, currency, account);
  }

  public record SavedReport(
      String name, LocalDate from, LocalDate to, String currency, UUID accountId) {}

  private final java.util.function.Function<Object, String> text =
      x -> x == null ? "" : ApiController.safeCsv(x.toString());

  @GetMapping(value = "/report.csv", produces = "text/csv")
  public ResponseEntity<String> csv(
      @RequestParam LocalDate from,
      @RequestParam LocalDate to,
      @RequestParam String currency,
      @RequestParam(required = false) UUID account)
      throws IOException {
    var r = service.report(from, to, currency, account);
    var out = new StringWriter();
    try (var csv = new CSVPrinter(out, CSVFormat.DEFAULT)) {
      csv.printRecord("section", "label", "currency", "amount", "income", "spending", "date");
      var totals = (Map<?, ?>) r.get("totals");
      csv.printRecord(
          "summary",
          "cash surplus",
          currency,
          totals.get("surplus"),
          totals.get("income"),
          totals.get("spending"),
          from + " / " + to);
      for (String dimension : List.of("categories", "merchants", "monthly")) {
        for (var row : (List<Map<String, Object>>) r.get(dimension)) {
          Object label =
              row.get(
                  dimension.equals("categories")
                      ? "name"
                      : dimension.equals("merchants") ? "merchant" : "month");
          csv.printRecord(
              dimension,
              text.apply(label),
              currency,
              "",
              row.getOrDefault("income", ""),
              row.getOrDefault("spending", ""),
              dimension.equals("monthly") ? row.get("month") : "");
        }
      }
      for (var row : (List<Map<String, Object>>) r.get("balanceHistory"))
        csv.printRecord(
            "balance observation",
            text.apply(row.get("name")),
            currency,
            row.get("amount"),
            "",
            "",
            row.get("as_of"));
    }
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=tyfi-report.csv")
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(out.toString());
  }

  @GetMapping("/saved-reports")
  public List<Map<String, Object>> saved() {
    return service.saved();
  }

  @PostMapping("/saved-reports")
  public Map<String, UUID> save(@RequestBody SavedReport r) {
    return Map.of(
        "id", service.saveReport(r.name(), r.from(), r.to(), r.currency(), r.accountId()));
  }

  @DeleteMapping("/saved-reports/{id}")
  public void remove(@PathVariable UUID id) {
    service.deleteReport(id);
  }

  @GetMapping("/plans")
  public List<Map<String, Object>> plans() {
    return service.plans();
  }

  public record Plan(
      UUID accountId,
      String name,
      String amount,
      ForecastMath.Cadence cadence,
      LocalDate nextDate,
      boolean enabled) {}

  @PutMapping("/plans/{id}")
  public void plan(@PathVariable UUID id, @RequestBody Plan p) {
    service.plan(id, p.accountId(), p.name(), p.amount(), p.cadence(), p.nextDate(), p.enabled());
  }

  @DeleteMapping("/plans/{id}")
  public void deletePlan(@PathVariable UUID id) {
    service.deletePlan(id);
  }

  @GetMapping("/forecast")
  public Map<String, Object> forecast(
      @RequestParam String currency,
      @RequestParam(defaultValue = "90") int days,
      @RequestParam(required = false) List<UUID> accounts) {
    return service.forecast(currency, days, accounts);
  }

  @GetMapping("/anomalies")
  public Map<String, Object> anomalies(
      @RequestParam String currency,
      @RequestParam(defaultValue = "false") boolean includeReviewed) {
    return service.anomalies(currency, includeReviewed);
  }

  public record Review(String signature) {}

  @PostMapping("/anomalies/{id}/review")
  public void review(@PathVariable UUID id, @RequestBody Review r) {
    service.review(id, r.signature());
  }
}
