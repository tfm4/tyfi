package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;

class MappedImportControllerTest {
  private final MappedImportService service = mock(MappedImportService.class);
  private final MappedImportController controller =
      new MappedImportController(service, JsonMapper.builder().build());
  private final UUID account = UUID.randomUUID();

  private MockMultipartFile file() {
    return new MockMultipartFile(
        "file",
        "bank.csv",
        "text/csv",
        "date,balance\n2025-01-01,1\n".getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void decodesMappingFromJsonFormField() throws Exception {
    var expected = new ImportService.Result(UUID.randomUUID(), 1, false);
    when(service.importBalances(eq(account), any(byte[].class), any())).thenReturn(expected);
    assertEquals(
        expected,
        controller.balances(
            account,
            file(),
            "{\"dateColumn\":\"Tag\",\"balanceColumn\":\"Stand\",\"dateFormat\":\"DE\",\"delimiter\":\";\"}"));
    var mapping = ArgumentCaptor.forClass(MappedImportService.BalanceMapping.class);
    verify(service).importBalances(eq(account), any(byte[].class), mapping.capture());
    assertEquals("Tag", mapping.getValue().dateColumn());
    assertEquals(MappedImportService.DateFormat.DE, mapping.getValue().dateFormat());
    assertEquals(";", mapping.getValue().delimiter());
  }

  @Test
  void optionalMappingUsesServiceDefaults() throws Exception {
    controller.transactions(account, file(), null);
    verify(service).importTransactions(eq(account), any(byte[].class), isNull());
  }

  @Test
  void rejectsMalformedMappingInvalidDateFormatAndOversizedUploadsBeforeMutation() {
    for (String mapping :
        new String[] {"not-json", "null", "{\"dateFormat\":\"AUTO\"}", "{\"delimiter\":\"|\"}"}) {
      assertThrows(
          IllegalArgumentException.class, () -> controller.balances(account, file(), mapping));
    }
    var large =
        new MockMultipartFile(
            "file", "bank.csv", "text/csv", new byte[MappedImportService.MAX_BYTES + 1]);
    assertThrows(IllegalArgumentException.class, () -> controller.balances(account, large, null));
    verifyNoInteractions(service);
  }
}
