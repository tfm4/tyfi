package local.household.finance;

import org.springframework.web.bind.annotation.*;

@RestController
public class DesktopHealthController {
  @GetMapping(value = "/health", produces = "text/plain")
  public String health() {
    return "ok";
  }
}
