package local.household.desktop;

import com.sun.net.httpserver.HttpServer;
import com.sun.security.auth.module.NTSystem;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Private desktop runtime. No Docker, external Java installation or plaintext backup staging. */
public final class Standalone implements AutoCloseable {
  static final byte[] MAGIC =
      "TYFI-BACKUP\0\1".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
  static final byte[] LEGACY_MAGIC =
      "HEARTH-BACKUP\0\1".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
  static final int RESTORE_LIMIT = 256 * 1024 * 1024;
  final Path resources, data, secrets, pg;
  final boolean windows = System.getProperty("os.name").startsWith("Windows");
  final ScheduledExecutorService schedule = Executors.newSingleThreadScheduledExecutor();
  Process backend;
  int dbPort, webPort;
  HttpServer control;
  ExecutorService controlExecutor;
  FileChannel lockChannel;
  FileLock ownership;
  volatile boolean stopping = false;

  Standalone(Path resources, Path data) throws IOException {
    this.resources = resources.toRealPath();
    this.data = data.toAbsolutePath().normalize();
    if (Files.isSymbolicLink(this.data)) throw new IOException("Unsafe data directory");
    Files.createDirectories(this.data);
    protect(this.data, true);
    secrets = this.data.resolve("secrets");
    Files.createDirectories(secrets);
    protect(secrets, true);
    pg = this.resources.resolve("postgres/bin");
  }

