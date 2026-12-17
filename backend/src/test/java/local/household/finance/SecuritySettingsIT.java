package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.net.*;
import java.net.http.*;
import java.sql.DriverManager;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SecuritySettingsIT {
  private static final String PASSWORD = "test-household-password-long";
  private static final String ROOT = Base64.getEncoder().encodeToString(new byte[32]);

  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:17-alpine")
          .withDatabaseName("finance")
          .withUsername("postgres")
          .withPassword("test-only-password")
          .withInitScript("init-test.sql");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.password", () -> "test-app-password");
    r.add("spring.flyway.password", postgres::getPassword);
    r.add("finance.password", () -> PASSWORD);
    r.add("finance.encryption-key", () -> ROOT);
  }

  @LocalServerPort int port;
  @Autowired JdbcTemplate db;
  @Autowired BCryptPasswordEncoder encoder;
  @Autowired TokenVault vault;

  @BeforeEach
  void reset() throws Exception {
    // This class creates token-only connections; it never runs provider sync.
    db.update("delete from connection");
    // Only the disposable container owner may delete keys; the runtime role cannot.
    try (var admin =
            DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var statement = admin.createStatement()) {
      statement.executeUpdate("delete from token_keyring");
    }
    db.update(
        "update household set password_hash=?,credential_version=credential_version+1 where id=1",
        encoder.encode(PASSWORD));
  }

  private HttpClient client() {
    return HttpClient.newBuilder()
        .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
        .build();
  }

  private HttpResponse<String> get(HttpClient client, String path) throws Exception {
    return client.send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private String field(String json, String name) {
    var matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
    assertTrue(matcher.find(), "Expected JSON field " + name);
    return matcher.group(1);
  }

  private HttpResponse<String> post(
      HttpClient client, String path, String body, String type, boolean csrf) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", type);
    if (csrf) {
      String json = get(client, "/api/csrf").body();
      request.header(field(json, "headerName"), field(json, "token"));
    }
    return client.send(
        request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private HttpClient login(String password) throws Exception {
    HttpClient client = client();
    assertEquals(
        204,
        post(
                client,
                "/api/login",
                "username=household&password="
                    + URLEncoder.encode(password, java.nio.charset.StandardCharsets.UTF_8),
                "application/x-www-form-urlencoded",
                true)
            .statusCode());
    return client;
  }

  @Test
  void sessionDeadlineHeadersBackgroundReadsAndExplicitExtensionRespectCsrf() throws Exception {
    HttpClient client = login(PASSWORD);
    var activity = get(client, "/api/accounts");
    String deadline = activity.headers().firstValue("X-Tyfi-Session-Expires-At").orElseThrow();
    var background =
        client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/accounts"))
                .header("X-Tyfi-Background", "true")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(
        deadline, background.headers().firstValue("X-Tyfi-Session-Expires-At").orElseThrow());
    assertEquals(
        deadline,
        get(client, "/api/session")
            .headers()
            .firstValue("X-Tyfi-Session-Expires-At")
            .orElseThrow());
    assertEquals(
        403, post(client, "/api/session/extend", "{}", "application/json", false).statusCode());
    var extended = post(client, "/api/session/extend", "{}", "application/json", true);
    assertEquals(204, extended.statusCode());
    long expires =
        Long.parseLong(extended.headers().firstValue("X-Tyfi-Session-Expires-At").orElseThrow());
    long server =
        Long.parseLong(extended.headers().firstValue("X-Tyfi-Server-Time").orElseThrow());
    assertEquals(1800000L, expires - server);
  }

  @Test
  void passwordChangeValidatesAndRevokesBothSessions() throws Exception {
    HttpClient a = login(PASSWORD), b = login(PASSWORD);
    String before =
        db.queryForObject("select password_hash from household where id=1", String.class);
    Long epoch =
        db.queryForObject("select credential_version from household where id=1", Long.class);
    String valid =
        "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"replacement-password-long\"}";
    assertEquals(
        403, post(a, "/api/settings/password", valid, "application/json", false).statusCode());
    assertEquals(
        400,
        post(
                a,
                "/api/settings/password",
                "{\"currentPassword\":\"wrong\",\"newPassword\":\"replacement-password-long\"}",
                "application/json",
                true)
            .statusCode());
    assertEquals(
        400,
        post(
                a,
                "/api/settings/password",
                "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"short\"}",
                "application/json",
                true)
            .statusCode());
    assertEquals(
        before, db.queryForObject("select password_hash from household where id=1", String.class));
    assertEquals(
        epoch,
        db.queryForObject("select credential_version from household where id=1", Long.class));
    assertEquals(
        204, post(a, "/api/settings/password", valid, "application/json", true).statusCode());
    assertEquals(
        epoch + 1,
        db.queryForObject("select credential_version from household where id=1", Long.class));
    assertTrue(
        encoder.matches(
            "replacement-password-long",
            db.queryForObject("select password_hash from household where id=1", String.class)));
    assertEquals(401, get(a, "/api/session").statusCode());
    assertEquals(401, get(b, "/api/session").statusCode());
    assertEquals(200, get(login("replacement-password-long"), "/api/session").statusCode());
  }

  private UUID legacyConnection(String token) {
    UUID id = UUID.randomUUID();
    db.update(
        "insert into connection(id,provider,label,encrypted_token) values(?,'mock','test',?)",
        id,
        new TokenVault(ROOT).encrypt(id, token));
    return id;
  }

  private String token(UUID id) {
    return db.queryForObject("select encrypted_token from connection where id=?", String.class, id);
  }

  @Test
  void rotatesLegacyAndV2WithoutExposingSecretsOrKeys() throws Exception {
    UUID id = legacyConnection("test-provider-token");
    HttpClient client = login(PASSWORD);
    assertEquals(
        403,
        post(client, "/api/settings/token-key/rotate", "{}", "application/json", false)
            .statusCode());
    var response = post(client, "/api/settings/token-key/rotate", "{}", "application/json", true);
    assertEquals(200, response.statusCode());
    assertEquals("{\"rotatedConnections\":1}", response.body());
    String first = token(id);
    assertTrue(first.startsWith("v2:"));
    assertEquals("test-provider-token", vault.decrypt(id, first));
    String overlappedWrite = vault.encrypt(id, "overlapped-test-token");
    assertEquals(1, vault.rotate());
    assertNotEquals(first, token(id));
    assertEquals("test-provider-token", vault.decrypt(id, token(id)));
    assertEquals("overlapped-test-token", vault.decrypt(id, overlappedWrite));
    assertEquals(2, db.queryForObject("select count(*) from token_keyring", Integer.class));
    assertEquals(
        1, db.queryForObject("select count(*) from token_keyring where active", Integer.class));
    String exported = get(client, "/api/export").body();
    assertFalse(exported.contains("token_keyring"));
    assertFalse(exported.contains("wrapped_key"));
    assertFalse(exported.contains("encrypted_token"));
    assertFalse(exported.contains("test-provider-token"));
  }

  @Test
  void malformedTokenRollsBackEveryTokenAndKeyringChange() {
    UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001");
    UUID last = UUID.fromString("00000000-0000-0000-0000-000000000002");
    db.update(
        "insert into connection(id,provider,label,encrypted_token) values(?,'mock','test',?)",
        first,
        new TokenVault(ROOT).encrypt(first, "rollback-test-token"));
    vault.rotate();
    db.update(
        "insert into connection(id,provider,label,encrypted_token)"
            + " values(?,'mock','test','v1:invalid')",
        last);
    String before = token(first);
    var keys = db.queryForList("select * from token_keyring order by id");
    assertThrows(IllegalStateException.class, vault::rotate);
    assertEquals(before, token(first));
    assertEquals("v1:invalid", token(last));
    assertEquals(keys, db.queryForList("select * from token_keyring order by id"));
    assertEquals("rollback-test-token", vault.decrypt(first, before));
  }
}
