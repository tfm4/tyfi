package local.household.finance;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/investments")
public class InvestmentController {
  private final InvestmentService service;
  private final JdbcTemplate db;
  private final JsonMapper json;

  public InvestmentController(InvestmentService service, JdbcTemplate db, JsonMapper json) {
    this.service = service;
    this.db = db;
    this.json = json;
  }

  @GetMapping("/accounts/{id}")
  public Map<String, Object> overview(@PathVariable UUID id) {
    return service.overview(id);
  }

  public record Holdings(
      LocalDate asOf, List<InvestmentService.Holding> holdings, boolean replace) {}

  @PostMapping("/accounts/{id}/holdings")
  public Map<String, UUID> holdings(@PathVariable UUID id, @RequestBody Holdings r) {
    return Map.of("id", service.holdings(id, r.asOf(), r.holdings(), "MANUAL", r.replace()));
  }

  @PostMapping("/accounts/{id}/activity")
  public Map<String, Integer> activity(
      @PathVariable UUID id, @RequestBody List<InvestmentService.Activity> r) {
    return Map.of("added", service.activities(id, r, "MANUAL"));
  }

  @PutMapping("/activity/{id}")
  public void correct(@PathVariable UUID id, @RequestBody InvestmentService.Activity r) {
    service.correctActivity(id, r);
  }

  @DeleteMapping("/activity/{id}")
  public void remove(@PathVariable UUID id) {
    service.removeActivity(id);
  }

  public record Plan(String monthlyAmount, String description) {}

  @PutMapping("/accounts/{id}/plan")
  public void plan(@PathVariable UUID id, @RequestBody Plan r) {
    service.plan(id, r.monthlyAmount(), r.description());
  }

  @GetMapping("/accounts/{id}/performance")
  public Map<String, Object> performance(
      @PathVariable UUID id,
      @RequestParam LocalDate start,
      @RequestParam LocalDate end,
      @RequestParam(defaultValue = "false") boolean flowsComplete) {
    return service.performance(id, start, end, flowsComplete);
  }

  @PostMapping("/accounts/{id}/csv")
  public Map<String, Object> csv(
      @PathVariable UUID id,
      @RequestParam String kind,
      @RequestParam(required = false) LocalDate asOf,
      @RequestParam(defaultValue = "false") boolean replace,
      @RequestParam MultipartFile file)
      throws IOException {
    if (file.getSize() > 2000000 || file.isEmpty())
      throw new IllegalArgumentException("CSV limit is 2 MB");
    var accounts = db.queryForList("select currency from account where id=?", id);
    if (accounts.isEmpty()) throw new IllegalArgumentException("Account not found");
    String nativeCurrency = accounts.getFirst().get("currency").toString();
    try (var reader = new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8);
        var csv =
            CSVFormat.DEFAULT
                .builder()
                .setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW)
                .setAllowMissingColumnNames(false)
                .setHeader()
                .setSkipHeaderRecord(true)
                .setIgnoreEmptyLines(true)
                .get()
                .parse(reader)) {
      if ("holdings".equals(kind)) {
        var rows = new ArrayList<InvestmentService.Holding>();
        for (var r : csv) {
          if (r.isMapped("currency") && !nativeCurrency.equals(r.get("currency").trim()))
            throw new IllegalArgumentException("CSV currency must match the selected account");
          if (rows.size() >= 1000)
            throw new IllegalArgumentException("Holdings limit is 1000 rows");
          rows.add(
              new InvestmentService.Holding(
                  r.get("symbol"),
                  r.get("name"),
                  r.get("asset_class"),
                  r.get("quantity"),
                  r.get("market_value"),
                  r.isMapped("cost_basis") ? r.get("cost_basis") : null));
        }
        return Map.of("id", service.holdings(id, asOf, rows, "CSV", replace));
      }
      if ("activity".equals(kind)) {
        var rows = new ArrayList<InvestmentService.Activity>();
        for (var r : csv) {
          if (r.isMapped("currency") && !nativeCurrency.equals(r.get("currency").trim()))
            throw new IllegalArgumentException("CSV currency must match the selected account");
          if (rows.size() >= 10000)
            throw new IllegalArgumentException("Activity limit is 10000 rows");
          rows.add(
              new InvestmentService.Activity(
                  r.get("external_id"),
                  LocalDate.parse(r.get("date")),
                  r.get("kind"),
                  r.get("amount"),
                  r.get("description")));
        }
        return Map.of("added", service.activities(id, rows, "CSV"));
      }
      throw new IllegalArgumentException("Choose holdings or activity CSV");
    } catch (IOException | java.io.UncheckedIOException e) {
      throw new IllegalArgumentException(
          "Could not read CSV. Check quoted fields and UTF-8 encoding.");
    }
  }

  public record Scenario(String name, InvestmentMath.Assumptions assumptions) {}

  @PostMapping("/retirement/project")
  public InvestmentMath.Projection project(@RequestBody InvestmentMath.Assumptions a) {
    return InvestmentMath.project(a);
  }

  @GetMapping("/retirement/scenarios")
  public List<Map<String, Object>> scenarios() {
    return db.query(
        "select id,name,assumptions from retirement_scenario order by name,id",
        (rs, i) ->
            Map.of(
                "id",
                rs.getObject("id"),
                "name",
                rs.getString("name"),
                "assumptions",
                json.readTree(rs.getString("assumptions"))));
  }

  @PostMapping("/retirement/scenarios")
  @Transactional
  public Map<String, UUID> createScenario(@RequestBody Scenario s) {
    return saveScenario(UUID.randomUUID(), s);
  }

  @PutMapping("/retirement/scenarios/{id}")
  @Transactional
  public Map<String, UUID> saveScenario(@PathVariable UUID id, @RequestBody Scenario s) {
    if (s.name() == null || s.name().isBlank() || s.name().length() > 160)
      throw new IllegalArgumentException("Enter a scenario name");
    InvestmentMath.project(s.assumptions());
    db.update(
        "insert into retirement_scenario(id,name,assumptions) values(?,?,?::jsonb) on conflict(id)"
            + " do update set name=excluded.name,assumptions=excluded.assumptions,updated_at=now()",
        id,
        s.name(),
        json.writeValueAsString(s.assumptions()));
    return Map.of("id", id);
  }

  @DeleteMapping("/retirement/scenarios/{id}")
  public void removeScenario(@PathVariable UUID id) {
    db.update("delete from retirement_scenario where id=?", id);
  }
}