  static void protect(Path path, boolean directory) throws IOException {
    try {
      Files.setPosixFilePermissions(
          path, PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
    } catch (UnsupportedOperationException e) {
      var acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
      if (acl != null) {
        UserPrincipal owner = windowsProcessUser(path);
        // Elevated Windows processes can create files owned by the Administrators group.
        // PostgreSQL drops that group, so grant the signed-in user directly.
        if (!owner.equals(acl.getOwner())) acl.setOwner(owner);
        var b =
            AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class));
        if (directory) b.setFlags(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT);
        acl.setAcl(List.of(b.build()));
      }
    }
  }

  static UserPrincipal windowsProcessUser(Path path) throws IOException {
    var account = new NTSystem();
    String domain = account.getDomain();
    String name = account.getName();
    return path.getFileSystem()
        .getUserPrincipalLookupService()
        .lookupPrincipalByName(domain == null || domain.isBlank() ? name : domain + "\\" + name);
  }

  static String random() {
    return HexFormat.of().formatHex(new SecureRandom().generateSeed(32));
  }

  void secret(String name, boolean encoded) throws IOException {
    Path path = secrets.resolve(name);
    if (!Files.exists(path)) {
      Files.writeString(
          path,
          encoded
              ? Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32))
              : random(),
          StandardOpenOption.CREATE_NEW);
    }
    if (Files.isSymbolicLink(path)) throw new IOException("Unsafe secret file");
    protect(path, false);
  }

  String read(String name) throws IOException {
    return Files.readString(secrets.resolve(name)).strip();
  }

  Path executable(String name) {
    return pg.resolve(name + (windows ? ".exe" : ""));
  }

  ProcessBuilder process(List<String> command) {
    var p = new ProcessBuilder(command);
    p.environment().put("PGPASSWORD", safeAdmin());
    p.environment().put("PGCONNECT_TIMEOUT", "10");
    p.redirectError(ProcessBuilder.Redirect.DISCARD);
    return p;
  }

  String safeAdmin() {
    try {
      return read("db_admin_password");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  byte[] run(List<String> args, byte[] input, int seconds) throws Exception {
    return run(process(args), input, seconds);
  }

  private byte[] run(ProcessBuilder builder, byte[] input, int seconds) throws Exception {
    var p = builder.start();
    var executor = Executors.newSingleThreadExecutor();
    try {
      var output =
          executor.submit(
              () -> {
                try (var stream = p.getInputStream()) {
                  return stream.readAllBytes();
                }
              });
      if (input != null) {
        p.getOutputStream().write(input);
      }
      p.getOutputStream().close();
      if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        throw new IOException("Local operation timed out");
      }
      if (p.exitValue() != 0) throw new IOException("Local operation failed");
      return output.get(10, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
      if (p.isAlive()) p.destroyForcibly();
    }
  }

  List<String> pgCommand(String tool, String db, String... extra) {
    var c =
        new ArrayList<String>(
            List.of(
                executable(tool).toString(),
                "-h",
                "127.0.0.1",
                "-p",
                String.valueOf(dbPort),
                "-U",
                "postgres",
                "-d",
                db));
    c.addAll(List.of(extra));
    return c;
  }

  String sql(String db, String sql) throws Exception {
    return new String(
            run(
                pgCommand("psql", db, "-X", "-At", "-v", "ON_ERROR_STOP=1"),
                sql.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                60),
            java.nio.charset.StandardCharsets.UTF_8)
        .strip();
  }

  static int port() throws IOException {
    try (var socket = new java.net.ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))) {
      return socket.getLocalPort();
    }
  }

  public void start() throws Exception {
    Path runtime = data.resolve("runtime");
    Files.createDirectories(runtime);
    protect(runtime, true);
    lockChannel =
        FileChannel.open(
            runtime.resolve("owner.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    ownership = lockChannel.tryLock();
    if (ownership == null)
      throw new IOException("Tyfi is already running for this data directory");
    Files.deleteIfExists(runtime.resolve("address"));
    for (String s : List.of("db_admin_password", "db_app_password", "control_token"))
      secret(s, false);
    for (String s : List.of("token_key", "backup_key")) secret(s, true);
    Path password = secrets.resolve("household_password");
    if (!Files.isRegularFile(password, LinkOption.NOFOLLOW_LINKS)
        || read("household_password").length() < 14
        || read("household_password").getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
      throw new IOException("Create a household password before starting");
    protect(password, false);
    Path logs = data.resolve("logs");
    Files.createDirectories(logs);
    protect(logs, true);
    Path cluster = data.resolve("database");
    if (!Files.exists(cluster.resolve("PG_VERSION"))) {
      if (Files.exists(cluster) && Files.list(cluster).findAny().isPresent())
        throw new IOException(
            "Incomplete database initialization; preserve this folder for recovery");
      Path initLog = logs.resolve("initdb.log");
      if (!Files.exists(initLog)) Files.createFile(initLog);
      protect(initLog, false);
      var init =
          process(
                  List.of(
                      executable("initdb").toString(),
                      "-D",
                      cluster.toString(),
                      "-U",
                      "postgres",
                      "--pwfile=" + secrets.resolve("db_admin_password"),
                      "--encoding=UTF8",
                      "--locale=C",
                      "--auth-host=scram-sha-256",
                      "--auth-local=scram-sha-256"))
              .redirectError(ProcessBuilder.Redirect.appendTo(initLog.toFile()));
      run(init, null, 120);
    }
    if (!Files.readString(cluster.resolve("PG_VERSION")).strip().equals("17"))
      throw new IOException("This database needs a supported major-version migration");
    // A prior crashed supervisor may leave its own cluster alive. pg_ctl targets this data
    // directory only.
    var status =
        process(List.of(executable("pg_ctl").toString(), "-D", cluster.toString(), "status"))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start();
    if (status.waitFor(10, TimeUnit.SECONDS) && status.exitValue() == 0)
      run(
          List.of(
              executable("pg_ctl").toString(),
              "-D",
              cluster.toString(),
              "-m",
              "fast",
              "-w",
              "stop"),
          null,
          60);
    dbPort = port();
    Path pgLog = logs.resolve("postgres.log");
    if (!Files.exists(pgLog)) Files.createFile(pgLog);
    protect(pgLog, false);
    // On Windows the database can inherit pg_ctl's output handle after pg_ctl exits.
    run(
        process(
                List.of(
                    executable("pg_ctl").toString(),
                    "-D",
                    cluster.toString(),
                    "-l",
                    pgLog.toString(),
                    "-o",
                    "-h 127.0.0.1 -p "
                        + dbPort
                        + " -c unix_socket_directories= -c log_min_error_statement=panic -c"
                        + " log_error_verbosity=terse",
                    "-w",
                    "start"))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD),
        null,
        90);
    if (sql("postgres", "select count(*) from pg_roles where rolname='finance_app'").equals("0"))
      sql("postgres", "CREATE ROLE finance_app LOGIN PASSWORD '" + read("db_app_password") + "';");
    if (sql("postgres", "select count(*) from pg_database where datname='finance'").equals("0"))
      sql("postgres", "CREATE DATABASE finance;");
    sql("finance", "REVOKE CREATE ON SCHEMA public FROM PUBLIC;");
    webPort = port();
    recoverInterruptedRestore();
    startBackend();
    Files.deleteIfExists(restoreJournal());
    control = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
    control.createContext(
        "/",
        exchange -> {
          try {
            String host = exchange.getRequestHeaders().getFirst("Host");
            String supplied = exchange.getRequestHeaders().getFirst("X-Tyfi-Control");
            if (!exchange.getRemoteAddress().getAddress().isLoopbackAddress()
                || !Objects.equals(host, "127.0.0.1:" + control.getAddress().getPort())
                || supplied == null
                || !MessageDigest.isEqual(supplied.getBytes(), read("control_token").getBytes())) {
              exchange.sendResponseHeaders(403, -1);
              return;
            }
            String result;
            if (exchange.getRequestMethod().equals("POST")
                && exchange.getRequestURI().getPath().equals("/backup")) {
              result = "Encrypted backup saved: " + backup().getFileName();
            } else if (exchange.getRequestMethod().equals("POST")
                && exchange.getRequestURI().getPath().equals("/restore")) {
              byte[] body = exchange.getRequestBody().readNBytes(16385);
              if (body.length > 16384) throw new IOException("Request too large");
              var fields = form(new String(body, java.nio.charset.StandardCharsets.UTF_8));
              if (!"RESTORE_HOUSEHOLD".equals(fields.get("confirmation")))
                throw new IOException("Confirmation required");
              restore(
                  Path.of(fields.get("backup")),
                  Path.of(fields.get("key")),
                  fields.getOrDefault("tokenKey", "").isEmpty()
                      ? null
                      : Path.of(fields.get("tokenKey")));
              result = "Restore complete. Sign in using the login stored in that backup.";
            } else if (exchange.getRequestMethod().equals("POST")
                && exchange.getRequestURI().getPath().equals("/password")) {
              byte[] body = exchange.getRequestBody().readNBytes(2049);
              if (body.length > 2048) throw new IOException("Request too large");
              resetPassword(
                  form(new String(body, java.nio.charset.StandardCharsets.UTF_8)).get("password"));
              result = "Household password reset. Sign in again; existing sessions are revoked.";
            } else if (exchange.getRequestMethod().equals("POST")
                && exchange.getRequestURI().getPath().equals("/plaid")) {
              byte[] body = exchange.getRequestBody().readNBytes(1025);
              if (body.length > 1024) throw new IOException("Request too large");
              var fields = form(new String(body, java.nio.charset.StandardCharsets.UTF_8));
              configurePlaid(fields.get("clientId"), fields.get("secret"));
              result =
                  "Your credentials were saved privately on this computer. Sign in and open"
                      + " Connections. Production access and bank support are checked when you"
                      + " connect.";
            } else if (exchange.getRequestMethod().equals("POST")
                && exchange.getRequestURI().getPath().equals("/shutdown")) {
              result = "Stopping Tyfi";
              new Thread(
                      () -> {
                        try {
                          Thread.sleep(250);
                        } catch (InterruptedException ignored) {
                        }
                        close();
                        System.exit(0);
                      })
                  .start();
            } else {
              exchange.sendResponseHeaders(404, -1);
              return;
            }
            byte[] text = result.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, text.length);
            exchange.getResponseBody().write(text);
          } catch (Exception e) {
            byte[] text =
                (exchange.getRequestURI().getPath().equals("/plaid")
                        ? "Plaid setup could not complete. Use your own 24-character production"
                              + " client ID and production secret. Disconnect existing Plaid"
                              + " connections and cancel pending links before changing credentials;"
                              + " then retry."
                        : "Local operation failed. Existing recovery material is preserved; check"
                              + " the selected backup/key and retry.")
                    .getBytes();
            exchange.sendResponseHeaders(400, text.length);
            exchange.getResponseBody().write(text);
          } finally {
            exchange.close();
          }
        });
    controlExecutor = Executors.newFixedThreadPool(2);
    control.setExecutor(controlExecutor);
    control.start();
    Files.writeString(
        runtime.resolve("address"),
        "http://127.0.0.1:"
            + webPort
            + "\nhttp://127.0.0.1:"
            + control.getAddress().getPort()
            + "\n",
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING);
    protect(runtime.resolve("address"), false);
    schedule.scheduleWithFixedDelay(
        () -> {
          try {
            backup();
          } catch (Exception e) {
            try {
              Files.writeString(
                  data.resolve("backup-status.txt"),
                  "Automatic backup failed at "
                      + Instant.now()
                      + ". Use Back Up Now and verify free disk space.");
            } catch (IOException ignored) {
            }
          }
        },
        10,
        86400,
        TimeUnit.SECONDS);
  }

  void startBackend() throws Exception {
    var props = new Properties();
    props.setProperty(
        "spring.datasource.url", "jdbc:postgresql://127.0.0.1:" + dbPort + "/finance");
    props.setProperty("db_admin_password", read("db_admin_password"));
    props.setProperty("db_app_password", read("db_app_password"));
    props.setProperty("household_password", read("household_password"));
    props.setProperty("token_key", read("token_key"));
    props.setProperty("server.address", "127.0.0.1");
    props.setProperty("server.port", String.valueOf(webPort));
    props.setProperty("finance.zone", ZoneId.systemDefault().getId());
    props.setProperty(
        "spring.web.resources.static-locations", resources.resolve("frontend").toUri().toString());
    props.setProperty("finance.desktop", "true");
    props.setProperty("finance.plaid.secrets-dir", data.resolve("secrets").toString());
    props.setProperty("server.tomcat.accesslog.enabled", "false");
    Path config = data.resolve("runtime/backend.properties");
    try (var output = Files.newOutputStream(config)) {
      props.store(output, "Private local runtime configuration");
    }
    protect(config, false);
    Path java = resources.resolve("java/bin/java" + (windows ? ".exe" : ""));
    Path log = data.resolve("logs/backend.log");
    if (!Files.exists(log)) Files.createFile(log);
    protect(log, false);
    backend =
        new ProcessBuilder(
                java.toString(),
                "-Xmx384m",
                "-jar",
                resources.resolve("finance.jar").toString(),
                "--spring.config.additional-location=" + config.toUri())
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
            .start();
    var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    for (int i = 0; i < 120; i++) {
      if (!backend.isAlive()) throw new IOException("Backend startup failed");
      try {
        var response =
            client.send(
                HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + webPort + "/actuator/health"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() == 200) return;
      } catch (IOException ignored) {
      }
      Thread.sleep(500);
    }
    throw new IOException("Backend startup timed out");
  }

  void stopBackend() throws InterruptedException {
    if (backend != null && backend.isAlive()) {
      backend.destroy();
      if (!backend.waitFor(20, TimeUnit.SECONDS)) backend.destroyForcibly().waitFor();
    }
  }

  static byte[] key(Path path) throws IOException {
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Key file required");
    byte[] key = Base64.getDecoder().decode(Files.readString(path).strip());
    if (key.length != 32) throw new IOException("Invalid key");
    return key;
  }

  synchronized Path backup() throws Exception {
    if (stopping) throw new IOException("Stopping");
    Path folder = data.resolve("backups");
    Files.createDirectories(folder);
    protect(folder, true);
    Path file =
        folder.resolve(
            "tyfi-"
                + Instant.now().toString().replace(":", "")
                + "-"
                + UUID.randomUUID()
                + ".tfb");
    Path partial = Path.of(file + ".partial");
    var command = pgCommand("pg_dump", "finance", "--format=custom", "--compress=gzip:6");
    var p = process(command).start();
    try (var output = Files.newOutputStream(partial, StandardOpenOption.CREATE_NEW)) {
      protect(partial, false);
      byte[] nonce = new SecureRandom().generateSeed(12);
      byte[] header = ByteBuffer.allocate(MAGIC.length + 12).put(MAGIC).put(nonce).array();
      output.write(header);
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.ENCRYPT_MODE,
          new SecretKeySpec(key(secrets.resolve("backup_key")), "AES"),
          new GCMParameterSpec(128, nonce));
      cipher.updateAAD(header);
      try (var encrypted = new CipherOutputStream(output, cipher);
          var source = p.getInputStream()) {
        source.transferTo(encrypted);
      }
      if (!p.waitFor(180, TimeUnit.SECONDS) || p.exitValue() != 0)
        throw new IOException("Backup failed");
    } catch (Exception e) {
      p.destroyForcibly();
      Files.deleteIfExists(partial);
      throw e;
    }
    Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE);
    Files.writeString(
        data.resolve("backup-status.txt"), "Encrypted backup succeeded at " + Instant.now());
    protect(data.resolve("backup-status.txt"), false);
    return file;
  }

  static byte[] decrypt(Path file, Path keyPath) throws Exception {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
        || Files.size(file) > RESTORE_LIMIT
        || Files.size(file) < MAGIC.length + 28)
      throw new IOException("Backup must be a regular file, at most 256 MB");
    byte[] all = Files.readAllBytes(file);
    int magicLength;
    if (Arrays.equals(MAGIC, Arrays.copyOf(all, MAGIC.length))) {
      magicLength = MAGIC.length;
    } else if (Arrays.equals(LEGACY_MAGIC, Arrays.copyOf(all, LEGACY_MAGIC.length))) {
      magicLength = LEGACY_MAGIC.length;
    } else {
      throw new IOException("Unsupported backup format");
    }
    if (all.length < magicLength + 28) throw new IOException("Truncated backup");
    byte[] header = Arrays.copyOf(all, magicLength + 12);
    var cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(
        Cipher.DECRYPT_MODE,
        new SecretKeySpec(key(keyPath), "AES"),
        new GCMParameterSpec(128, Arrays.copyOfRange(header, magicLength, header.length)));
    cipher.updateAAD(header);
    byte[] plain = cipher.doFinal(all, header.length, all.length - header.length);
    if (plain.length < 5 || !Arrays.equals(Arrays.copyOf(plain, 5), "PGDMP".getBytes()))
      throw new IOException("Not a database backup");
    return plain;
  }

  int schemaVersion() throws IOException {
    try (var jar = new java.util.jar.JarFile(resources.resolve("finance.jar").toFile())) {
      var pattern =
          java.util.regex.Pattern.compile("BOOT-INF/classes/db/migration/V([0-9]+)__.*\\.sql");
      return jar.stream()
          .map(java.util.jar.JarEntry::getName)
          .map(pattern::matcher)
          .filter(java.util.regex.Matcher::matches)
          .mapToInt(m -> Integer.parseInt(m.group(1)))
          .max()
          .orElseThrow();
    }
  }

  synchronized void restore(Path file, Path keyPath, Path tokenKey) throws Exception {
    byte[] plain = decrypt(file, keyPath);
    try {
      byte[] newToken = tokenKey == null ? null : key(tokenKey);
      try {
        stopBackend();
        try {
          Path before = backup();
          if (Files.size(before) > RESTORE_LIMIT)
            throw new IOException("The current household backup exceeds the recovery limit");
          String previousToken = read("token_key");
          replacePrivateFile(restoreJournal(), before.getFileName() + "\n" + previousToken);
          applyArchive(plain);
          if (newToken != null) {
            replacePrivateFile(
                secrets.resolve("token_key.previous-" + UUID.randomUUID()), previousToken);
            replacePrivateFile(secrets.resolve("token_key"), Base64.getEncoder().encodeToString(newToken));
          }
          startBackend();
          Files.delete(restoreJournal());
        } catch (Exception failure) {
          Arrays.fill(plain, (byte) 0);
          try {
            stopBackend();
            recoverInterruptedRestore();
            startBackend();
            Files.deleteIfExists(restoreJournal());
          } catch (Exception recovery) {
            failure.addSuppressed(recovery);
          }
          throw failure;
        }
      } finally {
        if (newToken != null) Arrays.fill(newToken, (byte) 0);
      }
    } finally {
      Arrays.fill(plain, (byte) 0);
    }
  }

  private Path restoreJournal() {
    return secrets.resolve("restore-in-progress");
  }

  private void recoverInterruptedRestore() throws Exception {
    Path journal = restoreJournal();
    if (!Files.exists(journal, LinkOption.NOFOLLOW_LINKS)) return;
    if (!Files.isRegularFile(journal, LinkOption.NOFOLLOW_LINKS) || Files.size(journal) > 512)
      throw new IOException("Invalid restore recovery record");
    String[] recovery = Files.readString(journal).split("\n", -1);
    if (recovery.length != 2 || !recovery[0].matches("(tyfi-[A-Za-z0-9.-]+\\.tfb|finance-[A-Za-z0-9.-]+\\.hfb)"))
      throw new IOException("Invalid restore recovery record");
    byte[] previous =
        decrypt(data.resolve("backups").resolve(recovery[0]), secrets.resolve("backup_key"));
    try {
      applyArchive(previous);
      replacePrivateFile(secrets.resolve("token_key"), recovery[1]);
    } finally {
      Arrays.fill(previous, (byte) 0);
    }
  }

  private void replacePrivateFile(Path destination, String value) throws IOException {
    Path staged = Files.createTempFile(secrets, "restore-", ".private");
    try {
      protect(staged, false);
      Files.writeString(staged, value);
      Files.move(
          staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(staged);
    }
  }

  void applyArchive(byte[] archive) throws Exception {
    // One manual transaction replaces public schema, including tables absent from older backups.
    // No COMMIT is sent unless pg_restore finishes successfully; EOF otherwise rolls back.
    var export =
        process(
                List.of(
                    executable("pg_restore").toString(),
                    "--clean",
                    "--if-exists",
                    "--no-owner",
                    "--exit-on-error",
                    "--file=-"))
            .start();
    var apply =
        process(pgCommand("psql", "finance", "-X", "-q", "-v", "ON_ERROR_STOP=1"))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start();
    var workers = Executors.newFixedThreadPool(2);
    try {
      var input =
          workers.submit(
              () -> {
                try (var output = export.getOutputStream()) {
                  output.write(archive);
                }
                return null;
              });
      var transaction =
          workers.submit(
              () -> {
                try (var destination = apply.getOutputStream();
                    var source = export.getInputStream()) {
                  destination.write(
                      "BEGIN;\nDROP SCHEMA public CASCADE;\nCREATE SCHEMA public;\n"
                          .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                  source.transferTo(destination);
                  if (!export.waitFor(180, TimeUnit.SECONDS) || export.exitValue() != 0)
                    throw new IOException("Restore archive could not be decoded");
                  destination.write(
                      ("DO $$ BEGIN IF (SELECT count(*) FROM public.household) <> 1 OR EXISTS"
                              + " (SELECT 1 FROM public.flyway_schema_history WHERE NOT success OR"
                              + " (version IS NOT NULL AND version::numeric > "
                              + schemaVersion()
                              + ")) THEN RAISE EXCEPTION 'Incompatible household backup'; END IF;"
                              + " END $$;\n"
                              + "COMMIT;\n")
                          .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                }
                return null;
              });
      input.get(180, TimeUnit.SECONDS);
      transaction.get(180, TimeUnit.SECONDS);
      if (!apply.waitFor(180, TimeUnit.SECONDS) || apply.exitValue() != 0)
        throw new IOException("Restore transaction failed");
    } finally {
      workers.shutdownNow();
      if (export.isAlive()) export.destroyForcibly();
      if (apply.isAlive()) apply.destroyForcibly();
    }
  }

  synchronized void configurePlaid(String clientId, String secret) throws Exception {
    if (clientId == null
        || secret == null
        || !clientId.matches("[a-fA-F0-9]{24}")
        || !secret.matches("[a-fA-F0-9]{30,128}")) throw new IOException("Invalid credentials");
    Path destination = secrets.resolve("plaid_credentials");
    if (Files.isSymbolicLink(destination)) throw new IOException("Unsafe secret file");
    Path staged = null;
    byte[] previous = Files.exists(destination) ? Files.readAllBytes(destination) : null;
    stopBackend();
    try {
      if (!sql(
                  "finance",
                  "select count(*) from connection where provider='plaid' and"
                      + " status<>'DISCONNECTED'")
              .equals("0")
          || !sql(
                  "finance",
                  "select count(*) from plaid_link_session where state in ('CREATING','WAITING')")
              .equals("0"))
        throw new IOException(
            "Disconnect existing connections and cancel pending links before changing credentials");
      staged = Files.createTempFile(secrets, "plaid-", ".private");
      protect(staged, false);
      Files.writeString(staged, clientId + "\n" + secret);
      Files.move(
          staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      if (staged != null) Files.deleteIfExists(staged);
      try {
        startBackend();
      } catch (Exception failure) {
        if (previous == null) Files.deleteIfExists(destination);
        else {
          Files.write(destination, previous);
          protect(destination, false);
        }
        startBackend();
        throw failure;
      } finally {
        if (previous != null) Arrays.fill(previous, (byte) 0);
      }
    }
  }

  synchronized void resetPassword(String password) throws Exception {
    if (password == null
        || password.length() < 14
        || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72
        || !password.equals(password.strip())) throw new IOException("Invalid password");
    stopBackend();
    byte[] previous = Files.readAllBytes(secrets.resolve("household_password"));
    try {
      backup();
      Files.writeString(secrets.resolve("household_password"), password);
      protect(secrets.resolve("household_password"), false);
      var p =
          new ProcessBuilder(
              resources.resolve("java/bin/java" + (windows ? ".exe" : "")).toString(),
              "-jar",
              resources.resolve("finance.jar").toString(),
              "--reset-household-password");
      p.environment().put("FINANCE_SECRETS_DIR", secrets.toString());
      p.environment()
          .put("SPRING_DATASOURCE_URL", "jdbc:postgresql://127.0.0.1:" + dbPort + "/finance");
      var child =
          p.redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      if (!child.waitFor(60, TimeUnit.SECONDS) || child.exitValue() != 0) {
        child.destroyForcibly();
        Files.write(secrets.resolve("household_password"), previous);
        throw new IOException("Password recovery failed");
      }
    } finally {
      Arrays.fill(previous, (byte) 0);
      startBackend();
    }
  }

  static Map<String, String> form(String body) {
    var values = new HashMap<String, String>();
    for (String field : body.split("&")) {
      var parts = field.split("=", 2);
      if (parts.length == 2) {
        String key = URLDecoder.decode(parts[0], java.nio.charset.StandardCharsets.UTF_8);
        if (values.put(key, URLDecoder.decode(parts[1], java.nio.charset.StandardCharsets.UTF_8))
            != null) throw new IllegalArgumentException("Repeated field");
      }
    }
    return values;
  }

  @Override
  public synchronized void close() {
    if (stopping) return;
    stopping = true;
    schedule.shutdownNow();
    if (control != null) control.stop(0);
    if (controlExecutor != null) controlExecutor.shutdownNow();
    try {
      stopBackend();
    } catch (Exception ignored) {
    }
    try {
      if (dbPort > 0)
        run(
            List.of(
                executable("pg_ctl").toString(),
                "-D",
                data.resolve("database").toString(),
                "-m",
                "fast",
                "-w",
                "stop"),
            null,
            60);
    } catch (Exception ignored) {
    }
    try {
      if (ownership != null) {
        Files.deleteIfExists(data.resolve("runtime/address"));
        ownership.release();
      }
      if (lockChannel != null) lockChannel.close();
    } catch (IOException ignored) {
    }
  }

  public static void main(String[] args) throws Exception {
    if (args.length != 2)
      throw new IllegalArgumentException("Resources and private data directory required");
    var app = new Standalone(Path.of(args[0]), Path.of(args[1]));
    Runtime.getRuntime().addShutdownHook(new Thread(app::close));
    try {
      app.start();
      System.out.println("Tyfi local runtime ready");
      new CountDownLatch(1).await();
    } catch (Exception e) {
      app.close();
      System.err.println("Tyfi local runtime failed. Recovery files are preserved.");
      System.exit(1);
    }
  }
}
