package local.household.finance;

import java.io.*;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.*;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Bank CSV adapters. Balance accounting dates are observed at 12:00 in finance.zone. */
@Service
public class MappedImportService {
  public static final int MAX_BYTES = 5 * 1024 * 1024;
  static final int MAX_ROWS = 10000;
  private final JdbcTemplate db;
  private final ImportService imports;
  private final ZoneId zone;

  public MappedImportService(
      JdbcTemplate db, ImportService imports, @Value("${finance.zone:Europe/Berlin}") String zone) {
    this.db = db;
    this.imports = imports;
    this.zone = ZoneId.of(zone);
  }

  public enum DateFormat {
    ISO,
    US,
    DE
  }

  public enum DecimalFormat {
    DOT,
    COMMA
  }

  public record BalanceMapping(
      String dateColumn,
      String balanceColumn,
      String currencyColumn,
      DateFormat dateFormat,
      String delimiter,
      DecimalFormat decimalFormat) {
    public BalanceMapping(
        String dateColumn,
        String balanceColumn,
        String currencyColumn,
        DateFormat dateFormat,
        String delimiter) {
      this(dateColumn, balanceColumn, currencyColumn, dateFormat, delimiter, DecimalFormat.DOT);
    }

    public BalanceMapping {
      dateColumn = requiredColumn(dateColumn, "date");
      balanceColumn = requiredColumn(balanceColumn, "balance");
      currencyColumn = optionalColumn(currencyColumn, "currency");
      dateFormat = dateFormat == null ? DateFormat.ISO : dateFormat;
      delimiter = MappedImportService.delimiter(delimiter);
      decimalFormat = decimalFormat == null ? DecimalFormat.DOT : decimalFormat;
    }

    public static BalanceMapping defaults() {
      return new BalanceMapping(null, null, null, null, null);
    }
  }

  public record TransactionMapping(
      String idColumn,
      String dateColumn,
      String descriptionColumn,
      String amountColumn,
      String currencyColumn,
      String defaultCurrency,
      String kindColumn,
      String categoryColumn,
      String defaultKind,
      DateFormat dateFormat,
      String delimiter,
      boolean invertAmounts,
      DecimalFormat decimalFormat) {
    public TransactionMapping(
        String idColumn,
        String dateColumn,
        String descriptionColumn,
        String amountColumn,
        String currencyColumn,
        String defaultCurrency,
        String kindColumn,
        String categoryColumn,
        String defaultKind,
        DateFormat dateFormat,
        String delimiter,
        boolean invertAmounts) {
      this(
          idColumn,
          dateColumn,
          descriptionColumn,
          amountColumn,
          currencyColumn,
          defaultCurrency,
          kindColumn,
          categoryColumn,
          defaultKind,
          dateFormat,
          delimiter,
          invertAmounts,
          DecimalFormat.DOT);
    }

    public TransactionMapping {
      idColumn = requiredColumn(idColumn, "external_id");
      dateColumn = requiredColumn(dateColumn, "date");
      descriptionColumn = requiredColumn(descriptionColumn, "description");
      amountColumn = requiredColumn(amountColumn, "amount");
      currencyColumn = optionalColumn(currencyColumn, "currency");
      kindColumn = optionalColumn(kindColumn, "kind");
      categoryColumn = optionalColumn(categoryColumn, "category");
      defaultCurrency = defaultCurrency == null ? "" : defaultCurrency.strip();
      defaultKind = defaultKind == null ? "EXPENSE" : defaultKind.strip();
      if (!Set.of("EXPENSE", "INCOME").contains(defaultKind))
        throw new IllegalArgumentException("Default kind must be EXPENSE or INCOME");
      dateFormat = dateFormat == null ? DateFormat.ISO : dateFormat;
      delimiter = MappedImportService.delimiter(delimiter);
      decimalFormat = decimalFormat == null ? DecimalFormat.DOT : decimalFormat;
    }

    public static TransactionMapping defaults() {
      return new TransactionMapping(
          null, null, null, null, null, null, null, null, null, null, null, false);
    }
  }

