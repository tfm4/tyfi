package local.household.finance;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.*;
import local.household.finance.RecurringDetector.Frequency;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/recurring")
public class RecurringController {
  private final RecurringService service;

  public RecurringController(RecurringService service) {
    this.service = service;
  }

  public record Create(
      @NotBlank @Size(max = 200) String merchant,
      UUID accountId,
      @NotBlank @Pattern(regexp = "[0-9]{1,16}(\\.[0-9]{1,8})?") String amount,
      @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
      @NotNull Frequency frequency,
      @NotNull LocalDate nextDate,
      @NotNull Boolean isSubscription) {}

  public record Update(
      @NotBlank @Size(max = 200) String merchant,
      UUID accountId,
      @NotBlank @Pattern(regexp = "[0-9]{1,16}(\\.[0-9]{1,8})?") String amount,
      @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
      @NotNull Frequency frequency,
      @NotNull LocalDate nextDate,
      @NotNull Boolean isSubscription,
      @NotBlank @Pattern(regexp = "ACTIVE|CANCELED|UNCERTAIN|DISMISSED") String status) {}

  @GetMapping
  public List<RecurringService.Item> list() {
    return service.list();
  }

  @PostMapping("/detect")
  public Map<String, Integer> detect() {
    return Map.of("suggested", service.detect());
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, UUID> create(@Valid @RequestBody Create request) {
    return Map.of("id", service.create(request));
  }

  /** ACTIVE confirms a suggestion; CANCELED suppresses subsequent detection of the same key. */
  @PutMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void update(@PathVariable UUID id, @Valid @RequestBody Update request) {
    service.update(id, request);
  }

  public record Review(@NotNull @Pattern(regexp = "DISMISS|END") String action) {}

  @PostMapping("/{id}/review")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void review(@PathVariable UUID id, @Valid @RequestBody Review request) {
    service.review(id, request.action());
  }

  @GetMapping("/calendar")
  public List<RecurringService.Event> calendar(
      @RequestParam LocalDate from, @RequestParam LocalDate to) {
    return service.calendar(from, to);
  }
}
