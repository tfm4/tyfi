package local.household.finance;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/settings")
public class HouseholdSettingsController {
  private final JdbcTemplate db;
  private final BCryptPasswordEncoder encoder;
  private final TokenVault vault;

  public HouseholdSettingsController(
      JdbcTemplate db, BCryptPasswordEncoder encoder, TokenVault vault) {
    this.db = db;
    this.encoder = encoder;
    this.vault = vault;
  }

  public record PasswordChange(
      @NotBlank @Size(max = 72) String currentPassword,
      @NotBlank @Size(min = 14, max = 72) String newPassword) {}

  @PostMapping("/password")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  public void password(@Valid @RequestBody PasswordChange change) {
    if (change.newPassword().getBytes(StandardCharsets.UTF_8).length > 72
        || change.currentPassword().getBytes(StandardCharsets.UTF_8).length > 72)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid password");
    String hash =
        db.queryForObject(
            "select password_hash from household where id=1 for update", String.class);
    if (hash == null || !encoder.matches(change.currentPassword(), hash))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid password");
    db.update(
        "update household set password_hash=?,credential_version=credential_version+1 where id=1",
        encoder.encode(change.newPassword()));
  }

  @PostMapping("/token-key/rotate")
  public Map<String, Integer> rotate() {
    return Map.of("rotatedConnections", vault.rotate());
  }
}