  private static String requiredColumn(String value, String fallback) {
    String result = value == null ? fallback : value.strip();
    if (result.isEmpty() || result.length() > 200)
      throw new IllegalArgumentException("Required column missing");
    return result;
  }

  private static String optionalColumn(String value, String fallback) {
    if (value == null) return fallback;
    if (value.length() > 200) throw new IllegalArgumentException("Column name too long");
    return value.strip();
  }

  private static String delimiter(String value) {
    if (value == null) return ",";
    if (!value.equals(",") && !value.equals(";"))
      throw new IllegalArgumentException("Invalid delimiter");
    return value;
  }

  /**
   * Validate the selected convention before removing any grouping separators. No locale guessing.
   */
  static BigDecimal parseAmount(String text, DecimalFormat format) {
    String value = text.strip();
    DecimalFormat selected = format == null ? DecimalFormat.DOT : format;
    String pattern =
        selected == DecimalFormat.DOT
            ? "[+-]?(?:[0-9]+|[1-9][0-9]{0,2}(?:,[0-9]{3})+)(?:\\.[0-9]+)?"
            : "[+-]?(?:[0-9]+|[1-9][0-9]{0,2}(?:\\.[0-9]{3})+)(?:,[0-9]+)?";
    if (!value.matches(pattern))
      throw new IllegalArgumentException("Invalid decimal format or grouping");
    String normalized =
        selected == DecimalFormat.DOT
            ? value.replace(",", "")
            : value.replace(".", "").replace(',', '.');
    return Money.parse(normalized);
  }

  static LocalDate parseDate(String text, DateFormat format, LocalDate today) {
    String pattern =
        switch (format) {
          case ISO -> "uuuu-MM-dd";
          case US -> "MM/dd/uuuu";
          case DE -> "dd.MM.uuuu";
        };
    LocalDate date =
        LocalDate.parse(
            text.strip(),
            DateTimeFormatter.ofPattern(pattern, Locale.ROOT)
                .withResolverStyle(ResolverStyle.STRICT));
    if (date.isAfter(today)) throw new IllegalArgumentException("Future observation date");
    return date;
  }

  static String hash(String domain, byte[] bytes) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    digest.update((domain + "\0").getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(digest.digest(bytes));
  }

