package local.household.finance;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Arrays;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Offline recovery only; FinanceApplication must dispatch before Spring starts. */
public final class PasswordRecovery {
  private PasswordRecovery() {}

  public static void main(String[] args) {
    try {
      reset();
      System.out.println("Household password reset; all existing sessions invalidated.");
    } catch (Exception e) {
      System.err.println(
          "Password recovery failed. Check local secrets and database configuration.");
      System.exit(1);
    }
  }

  private static String env(String name, String fallback) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : value;
  }

  private static void reset() throws Exception {
    byte[] passwordBytes =
        Files.readAllBytes(
            Path.of(env("FINANCE_SECRETS_DIR", "/run/secrets"), "household_password"));
    byte[] databaseBytes =
        Files.readAllBytes(Path.of(env("FINANCE_SECRETS_DIR", "/run/secrets"), "db_app_password"));
    try {
      String password = new String(passwordBytes, StandardCharsets.UTF_8);
      if (password.length() < 14 || password.isBlank() || passwordBytes.length > 72)
        throw new IllegalArgumentException();
      String hash = new BCryptPasswordEncoder(12).encode(password);
      try (var connection =
          DriverManager.getConnection(
              env("SPRING_DATASOURCE_URL", "jdbc:postgresql://db:5432/finance"),
              env("SPRING_DATASOURCE_USERNAME", "finance_app"),
              new String(databaseBytes, StandardCharsets.UTF_8).strip())) {
        connection.setAutoCommit(false);
        try (var statement =
            connection.prepareStatement(
                "update household set password_hash=?,credential_version=credential_version+1 where"
                    + " id=1")) {
          statement.setString(1, hash);
          if (statement.executeUpdate() != 1) throw new IllegalStateException();
          connection.commit();
        }
      }
    } finally {
      Arrays.fill(passwordBytes, (byte) 0);
      Arrays.fill(databaseBytes, (byte) 0);
    }
  }
}
