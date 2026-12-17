package local.household.finance;

import static local.household.finance.MappedImportService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.apache.commons.csv.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class MappedImportServiceTest {
  private final LocalDate today = LocalDate.parse("2026-11-16");

  private byte[] bytes(String csv) {
    return csv.getBytes(StandardCharsets.UTF_8);
  }

  private TransactionMapping mapping(boolean invert) {
    return new TransactionMapping(
        "ID",
        "When",
        "Text",
        "Value",
        "CCY",
        null,
        "Type",
        "Cat",
        "EXPENSE",
        DateFormat.DE,
        ";",
        invert);
  }

  @Test
  void datesAreStrictAndDoNotRollInvalidDaysIntoAnotherMonth() {
    assertEquals(LocalDate.parse("2024-02-29"), parseDate("02/29/2024", DateFormat.US, today));
    assertEquals(LocalDate.parse("2024-02-29"), parseDate("29.02.2024", DateFormat.DE, today));
    assertThrows(DateTimeException.class, () -> parseDate("2025-02-29", DateFormat.ISO, today));
    assertThrows(DateTimeException.class, () -> parseDate("31.04.2025", DateFormat.DE, today));
    assertThrows(DateTimeException.class, () -> parseDate("02/29/2025", DateFormat.US, today));
    assertThrows(DateTimeException.class, () -> parseDate("1/02/2025", DateFormat.US, today));
    assertThrows(
        IllegalArgumentException.class, () -> parseDate("2026-11-17", DateFormat.ISO, today));
  }

  @Test
  void mappedBalancesKeepExactAmountsAndAccountCurrencyFallback() throws Exception {
    var mapping = new BalanceMapping("Tag", "Stand", "Waehrung", DateFormat.DE, ";");
    var rows =
        parseBalances(
            bytes(
                "Tag;Stand;Waehrung\n"
                    + "01.02.2025;1234567890123456.12345678;EUR\n"
                    + "02.02.2025;-0.00000001;\n"),
            mapping,
            "EUR",
            "CHECKING",
            today);
    assertEquals(new BigDecimal("1234567890123456.12345678"), rows.getFirst().amount());
    assertEquals(new BigDecimal("-0.00000001"), rows.getLast().amount());
  }

  @Test
  void balancesRejectCurrencyDebtDuplicateDatesAndExcessPrecision() {
    for (String row :
        List.of(
            "2025-01-01,10,USD",
            "2025-01-01,-1,EUR",
            "2025-01-01,0.000000001,EUR",
            "2025-01-01,1,EUR\n2025-01-01,2,EUR")) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              parseBalances(
                  bytes("date,balance,currency\n" + row),
                  BalanceMapping.defaults(),
                  "EUR",
                  "CREDIT_CARD",
                  today));
    }
  }

  @Test
  void csvPrinterPreservesQuotesDelimiterAndMultilineDescriptionWithExactInversion()
      throws Exception {
    byte[] canonical =
        normalizeTransactions(
            bytes(
                "ID;When;Text;Value;CCY;Type;Cat\n"
                    + "ref-1;29.02.2024;\"REWE; \"\"shop\"\"\n"
                    + "line\";12.12345678;;;\n"),
            mapping(true),
            "EUR",
            today);
    try (CSVParser parser =
        CSVFormat.DEFAULT
            .builder()
            .setHeader()
            .setSkipHeaderRecord(true)
            .get()
            .parse(new java.io.StringReader(new String(canonical, StandardCharsets.UTF_8)))) {
      CSVRecord row = parser.getRecords().getFirst();
      assertEquals("ref-1", row.get("external_id"));
      assertEquals("2024-02-29", row.get("date"));
      assertEquals("REWE; \"shop\"\nline", row.get("description"));
      assertEquals("-12.12345678", row.get("amount"));
      assertEquals("EUR", row.get("currency"));
      assertEquals("EXPENSE", row.get("kind"));
      assertEquals("", row.get("category"));
    }
  }

  @Test
  void stableIdsAreRequiredAndDuplicateIdsAreRejected() {
    for (String csv :
        List.of(
            "date,description,amount\n2025-01-01,Test,-1\n",
            "external_id,date,description,amount\n,2025-01-01,Test,-1\n",
            "external_id,date,description,amount\na,2025-01-01,Test,-1\na,2025-01-02,Test,-2\n")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> normalizeTransactions(bytes(csv), TransactionMapping.defaults(), "EUR", today));
    }
  }

  @Test
  void optionalColumnsDefaultAndPresentCurrencyMustMatch() throws Exception {
    byte[] canonical =
        normalizeTransactions(
            bytes("external_id,date,description,amount\nx,2025-01-01,ALDI,-1\n"),
            TransactionMapping.defaults(),
            "EUR",
            today);
    assertTrue(
        new String(canonical, StandardCharsets.UTF_8)
            .contains("x,2025-01-01,ALDI,-1,EUR,EXPENSE,"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            normalizeTransactions(
                bytes("external_id,date,description,amount,currency\nx,2025-01-01,Test,-1,USD\n"),
                TransactionMapping.defaults(),
                "EUR",
                today));
  }

  @Test
  void rejectsAmbiguousHeadersMalformedRowsBadUtf8AndLimits() {
    for (String csv :
        List.of(
            "date,balance,balance\n2025-01-01,1,2\n",
            "date,balance\n2025-01-01,1,extra\n",
            "date,balance\n")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> parseBalances(bytes(csv), BalanceMapping.defaults(), "EUR", "CHECKING", today));
    }
    assertThrows(
        java.io.IOException.class,
        () ->
            parseBalances(
                new byte[] {(byte) 0xc3, 0x28},
                BalanceMapping.defaults(),
                "EUR",
                "CHECKING",
                today));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            parseBalances(
                new byte[MAX_BYTES + 1], BalanceMapping.defaults(), "EUR", "CHECKING", today));
    StringBuilder csv = new StringBuilder("external_id,date,description,amount\n");
    for (int i = 0; i <= MAX_ROWS; i++) csv.append(i).append(",2025-01-01,Test,-1\n");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            normalizeTransactions(
                bytes(csv.toString()), TransactionMapping.defaults(), "EUR", today));
  }

  @Test
  void rejectsInvalidMappingOptionsAndSeparatesHashDomains() throws Exception {
    assertThrows(
        IllegalArgumentException.class, () -> new BalanceMapping(null, null, null, null, "|"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TransactionMapping(
                "", null, null, null, null, null, null, null, null, null, null, false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new TransactionMapping(
                null, null, null, null, null, null, null, null, "REFUND", null, null, false));
    assertEquals(hash("BALANCE_CSV_V1", bytes("same")), hash("BALANCE_CSV_V1", bytes("same")));
    assertNotEquals(hash("BALANCE_CSV_V1", bytes("same")), hash("LEDGER_CSV_V1", bytes("same")));
  }

  @Test
  void repeatedBalanceFileDoesNotCreateObservationsOrUpdateAccount() throws Exception {
    JdbcTemplate db = mock(JdbcTemplate.class);
    ImportService imports = mock(ImportService.class);
    UUID account = UUID.randomUUID(), batch = UUID.randomUUID();
    byte[] csv = bytes("date,balance\n2025-01-01,12\n");
    when(db.queryForList("select currency,type from account where id=? for update", account))
        .thenReturn(List.of(Map.of("currency", "EUR", "type", "CHECKING")));
    when(db.queryForList(
            "select id from import_batch where account_id=? and file_hash=?",
            account,
            hash("BALANCE_CSV_V1", csv)))
        .thenReturn(List.of(Map.of("id", batch)));
    var result =
        new MappedImportService(db, imports, "Europe/Berlin").importBalances(account, csv, null);
    assertTrue(result.alreadyImported());
    assertEquals(batch, result.batch());
    assertEquals(0, result.inserted());
    verify(db, never()).update(anyString(), any(Object[].class));
    verifyNoInteractions(imports);
  }

  @Test
  void balanceImportUsesNoonInHouseholdZoneAndOnlyLatestObservationForAccount() throws Exception {
    JdbcTemplate db = mock(JdbcTemplate.class);
    UUID account = UUID.randomUUID();
    when(db.queryForList("select currency,type from account where id=? for update", account))
        .thenReturn(List.of(Map.of("currency", "EUR", "type", "CHECKING")));
    var result =
        new MappedImportService(db, mock(ImportService.class), "Europe/Berlin")
            .importBalances(account, bytes("date,balance\n2025-07-01,20\n2025-01-01,10\n"), null);
    assertEquals(2, result.inserted());
    var noon = java.sql.Timestamp.from(Instant.parse("2025-07-01T10:00:00Z"));
    verify(db)
        .update(
            "update account set balance=?,credit_balance=0,balance_as_of=?,balance_source='CSV',version=version+1"
                + " where id=? and balance_as_of<?",
            new BigDecimal("20"),
            noon,
            account,
            noon);
  }

  @Test
  void normalizedLedgerDelegatesToExistingImporterWithDomainSpecificBatchHash() throws Exception {
    JdbcTemplate db = mock(JdbcTemplate.class);
    ImportService imports = mock(ImportService.class);
    UUID account = UUID.randomUUID(), batch = UUID.randomUUID();
    when(db.queryForList("select currency,type from account where id=? for update", account))
        .thenReturn(List.of(Map.of("currency", "EUR", "type", "CHECKING")));
    when(imports.importCsv(eq(account), any(byte[].class)))
        .thenReturn(new ImportService.Result(batch, 1, false));
    new MappedImportService(db, imports, "Europe/Berlin")
        .importTransactions(
            account, bytes("external_id,date,description,amount\nx,2025-01-01,REWE,-12\n"), null);
    ArgumentCaptor<byte[]> csv = ArgumentCaptor.forClass(byte[].class);
    verify(imports).importCsv(eq(account), csv.capture());
    verify(db)
        .update(
            "update import_batch set file_hash=? where id=?",
            hash("LEDGER_CSV_V1", csv.getValue()),
            batch);
  }

  @Test
  void decimalFormatsParseValidatedGroupingExactly() {
    for (String value : List.of("1234.56", "1,234.56", "+1,234.56", " 1,234.56 "))
      assertEquals(new BigDecimal("1234.56"), parseAmount(value, DecimalFormat.DOT));
    for (String value : List.of("1234,56", "1.234,56", "+1.234,56", " 1.234,56 "))
      assertEquals(new BigDecimal("1234.56"), parseAmount(value, DecimalFormat.COMMA));
    assertEquals(
        new BigDecimal("-1234567890123456.12345678"),
        parseAmount("-1,234,567,890,123,456.12345678", DecimalFormat.DOT));
    assertEquals(
        new BigDecimal("-1234567890123456.12345678"),
        parseAmount("-1.234.567.890.123.456,12345678", DecimalFormat.COMMA));
    assertEquals(new BigDecimal("0.00000001"), parseAmount("0,00000001", DecimalFormat.COMMA));
    // A selected convention resolves these without guessing another locale.
    assertEquals(new BigDecimal("1234"), parseAmount("1,234", DecimalFormat.DOT));
    assertEquals(new BigDecimal("1.234"), parseAmount("1,234", DecimalFormat.COMMA));
  }

  @Test
  void decimalFormatsRejectMalformedGroupsMixedConventionsAndMoneyOverflow() {
    for (String value :
        List.of(
            "12,34.56",
            "1,23,456.78",
            "1234,567.89",
            "01,234.56",
            "1,,234",
            "1,234,",
            "1.234,56",
            "1 234.56",
            "1e3",
            "1.2.3",
            ".50",
            "1.",
            "1,234.123456789",
            "12,345,678,901,234,567.00")) {
      assertThrows(
          IllegalArgumentException.class, () -> parseAmount(value, DecimalFormat.DOT), value);
    }
    for (String value :
        List.of(
            "12.34,56",
            "1.23.456,78",
            "1234.567,89",
            "01.234,56",
            "1..234",
            "1.234.",
            "1,234.56",
            "1 234,56",
            "1e3",
            "1,2,3",
            ",50",
            "1,",
            "1.234,123456789",
            "12.345.678.901.234.567,00")) {
      assertThrows(
          IllegalArgumentException.class, () -> parseAmount(value, DecimalFormat.COMMA), value);
    }
  }

  @Test
  void decimalFormatDefaultsKeepLegacyConstructorsAndJsonMappingsCompatible() {
    assertEquals(
        DecimalFormat.DOT, new BalanceMapping(null, null, null, null, null).decimalFormat());
    assertEquals(DecimalFormat.DOT, mapping(false).decimalFormat());
    var json = tools.jackson.databind.json.JsonMapper.builder().build();
    assertEquals(DecimalFormat.DOT, json.readValue("{}", BalanceMapping.class).decimalFormat());
    assertEquals(
        DecimalFormat.DOT,
        json.readValue("{\"invertAmounts\":false}", TransactionMapping.class).decimalFormat());
    assertEquals(
        DecimalFormat.COMMA,
        json.readValue("{\"decimalFormat\":\"COMMA\"}", BalanceMapping.class).decimalFormat());
    assertEquals(
        DecimalFormat.COMMA,
        json.readValue(
                "{\"decimalFormat\":\"COMMA\",\"invertAmounts\":false}", TransactionMapping.class)
            .decimalFormat());
    assertThrows(
        tools.jackson.core.JacksonException.class,
        () -> json.readValue("{\"decimalFormat\":\"AUTO\"}", BalanceMapping.class));
  }

  @Test
  void germanBalancesValidateDebtAfterParsingAndUsGroupingWorksWithQuotedCells() throws Exception {
    var german = new BalanceMapping(null, null, null, DateFormat.DE, ";", DecimalFormat.COMMA);
    var rows =
        parseBalances(
            bytes("date;balance;currency\n01.02.2025;1.234,56789012;EUR\n"),
            german,
            "EUR",
            "CREDIT_CARD",
            today);
    assertEquals(new BigDecimal("1234.56789012"), rows.getFirst().amount());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            parseBalances(
                bytes("date;balance\n01.02.2025;-1.234,56\n"),
                german,
                "EUR",
                "CREDIT_CARD",
                today));
    var us = new BalanceMapping(null, null, null, DateFormat.US, ",", DecimalFormat.DOT);
    var usRows =
        parseBalances(
            bytes("date,balance\n02/01/2025,\"1,234.56\"\n"), us, "USD", "CHECKING", today);
    assertEquals(new BigDecimal("1234.56"), usRows.getFirst().amount());
  }

  @Test
  void germanLedgerNormalizesOnlyAmountAndInvertsItsExactValue() throws Exception {
    var german =
        new TransactionMapping(
            "ID",
            "When",
            "Text",
            "Value",
            "CCY",
            null,
            "Type",
            "Cat",
            "EXPENSE",
            DateFormat.DE,
            ";",
            true,
            DecimalFormat.COMMA);
    byte[] canonical =
        normalizeTransactions(
            bytes(
                "ID;When;Text;Value;CCY;Type;Cat\n"
                    + "ref-1;01.02.2025;Bank 1.234,56;1.234,56789012;EUR;;\n"),
            german,
            "EUR",
            today);
    try (CSVParser parsed =
        CSVFormat.DEFAULT
            .builder()
            .setHeader()
            .setSkipHeaderRecord(true)
            .get()
            .parse(new java.io.StringReader(new String(canonical, StandardCharsets.UTF_8)))) {
      CSVRecord row = parsed.getRecords().getFirst();
      assertEquals("-1234.56789012", row.get("amount"));
      assertEquals("Bank 1.234,56", row.get("description"));
    }
  }

  @Test
  void originalBankAmountAndRowRemainInBatchScopedRawRevision() throws Exception {
    JdbcTemplate db = mock(JdbcTemplate.class);
    ImportService imports = mock(ImportService.class);
    UUID account = UUID.randomUUID(), batch = UUID.randomUUID();
    when(db.queryForList("select currency,type from account where id=? for update", account))
        .thenReturn(List.of(Map.of("currency", "EUR", "type", "CHECKING")));
    when(imports.importCsv(eq(account), any(byte[].class)))
        .thenReturn(new ImportService.Result(batch, 1, false));
    var german =
        new TransactionMapping(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            ";",
            true,
            DecimalFormat.COMMA);
    new MappedImportService(db, imports, "Europe/Berlin")
        .importTransactions(
            account,
            bytes("external_id;date;description;amount\nx;2025-01-01;Bank; 1.234,56000000 \n"),
            german);
    verify(db)
        .update(
            eq(
                "update raw_transaction_revision set payload=payload ||"
                    + " jsonb_build_object('originalAmount',?::text,'decimalFormat',?::text,'originalRow',?::text)"
                    + " where account_id=? and source='CSV' and external_id=? and"
                    + " payload->>'batch'=?"),
            eq(" 1.234,56000000 "),
            eq("COMMA"),
            contains("1.234,56000000"),
            eq(account),
            eq("x"),
            eq(batch.toString()));
  }
}
