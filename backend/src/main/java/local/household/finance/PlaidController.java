package local.household.finance;

import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/plaid")
public class PlaidController {
  private final PlaidClient client;
  private final PlaidLinkService links;
  private final SyncRunner sync;
  private final PlaidDisconnectService disconnect;

  public PlaidController(
      PlaidClient client,
      PlaidLinkService links,
      SyncRunner sync,
      PlaidDisconnectService disconnect) {
    this.client = client;
    this.links = links;
    this.sync = sync;
    this.disconnect = disconnect;
  }

  @GetMapping("/status")
  public Map<String, Object> status() {
    return Map.of("configured", client.configured(), "environment", "production");
  }

  @GetMapping("/link")
  public ResponseEntity<PlaidLinkService.Link> current() {
    var link = links.current();
    return link == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(link);
  }

  public record Start(UUID reconnect) {}

  @PostMapping("/link")
  public PlaidLinkService.Link start(@RequestBody(required = false) Start request) {
    return links.start(request == null ? null : request.reconnect());
  }

  public record CheckedLink(
      UUID id,
      String state,
      String url,
      java.time.Instant expiresAt,
      UUID connectionId,
      String errorCode,
      String message,
      SyncRunner.State sync) {}

  @PostMapping("/link/{id}/check")
  public CheckedLink check(@PathVariable UUID id) {
    var link = links.poll(id);
    SyncRunner.State state = null;
    if ("CONNECTED".equals(link.state()) && link.connectionId() != null) {
      sync.run(link.connectionId(), true);
      state = sync.state(link.connectionId());
    }
    return new CheckedLink(
        link.id(),
        link.state(),
        link.url(),
        link.expiresAt(),
        link.connectionId(),
        link.errorCode(),
        link.message(),
        state);
  }

  @GetMapping("/connections/{id}/sync-state")
  public SyncRunner.State syncState(@PathVariable UUID id) {
    return sync.state(id);
  }

  public record Disconnect(String confirmation) {}

  @PostMapping("/connections/{id}/disconnect")
  public SyncRunner.State disconnect(@PathVariable UUID id, @RequestBody Disconnect request) {
    if (!"DISCONNECT".equals(request.confirmation()))
      throw new IllegalArgumentException("Confirm disconnection first.");
    disconnect.request(id);
    return sync.state(id);
  }

  @DeleteMapping("/link/{id}")
  public void cancel(@PathVariable UUID id) {
    links.cancel(id);
  }

  @ExceptionHandler(FinancialProvider.ProviderFailure.class)
  public ResponseEntity<Map<String, String>> unavailable() {
    return ResponseEntity.status(502)
        .body(
            Map.of(
                "message",
                "Plaid could not complete this step. Check your Plaid project access or try again"
                    + " shortly. Existing records are unchanged."));
  }
}
