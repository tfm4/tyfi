package local.household.finance;

import java.io.*;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Multipart mapping is a JSON string field; files must be UTF-8 CSV, up to 5 MiB. */
@RestController
@RequestMapping("/api/ledger/accounts/{id}")
public class MappedImportController {
  private final MappedImportService service;
  private final ObjectMapper json;

  public MappedImportController(MappedImportService service, ObjectMapper json) {
    this.service = service;
    this.json = json;
  }

  private <T> T mapping(String value, Class<T> type) {
    if (value == null || value.isBlank()) return null;
    if (value.length() > 8192) throw new IllegalArgumentException("Mapping exceeds limit");
    try {
      T result = json.readValue(value, type);
      if (result == null) throw new IllegalArgumentException("Mapping must be a JSON object");
      return result;
    } catch (JacksonException e) {
      throw new IllegalArgumentException("Invalid import mapping", e);
    }
  }

  private byte[] bytes(MultipartFile file) throws IOException {
    if (file.isEmpty() || file.getSize() > MappedImportService.MAX_BYTES)
      throw new IllegalArgumentException("CSV must contain at most 5 MiB");
    try (InputStream input = file.getInputStream()) {
      byte[] bytes = input.readNBytes(MappedImportService.MAX_BYTES + 1);
      if (bytes.length > MappedImportService.MAX_BYTES)
        throw new IllegalArgumentException("CSV exceeds limit");
      return bytes;
    }
  }

  /** Dates are observations at 12:00 in finance.zone; future local dates are rejected. */
  @PostMapping(value = "/balances/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ImportService.Result balances(
      @PathVariable UUID id,
      @RequestParam("file") MultipartFile file,
      @RequestParam(value = "mapping", required = false) String mapping)
      throws Exception {
    try {
      return service.importBalances(
          id, bytes(file), mapping(mapping, MappedImportService.BalanceMapping.class));
    } catch (IOException | UncheckedIOException e) {
      throw new IllegalArgumentException("Invalid UTF-8 CSV", e);
    }
  }

  @PostMapping(value = "/transactions/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ImportService.Result transactions(
      @PathVariable UUID id,
      @RequestParam("file") MultipartFile file,
      @RequestParam(value = "mapping", required = false) String mapping)
      throws Exception {
    try {
      return service.importTransactions(
          id, bytes(file), mapping(mapping, MappedImportService.TransactionMapping.class));
    } catch (IOException | UncheckedIOException e) {
      throw new IllegalArgumentException("Invalid UTF-8 CSV", e);
    }
  }
}
