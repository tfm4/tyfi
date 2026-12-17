package local.household.finance;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/** Credentials and responses never enter diagnostic messages. No automatic HTTP retries. */
@Component
public class PlaidClient {
  static final JsonMapper JSON =
      JsonMapper.builder().enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
  private final URI origin;
  private final String clientId;
  private final String secret;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(10))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();

  @Autowired
  public PlaidClient(@Value("${finance.plaid.secrets-dir:/run/secrets}") String directory) {
    origin = URI.create("https://production.plaid.com");
    String id = "", key = "";
    try {
      Path root = Path.of(directory);
      if (Files.exists(root.resolve("plaid_credentials"), LinkOption.NOFOLLOW_LINKS)) {
        String[] pair = readProtected(root.resolve("plaid_credentials")).split("\\R", -1);
        if (pair.length != 2) throw new IllegalArgumentException();
        id = pair[0];
        key = pair[1];
      } else {
        id = readProtected(root.resolve("plaid_client_id"));
        key = readProtected(root.resolve("plaid_secret"));
      }
      if (!id.matches("[a-fA-F0-9]{24}") || !key.matches("[a-fA-F0-9]{30,128}")) {
        id = "";
        key = "";
      }
    } catch (Exception ignored) {
      id = "";
      key = "";
    }
    clientId = id;
    secret = key;
  }

  // Isolated HTTP fixtures only; production has a fixed HTTPS destination.
  PlaidClient(URI fixture, String clientId, String secret) {
    if (!"http".equals(fixture.getScheme()) || !"127.0.0.1".equals(fixture.getHost()))
      throw new IllegalArgumentException();
    origin = fixture;
    this.clientId = clientId;
    this.secret = secret;
  }

  private static String readProtected(Path file) throws Exception {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 512)
      throw new IllegalArgumentException();
    if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
      var permissions = Files.getPosixFilePermissions(file);
      if (permissions.stream()
          .anyMatch(
              p -> p != PosixFilePermission.OWNER_READ && p != PosixFilePermission.OWNER_WRITE))
        throw new IllegalArgumentException();
    }
    return Files.readString(file).trim();
  }

  public boolean configured() {
    return !clientId.isEmpty() && !secret.isEmpty();
  }

  public JsonNode call(String endpoint, Map<String, ?> fields) {
    if (!configured())
      throw new IllegalArgumentException("Plaid is not configured on this computer.");
    var body = JSON.createObjectNode();
    body.put("client_id", clientId);
    body.put("secret", secret);
    fields.forEach((name, value) -> body.set(name, JSON.valueToTree(value)));
    try {
      var request =
          HttpRequest.newBuilder(origin.resolve(endpoint))
              .timeout(Duration.ofSeconds(25))
              .header("Content-Type", "application/json")
              .header("Plaid-Version", "2020-09-14")
              .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
              .build();
      var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
      byte[] bytes;
      try (var input = response.body()) {
        bytes = input.readNBytes(8 * 1024 * 1024 + 1);
      }
      if (bytes.length > 8 * 1024 * 1024) throw new FinancialProvider.ProviderFailure(false, 300);
      var data = JSON.readTree(bytes);
      if (response.statusCode() / 100 != 2) {
        String code = data.path("error_code").asString("");
        if (code.equals("TRANSACTIONS_SYNC_MUTATION_DURING_PAGINATION"))
          throw new PagedSync.PaginationMutation();
        // A retry after a successful remote removal may find the Item already absent.
        if (endpoint.equals("/item/remove") && code.equals("ITEM_NOT_FOUND"))
          return JSON.createObjectNode();
        boolean reauth =
            Set.of(
                    "ITEM_LOGIN_REQUIRED",
                    "ITEM_LOCKED",
                    "INVALID_ACCESS_TOKEN",
                    "ITEM_NOT_FOUND",
                    "USER_PERMISSION_REVOKED")
                .contains(code);
        throw new FinancialProvider.ProviderFailure(
            reauth, retryAfter(response.headers().firstValue("Retry-After").orElse("")));
      }
      return data;
    } catch (FinancialProvider.ProviderFailure | PagedSync.PaginationMutation safe) {
      throw safe;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new FinancialProvider.ProviderFailure(false, 60);
    } catch (Exception ignored) {
      throw new FinancialProvider.ProviderFailure(false, 60);
    }
  }

  static long retryAfter(String value) {
    try {
      return Math.max(0, Long.parseLong(value));
    } catch (Exception ignored) {
      try {
        return Math.max(
            0,
            Duration.between(
                    Instant.now(),
                    ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
                .getSeconds());
      } catch (Exception invalid) {
        return 0;
      }
    }
  }

  static String required(JsonNode node, String key) {
    String value = node.path(key).asString("");
    if (value.isBlank() || value.length() > 200)
      throw new FinancialProvider.ProviderFailure(false, 300);
    return value;
  }
}
