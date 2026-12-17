package local.household.desktop;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.time.Duration;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Disposable fixture only. Never point this test at an existing household directory. */
public final class RuntimeTest {
  static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  public static void main(String[] args) throws Exception {
    Path resources = Path.of(args[0]), data = Path.of(args[1]);
    if (args.length == 3 && args[2].equals("--installer-fixture")) {
      String password = Files.readString(data.resolve("secrets/household_password"));
      if (!password.startsWith("synthetic-installer-"))
        throw new IllegalArgumentException("The installer fixture requires a synthetic household");
      try (var app = new Standalone(resources, data)) {
        Runtime.getRuntime().addShutdownHook(new Thread(app::close));
        app.start();
        new java.util.concurrent.CountDownLatch(1).await();
      }
      return;
    }
    if (Files.exists(data))
      throw new IllegalArgumentException("Choose a new isolated fixture directory");
    Files.createDirectories(data.resolve("secrets"));
    String password = "isolated-runtime-test-" + UUID.randomUUID();
    Files.writeString(data.resolve("secrets/household_password"), password);
    var app = new Standalone(resources, data);
    Runtime.getRuntime().addShutdownHook(new Thread(app::close));
    try {
      app.start();
      check(
          app.sql("finance", "select max(version::integer) from flyway_schema_history")
              .equals(Integer.toString(app.schemaVersion())),
          "Migrations did not reach the packaged schema version");
      boolean invalidSetupRefused = false;
      try {
        app.configurePlaid("invalid", "invalid");
      } catch (Exception expected) {
        invalidSetupRefused = true;
      }
      check(
          invalidSetupRefused && app.backend.isAlive(), "Invalid Plaid setup changed the runtime");
      String setupId = "a".repeat(24), setupSecret = "b".repeat(64);
      app.configurePlaid(setupId, setupSecret);
      Path credentials = data.resolve("secrets/plaid_credentials");
      check(
          Files.readString(credentials).equals(setupId + "\n" + setupSecret),
          "Native credential setup lost the credential pair");
      if (app.windows) {
        var attributes = Files.getFileAttributeView(credentials, AclFileAttributeView.class);
        var owner = Standalone.windowsProcessUser(credentials);
        var entries = attributes.getAcl();
        check(
            owner.equals(attributes.getOwner())
                && entries.size() == 1
                && owner.equals(entries.getFirst().principal())
                && entries.getFirst().type() == AclEntryType.ALLOW,
            "Plaid credential ACL grants access beyond the owner");
      } else {
        check(
            Files.getPosixFilePermissions(credentials)
                .equals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")),
            "Plaid credentials are not owner-only");
      }
      check(app.backend.isAlive(), "Native setup did not restart the backend");
      var cookies = new CookieManager();
      var http =
          HttpClient.newBuilder()
              .cookieHandler(cookies)
              .connectTimeout(Duration.ofSeconds(10))
              .build();
      String base = "http://127.0.0.1:" + app.webPort;
      check(
          http.send(
                  HttpRequest.newBuilder(URI.create(base + "/")).GET().build(),
                  HttpResponse.BodyHandlers.ofString())
              .body()
              .contains("/assets/"),
          "Bundled frontend did not render");
      check(
          http.send(
                      HttpRequest.newBuilder(URI.create(base + "/api/accounts")).GET().build(),
                      HttpResponse.BodyHandlers.discarding())
                  .statusCode()
              == 401,
          "Accounts not protected");
      String csrf =
          field(
              http.send(
                      HttpRequest.newBuilder(URI.create(base + "/api/csrf")).GET().build(),
                      HttpResponse.BodyHandlers.ofString())
                  .body(),
              "token");
      var login =
          HttpRequest.newBuilder(URI.create(base + "/api/login"))
              .header("Content-Type", "application/x-www-form-urlencoded")
              .header("X-CSRF-TOKEN", csrf)
              .POST(
                  HttpRequest.BodyPublishers.ofString(
                      "username=household&password="
                          + URLEncoder.encode(password, StandardCharsets.UTF_8)))
              .build();
      check(
          http.send(login, HttpResponse.BodyHandlers.discarding()).statusCode() == 204,
          "Bundled backend login failed");
      check(
          http.send(
                      HttpRequest.newBuilder(URI.create(base + "/api/workspace")).GET().build(),
                      HttpResponse.BodyHandlers.discarding())
                  .statusCode()
              == 200,
          "Authenticated workspace unavailable");
      String id = UUID.randomUUID().toString();
      app.sql(
          "finance", "insert into institution(id,name) values('" + id + "','Runtime synthetic');");
      UUID enrollment = UUID.randomUUID();
      String encryptedEnrollment = enrollmentFixture(data, enrollment);
      app.sql(
          "finance",
          "insert into plaid_link_session(id,state,encrypted_state,expires_at) values('"
              + enrollment
              + "','WAITING','"
              + encryptedEnrollment
              + "','2099-01-01');");
      check(
          http.send(
                  HttpRequest.newBuilder(URI.create(base + "/api/plaid/link")).GET().build(),
                  HttpResponse.BodyHandlers.ofString())
              .body()
              .contains("https://secure.plaid.com/hl/recovery-fixture"),
          "Encrypted enrollment could not be read before backup");
      Path backup = app.backup();
      byte[] bytes = Standalone.decrypt(backup, data.resolve("secrets/backup_key"));
      check(
          new String(Arrays.copyOf(bytes, 5), StandardCharsets.US_ASCII).equals("PGDMP"),
          "Backup format mismatch");
      check(backup.getFileName().toString().endsWith(".tfb"), "New backup extension is missing");
      Path legacy = data.resolve("legacy-test.hfb");
      byte[] nonce = new java.security.SecureRandom().generateSeed(12);
      byte[] header = java.nio.ByteBuffer.allocate(Standalone.LEGACY_MAGIC.length + nonce.length)
          .put(Standalone.LEGACY_MAGIC).put(nonce).array();
      Path backupKey = data.resolve("secrets/backup_key");
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Standalone.key(backupKey), "AES"),
          new GCMParameterSpec(128, nonce));
      cipher.updateAAD(header);
      Files.write(legacy, header);
      Files.write(legacy, cipher.doFinal(bytes), StandardOpenOption.APPEND);
      byte[] legacyBytes = Standalone.decrypt(legacy, backupKey);
      check(Arrays.equals(bytes, legacyBytes), "Legacy encrypted backup did not decrypt");
      Arrays.fill(legacyBytes, (byte) 0);
      Arrays.fill(bytes, (byte) 0);
      byte[] corrupt = Files.readAllBytes(backup);
      corrupt[corrupt.length - 1] ^= 1;
      Path bad = data.resolve("tampered.tfb");
      Files.write(bad, corrupt);
      boolean refused = false;
      try {
        app.restore(bad, data.resolve("secrets/backup_key"), null);
      } catch (Exception expected) {
        refused = true;
      }
      check(
          refused && app.backend.isAlive(),
          "Tampered backup was not rejected before stopping services");
      app.sql(
          "finance",
          "insert into institution(id,name) values('" + UUID.randomUUID() + "','After backup');");
      app.restore(legacy, backupKey, null);
      check(
          app.sql(
                  "finance",
                  "select encrypted_state from plaid_link_session where id='" + enrollment + "'")
              .equals(encryptedEnrollment),
          "Encrypted enrollment changed during restore");
      String restoredCsrf =
          field(
              http.send(
                      HttpRequest.newBuilder(URI.create(base + "/api/csrf")).GET().build(),
                      HttpResponse.BodyHandlers.ofString())
                  .body(),
              "token");
      check(
          http.send(
                      HttpRequest.newBuilder(URI.create(base + "/api/login"))
                          .header("Content-Type", "application/x-www-form-urlencoded")
                          .header("X-CSRF-TOKEN", restoredCsrf)
                          .POST(
                              HttpRequest.BodyPublishers.ofString(
                                  "username=household&password="
                                      + URLEncoder.encode(password, StandardCharsets.UTF_8)))
                          .build(),
                      HttpResponse.BodyHandlers.discarding())
                  .statusCode()
              == 204,
          "Restored login failed");
      check(
          http.send(
                  HttpRequest.newBuilder(URI.create(base + "/api/plaid/link")).GET().build(),
                  HttpResponse.BodyHandlers.ofString())
              .body()
              .contains("https://secure.plaid.com/hl/recovery-fixture"),
          "Restored enrollment root-key recovery failed");
      check(
          app.sql("finance", "select count(*) from institution").equals("1"),
          "Native restore count mismatch");
      app.stopBackend();
      app.sql(
          "finance",
          "DROP INDEX IF EXISTS"
              + " ledger_transfer_outflow_match,ledger_transfer_inflows,ledger_duplicate_source_match;"
              + " DROP TABLE plaid_link_session,anomaly_review,forecast_plan,saved_report; ALTER"
              + " TABLE connection DROP COLUMN provider_institution_id,DROP COLUMN"
              + " provider_item_id; DELETE FROM flyway_schema_history WHERE version::integer>=9;"
              + " ALTER TABLE workspace_preference DROP COLUMN theme; ALTER TABLE connection DROP"
              + " CONSTRAINT connection_status_check; ALTER TABLE connection ADD CONSTRAINT"
              + " connection_status_check CHECK(status IN"
              + " ('CONNECTED','ERROR','REAUTH_REQUIRED'));"
              + " ALTER TABLE account DROP COLUMN credit_balance;"
              + " ALTER TABLE balance_snapshot DROP COLUMN credit_balance;");
      String sampleConnection = UUID.randomUUID().toString(),
          sampleAccount = UUID.randomUUID().toString();
      app.sql(
          "finance",
          "insert into connection(id,provider,label,status) values('"
              + sampleConnection
              + "','mock','Old sample','CONNECTED');insert into"
              + " account(id,connection_id,name,type,currency,balance,source,balance_source,balance_as_of)"
              + " values('"
              + sampleAccount
              + "','"
              + sampleConnection
              + "','Old sample','CHECKING','USD',100000,'MOCK','MOCK',now());insert into"
              + " net_worth_snapshot(snapshot_date,assets,liabilities,complete,membership,fx_used)"
              + " values(current_date,100000,0,true,jsonb_build_array(jsonb_build_object('kind','POLICY','policy','TEST'),jsonb_build_object('kind','ACCOUNT','accountId','"
              + sampleAccount
              + "','source','MOCK','currency','USD','type','CHECKING','nativeAmount','100000','excludedFromTotals',false)),'{\"rates\":[],\"missing\":[]}');");
      Path previousVersion = app.backup();
      app.sql("finance", "update account set balance_source='MANUAL' where id='" + sampleAccount + "'");
      Path rejectedMigration = app.backup();
      app.sql("finance", "update account set balance_source='MOCK' where id='" + sampleAccount + "'");
      app.startBackend();
      String preserved = UUID.randomUUID().toString();
      app.sql("finance", "insert into institution(id,name) values('" + preserved + "','Current household');");
      String oldRoot = app.read("token_key");
      Path alternateRoot = data.resolve("restore-test-root");
      Files.writeString(alternateRoot, Base64.getEncoder().encodeToString(new byte[32]));
      boolean migrationRefused = false;
      try {
        app.restore(rejectedMigration, data.resolve("secrets/backup_key"), alternateRoot);
      } catch (Exception expected) {
        migrationRefused = true;
      }
      check(migrationRefused && app.backend.isAlive(), "Restore migration failure stopped the household");
      check(app.sql("finance", "select name from institution where id='" + preserved + "'")
          .equals("Current household"), "Restore migration failure replaced the current household");
      check(app.read("token_key").equals(oldRoot), "Restore migration failure replaced the token key");
      app.restore(previousVersion, data.resolve("secrets/backup_key"), null);
      check(
          app.sql(
                  "finance",
                  "select count(*) from flyway_schema_history where version='9' and success")
              .equals("1"),
          "Older backup was not migrated after restore");
      check(
          app.sql("finance", "select count(*) from institution").equals("1"),
          "Older backup data lost");
      check(
          app.sql("finance", "select count(*) from account where source='MOCK'").equals("0")
              && app.sql("finance", "select count(*) from connection where provider='mock'")
                  .equals("0")
              && app.sql("finance", "select count(*) from net_worth_snapshot").equals("0"),
          "Old backup reintroduced demo accounts or fictitious net worth");
      app.stopBackend();
      app.sql(
          "finance",
          "update flyway_schema_history set version='999' where version=(select"
              + " max(version::integer)::text from flyway_schema_history)");
      Path futureVersion = app.backup();
      app.sql(
          "finance",
          "update flyway_schema_history set version='"
              + app.schemaVersion()
              + "' where version='999'");
      app.startBackend();
      boolean incompatible = false;
      try {
        app.restore(futureVersion, data.resolve("secrets/backup_key"), null);
      } catch (Exception expected) {
        incompatible = true;
      }
      check(
          incompatible
              && app.sql("finance", "select max(version::integer) from flyway_schema_history")
                  .equals(Integer.toString(app.schemaVersion())),
          "Incompatible restore did not roll back");
      app.resetPassword("isolated-reset-password-1234");
      check(app.backend.isAlive(), "Password reset failed to restart backend");
      var other = new Standalone(resources, data);
      boolean locked = false;
      try {
        other.start();
      } catch (Exception expected) {
        locked = true;
      } finally {
        other.close();
      }
      check(
          locked && Files.exists(data.resolve("runtime/address")),
          "Second runtime damaged the active instance");
      int port = app.dbPort;
      app.close();
      try (var ignored = new java.net.Socket("127.0.0.1", port)) {
        throw new AssertionError("Database remained running after quit");
      } catch (java.net.ConnectException expected) {
      }
      app = new Standalone(resources, data);
      app.start();
      check(
          app.sql("finance", "select count(*) from institution").equals("1"),
          "Data lost across restart");
      app.close();
      System.out.println(
          "Standalone runtime passed: authentication, packaged migrations, encrypted enrollment"
              + " recovery, encrypted backup/tampering, restore, password recovery, single-instance"
              + " safety, shutdown and persistent restart.");
    } finally {
      app.close();
    }
  }

  static String enrollmentFixture(Path data, UUID id) throws Exception {
    byte[] key =
        Base64.getDecoder().decode(Files.readString(data.resolve("secrets/token_key")).trim());
    byte[] nonce = new byte[12];
    new java.security.SecureRandom().nextBytes(nonce);
    var cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(
        javax.crypto.Cipher.ENCRYPT_MODE,
        new javax.crypto.spec.SecretKeySpec(key, "AES"),
        new javax.crypto.spec.GCMParameterSpec(128, nonce));
    cipher.updateAAD(id.toString().getBytes(StandardCharsets.UTF_8));
    byte[] encrypted =
        cipher.doFinal(
            "{\"linkToken\":\"fixture-only\",\"url\":\"https://secure.plaid.com/hl/recovery-fixture\"}"
                .getBytes(StandardCharsets.UTF_8));
    Arrays.fill(key, (byte) 0);
    return "v1:"
        + Base64.getEncoder()
            .encodeToString(
                java.nio.ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce)
                    .put(encrypted)
                    .array());
  }

  static String field(String json, String field) {
    var p = java.util.regex.Pattern.compile("\\\"" + field + "\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"");
    var m = p.matcher(json);
    if (!m.find()) throw new IllegalStateException("CSRF token missing");
    return m.group(1);
  }
}
