package local.household.desktop;

import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded load/recovery tests, using fresh synthetic household directories only. */
public final class StressTest {
  static HttpClient http;
  static String base, csrf;
  static final Map<String, List<Long>> timings = new TreeMap<>();
  static final AtomicReference<Standalone> running = new AtomicReference<>();

  static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  static HttpResponse<String> request(String method, String path, String body, boolean token)
      throws Exception {
    var b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(90));
    if (token) b.header("X-CSRF-TOKEN", csrf);
    return http.send(
        b.header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  static void login(Standalone app, String password) throws Exception {
    base = "http://127.0.0.1:" + app.webPort;
    http =
        HttpClient.newBuilder()
            .cookieHandler(new CookieManager())
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    csrf = RuntimeTest.field(request("GET", "/api/csrf", null, false).body(), "token");
    var response =
        http.send(
            HttpRequest.newBuilder(URI.create(base + "/api/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("X-CSRF-TOKEN", csrf)
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        "username=household&password="
                            + URLEncoder.encode(password, java.nio.charset.StandardCharsets.UTF_8)))
                .build(),
            HttpResponse.BodyHandlers.discarding());
    check(response.statusCode() == 204, "Login failed");
    csrf = RuntimeTest.field(request("GET", "/api/csrf", null, false).body(), "token");
  }

  static void load(List<String> paths, int count, int concurrency, String label) throws Exception {
    long start = System.nanoTime();
    try (var pool = Executors.newFixedThreadPool(concurrency)) {
      var results = new ArrayList<Future<?>>();
      for (int i = 0; i < count; i++) {
        String path = paths.get(i % paths.size());
        results.add(
            pool.submit(
                () -> {
                  long before = System.nanoTime();
                  try {
                    check(
                        request("GET", path, null, false).statusCode() == 200,
                        "HTTP failure: " + path);
                    synchronized (timings) {
                      timings
                          .computeIfAbsent(
                              label + " " + path.split("\\?")[0], k -> new ArrayList<>())
                          .add((System.nanoTime() - before) / 1_000_000);
                    }
                  } catch (Exception e) {
                    throw new CompletionException(e);
                  }
                }));
      }
      for (var result : results) result.get(4, TimeUnit.MINUTES);
    }
    System.out.printf(
        Locale.ROOT,
        "%s: %d requests, %d concurrent, %.2fs, no failures%n",
        label,
        count,
        concurrency,
        (System.nanoTime() - start) / 1e9);
  }

  static String reportPath() {
    return "/api/advanced/report?currency=USD&from="
        + LocalDate.now().minusDays(800)
        + "&to="
        + LocalDate.now().plusDays(1);
  }

  static void verify(Standalone app, int count) throws Exception {
    check(
        app.sql("finance", "select count(*) from ledger_transaction where source='CSV'")
            .equals(Integer.toString(count)),
        "Ledger count changed");
    check(
        app.sql("finance", "select balance::text from account where name='Synthetic stress cash'")
            .equals("10000.00000000"),
        "Reported balance changed");
    var response = request("GET", reportPath(), null, false);
    check(response.statusCode() == 200, "Report failed");
    var m = java.util.regex.Pattern.compile("\"spending\":\"?([0-9.]+)").matcher(response.body());
    check(
        m.find()
            && new BigDecimal(m.group(1))
                    .compareTo(new BigDecimal("12.34").multiply(BigDecimal.valueOf(count)))
                == 0,
        "Exact spending differs");
  }

  public static void main(String[] args) throws Exception {
    Path resources = Path.of(args[0]), data = Path.of(args[1]).toAbsolutePath();
    if (Files.exists(data))
      throw new IllegalArgumentException("Fresh disposable directory required");
    Files.createDirectories(data.resolve("secrets"));
    String password = "isolated-stress-" + UUID.randomUUID();
    Files.writeString(data.resolve("secrets/household_password"), password);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  var current = running.get();
                  if (current != null) current.close();
                }));
    Standalone app = new Standalone(resources, data);
    running.set(app);
    try {
      app.start();
      login(app, password);
      String account =
          "{\"name\":\"Synthetic stress cash\",\"institution\":\"Synthetic stress"
              + " institution\",\"type\":\"CHECKING\",\"currency\":\"USD\",\"balance\":\"10000.00\",\"included\":true}";
      check(
          request("POST", "/api/accounts", account, false).statusCode() == 403,
          "CSRF mutation accepted");
      var create = request("POST", "/api/accounts", account, true);
      check(create.statusCode() == 201, "Account creation failed");
      String id = RuntimeTest.field(create.body(), "id");
      var anonymous = HttpClient.newHttpClient();
      check(
          anonymous
                  .send(
                      HttpRequest.newBuilder(URI.create(base + "/api/export")).GET().build(),
                      HttpResponse.BodyHandlers.discarding())
                  .statusCode()
              == 401,
          "Anonymous export allowed");
      check(
          anonymous
                  .send(
                      HttpRequest.newBuilder(
                              URI.create(
                                  "http://127.0.0.1:"
                                      + app.control.getAddress().getPort()
                                      + "/backup"))
                          .POST(HttpRequest.BodyPublishers.noBody())
                          .build(),
                      HttpResponse.BodyHandlers.discarding())
                  .statusCode()
              == 403,
          "Anonymous native maintenance allowed");
      int previous = 0;
      for (int count : new int[] {1000, 10000, 50000}) {
        app.sql(
            "finance",
            "insert into"
                + " ledger_transaction(id,account_id,source,external_id,booked_on,description,merchant,amount,currency,status,kind,category_id,original_kind)"
                + " select gen_random_uuid(),'"
                + id
                + "','CSV','stress-'||n,current_date-(n%730),'Synthetic expense '||n,'Synthetic"
                + " merchant '||(n%100),-12.34,'USD','POSTED','EXPENSE','groceries','EXPENSE' from"
                + " generate_series("
                + (previous + 1)
                + ","
                + count
                + ") n");
        verify(app, count);
        load(
            List.of(
                "/api/dashboard",
                "/api/accounts",
                "/api/transactions?offset=100",
                reportPath(),
                "/api/advanced/forecast?currency=USD&days=365",
                "/api/advanced/anomalies?currency=USD",
                "/api/workspace",
                "/api/advanced/report.csv?currency=USD&from="
                    + LocalDate.now().minusDays(800)
                    + "&to="
                    + LocalDate.now().plusDays(1)),
            320,
            8,
            count + " rows");
        previous = count;
      }
      load(
          List.of(
              "/api/accounts",
              "/api/transactions?offset=1000",
              "/api/advanced/forecast?currency=USD&days=365",
              "/api/workspace"),
          640,
          32,
          "32-client burst");
      String transaction =
          "{\"accountId\":\""
              + id
              + "\",\"externalId\":\"concurrent-stable-id\",\"date\":\""
              + LocalDate.now()
              + "\",\"description\":\"Synthetic repeat"
              + " import\",\"amount\":\"0.01\",\"kind\":\"INCOME\",\"category\":\"uncategorized\"}";
      long writeStart = System.nanoTime();
      try (var pool = Executors.newFixedThreadPool(16)) {
        var writes = new ArrayList<Future<?>>();
        for (int i = 0; i < 32; i++)
          writes.add(
              pool.submit(
                  () -> {
                    try {
                      check(
                          request("POST", "/api/transactions", transaction, true).statusCode()
                              == 201,
                          "Concurrent import failed");
                    } catch (Exception e) {
                      throw new CompletionException(e);
                    }
                  }));
        for (var write : writes) write.get(90, TimeUnit.SECONDS);
      }
      check(
          app.sql(
                  "finance",
                  "select count(*) from ledger_transaction where"
                      + " external_id='concurrent-stable-id'")
              .equals("1"),
          "Concurrent import duplicated record");
      System.out.printf(
          Locale.ROOT,
          "32 stable-ID writes at 16 concurrent clients completed in %.2fs; retained one record.%n",
          (System.nanoTime() - writeStart) / 1e9);
      var export = request("GET", "/api/export", null, false);
      check(
          export.statusCode() == 200 && export.body().contains("stress-50000"),
          "Full export failed");
      System.out.println(
          "Full export bytes: "
              + export.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
      Path backup = app.backup();
      app.sql(
          "finance",
          "delete from ledger_transaction where source='CSV' and external_id='stress-50000'");
      app.restore(backup, data.resolve("secrets/backup_key"), null);
      login(app, password);
      verify(app, 50000);
      System.out.println("50,000-record encrypted backup/restore preserved exact totals.");
      app.backend.destroyForcibly().waitFor();
      app.startBackend();
      login(app, password);
      verify(app, 50000);
      System.out.println("Abrupt backend termination/restart preserved records.");
      app.stopBackend();
      app.run(
          List.of(
              app.executable("pg_ctl").toString(),
              "-D",
              data.resolve("database").toString(),
              "-m",
              "immediate",
              "-w",
              "stop"),
          null,
          60);
      app.close();
      for (int i = 0; i < 8; i++) {
        app = new Standalone(resources, data);
        running.set(app);
        app.start();
        login(app, password);
        verify(app, 50000);
        int[] ports = {app.dbPort, app.webPort, app.control.getAddress().getPort()};
        app.close();
        for (int port : ports)
          try (var ignored = new java.net.Socket("127.0.0.1", port)) {
            throw new AssertionError("Listener survived shutdown");
          } catch (java.net.ConnectException expected) {
          }
      }
      System.out.println(
          "Database crash recovery and eight complete restart/shutdown cycles passed.");
      for (var entry : timings.entrySet()) {
        var values = new ArrayList<>(entry.getValue());
        Collections.sort(values);
        int n = values.size();
        System.out.printf(
            Locale.ROOT,
            "%s: n=%d p50=%dms p95=%dms max=%dms%n",
            entry.getKey(),
            n,
            values.get(n / 2),
            values.get(Math.min(n - 1, (int) Math.ceil(n * .95) - 1)),
            values.getLast());
      }
      System.out.println(
          "STRESS PASS: synthetic data only; records and exact financial totals retained.");
    } finally {
      running.get().close();
    }
  }
}
