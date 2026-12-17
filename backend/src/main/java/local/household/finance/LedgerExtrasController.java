package local.household.finance;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/ledger")
public class LedgerExtrasController {
  private final LedgerExtrasService service;

  public LedgerExtrasController(LedgerExtrasService service) {
    this.service = service;
  }

  @GetMapping("/transactions/{id}")
  public Map<String, Object> details(@PathVariable UUID id) {
    return service.details(id);
  }

  public record Edit(
      @Size(max = 2000) String notes,
      @NotNull List<String> tags,
      @NotNull @Size(max = 100) List<LedgerExtrasService.Split> splits,
      UUID reimbursementOf) {}

  @PutMapping("/transactions/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void edit(@PathVariable UUID id, @Valid @RequestBody Edit r) {
    service.edit(id, r.notes(), r.tags(), r.splits(), r.reimbursementOf());
  }

  public record Transfer(@NotNull UUID leftId, @NotNull UUID rightId, String actualRate) {}

  @PostMapping("/transfers")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void transfer(@Valid @RequestBody Transfer r) {
    service.transfer(r.leftId(), r.rightId(), r.actualRate());
  }
}