  private static CSVParser parser(byte[] bytes, String delimiter) throws IOException {
    if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES)
      throw new IllegalArgumentException("CSV must contain at most 5 MiB");
    String text =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString();
    if (text.startsWith("\uFEFF")) text = text.substring(1);
    return CSVFormat.DEFAULT
        .builder()
        .setDelimiter(delimiter.charAt(0))
        .setHeader()
        .setSkipHeaderRecord(true)
        .setIgnoreEmptyLines(true)
        .setAllowMissingColumnNames(false)
        .setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW)
        .get()
        .parse(new StringReader(text));
  }

  private static void headers(CSVParser parser, String... required) {
    if (!parser.getHeaderMap().keySet().containsAll(Arrays.asList(required)))
      throw new IllegalArgumentException("Mapped required columns are missing");
  }

  private static void row(CSVRecord row, int count) {
    if (!row.isConsistent() || count >= MAX_ROWS)
      throw new IllegalArgumentException("Inconsistent CSV or more than 10000 rows");
  }

  private static String optional(CSVRecord row, String column) {
    return column.isEmpty() || !row.isMapped(column) ? "" : row.get(column).strip();
  }

  private static String currency(CSVRecord row, String column, String fallback, String account) {
    String value = optional(row, column);
    if (value.isEmpty()) value = fallback.isEmpty() ? account : fallback;
    if (!account.equals(value)) throw new IllegalArgumentException("Currency must match account");
    return value;
  }

  public record BalanceRow(LocalDate date, BigDecimal amount) {}

  static List<BalanceRow> parseBalances(
      byte[] bytes,
      BalanceMapping mapping,
      String accountCurrency,
      String accountType,
      LocalDate today)
      throws IOException {
    List<BalanceRow> result = new ArrayList<>();
    Set<LocalDate> dates = new HashSet<>();
    try (CSVParser parser = parser(bytes, mapping.delimiter())) {
      headers(parser, mapping.dateColumn(), mapping.balanceColumn());
      for (CSVRecord row : parser) {
        row(row, result.size());
        LocalDate date = parseDate(row.get(mapping.dateColumn()), mapping.dateFormat(), today);
        if (!dates.add(date)) throw new IllegalArgumentException("Duplicate balance date");
        currency(row, mapping.currencyColumn(), "", accountCurrency);
        BigDecimal amount = parseAmount(row.get(mapping.balanceColumn()), mapping.decimalFormat());
        Money.contribution(accountType, amount);
        result.add(new BalanceRow(date, amount));
      }
    } catch (UncheckedIOException e) {
      throw new IllegalArgumentException("Malformed CSV", e);
    }
    if (result.isEmpty()) throw new IllegalArgumentException("No balance rows");
    return List.copyOf(result);
  }

  static byte[] normalizeTransactions(
      byte[] bytes, TransactionMapping mapping, String accountCurrency, LocalDate today)
      throws IOException {
    if (!mapping.defaultCurrency().isEmpty() && !mapping.defaultCurrency().equals(accountCurrency))
      throw new IllegalArgumentException("Default currency must match account");
    StringWriter out = new StringWriter();
    Set<String> ids = new HashSet<>();
    try (CSVParser parser = parser(bytes, mapping.delimiter());
        CSVPrinter printer =
            new CSVPrinter(
                out,
                CSVFormat.DEFAULT
                    .builder()
                    .setHeader(
                        "external_id",
                        "date",
                        "description",
                        "amount",
                        "currency",
                        "kind",
                        "category")
                    .get())) {
      headers(
          parser,
          mapping.idColumn(),
          mapping.dateColumn(),
          mapping.descriptionColumn(),
          mapping.amountColumn());
      for (CSVRecord row : parser) {
        row(row, ids.size());
        String id = row.get(mapping.idColumn()).strip();
        String description = row.get(mapping.descriptionColumn()).strip();
        if (id.isEmpty()
            || id.length() > 200
            || !ids.add(id)
            || description.isEmpty()
            || description.length() > 500)
          throw new IllegalArgumentException("Unique stable ID and description required");
        LocalDate date = parseDate(row.get(mapping.dateColumn()), mapping.dateFormat(), today);
        BigDecimal amount = parseAmount(row.get(mapping.amountColumn()), mapping.decimalFormat());
        if (mapping.invertAmounts()) amount = amount.negate();
        String kind = optional(row, mapping.kindColumn());
        if (kind.isEmpty()) kind = mapping.defaultKind();
        if (!Set.of("EXPENSE", "INCOME", "REFUND", "TRANSFER").contains(kind)
            || (kind.equals("REFUND") && amount.signum() <= 0))
          throw new IllegalArgumentException("Invalid kind or refund sign");
        printer.printRecord(
            id,
            date,
            description,
            Money.text(amount),
            currency(row, mapping.currencyColumn(), mapping.defaultCurrency(), accountCurrency),
            kind,
            optional(row, mapping.categoryColumn()));
      }
    } catch (UncheckedIOException e) {
      throw new IllegalArgumentException("Malformed CSV", e);
    }
    if (ids.isEmpty()) throw new IllegalArgumentException("No transaction rows");
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }

  private Map<String, Object> lockAccount(UUID id) {
    db.execute("select pg_advisory_xact_lock(418204)");
    var accounts = db.queryForList("select currency,type from account where id=? for update", id);
    if (accounts.isEmpty()) throw new IllegalArgumentException("Account not found");
    return accounts.getFirst();
  }

  private ImportService.Result existing(UUID id, String hash) {
    var rows =
        db.queryForList("select id from import_batch where account_id=? and file_hash=?", id, hash);
    return rows.isEmpty()
        ? null
        : new ImportService.Result((UUID) rows.getFirst().get("id"), 0, true);
  }

  @Transactional(rollbackFor = Exception.class)
  public ImportService.Result importBalances(UUID id, byte[] bytes, BalanceMapping mapping)
      throws Exception {
    var account = lockAccount(id);
    if (mapping == null) mapping = BalanceMapping.defaults();
    if (bytes == null || bytes.length > MAX_BYTES)
      throw new IllegalArgumentException("CSV exceeds limit");
    String hash = hash("BALANCE_CSV_V1", bytes);
    var prior = existing(id, hash);
    if (prior != null) return prior;
    List<BalanceRow> rows =
        parseBalances(
            bytes,
            mapping,
            (String) account.get("currency"),
            (String) account.get("type"),
            LocalDate.now(zone));
    UUID batch = UUID.randomUUID();
    db.update(
        "insert into import_batch(id,account_id,file_hash,row_count) values(?,?,?,?)",
        batch,
        id,
        hash,
        rows.size());
    for (BalanceRow row : rows) {
      Timestamp asOf = Timestamp.from(row.date().atTime(12, 0).atZone(zone).toInstant());
      // Same date/source can be re-exported identically; conflicting values must be reviewed.
      var old =
          db.queryForList(
              "select amount from balance_snapshot where account_id=? and as_of=? and source='CSV'",
              id,
              asOf);
      if (!old.isEmpty()
          && ((BigDecimal) old.getFirst().get("amount")).compareTo(row.amount()) != 0)
        throw new IllegalArgumentException("Conflicting CSV balance observation");
      db.update(
          "insert into balance_snapshot(id,account_id,amount,as_of,source) values(?,?,?,?,'CSV') on"
              + " conflict(account_id,as_of,source) do nothing",
          UUID.randomUUID(),
          id,
          row.amount(),
          asOf);
    }
    BalanceRow latest = rows.stream().max(Comparator.comparing(BalanceRow::date)).orElseThrow();
    Timestamp latestAt = Timestamp.from(latest.date().atTime(12, 0).atZone(zone).toInstant());
    db.update(
        "update account set balance=?,credit_balance=0,balance_as_of=?,balance_source='CSV',version=version+1 where"
            + " id=? and balance_as_of<?",
        latest.amount(),
        latestAt,
        id,
        latestAt);
    return new ImportService.Result(batch, rows.size(), false);
  }

  @Transactional(rollbackFor = Exception.class)
  public ImportService.Result importTransactions(UUID id, byte[] bytes, TransactionMapping mapping)
      throws Exception {
    var account = lockAccount(id);
    if (mapping == null) mapping = TransactionMapping.defaults();
    byte[] canonical =
        normalizeTransactions(
            bytes, mapping, (String) account.get("currency"), LocalDate.now(zone));
    String hash = hash("LEDGER_CSV_V1", canonical);
    var prior = existing(id, hash);
    if (prior != null) return prior;
    ImportService.Result result = imports.importCsv(id, canonical);
    // ImportService hashes canonical CSV itself; assign the domain-specific identity atomically.
    if (!result.alreadyImported()) {
      db.update("update import_batch set file_hash=? where id=?", hash, result.batch());
      // Keep the bank's untouched amount text and row alongside the canonical import revision.
      // Restrict by batch so older revisions of the same external ID remain unchanged.
      try (CSVParser original = parser(bytes, mapping.delimiter())) {
        for (CSVRecord row : original) {
          db.update(
              "update raw_transaction_revision set payload=payload ||"
                  + " jsonb_build_object('originalAmount',?::text,'decimalFormat',?::text,'originalRow',?::text)"
                  + " where account_id=? and source='CSV' and external_id=? and"
                  + " payload->>'batch'=?",
              row.get(mapping.amountColumn()),
              mapping.decimalFormat().name(),
              row.toString(),
              id,
              row.get(mapping.idColumn()).strip(),
              result.batch().toString());
        }
      }
    }
    return result;
  }
}
