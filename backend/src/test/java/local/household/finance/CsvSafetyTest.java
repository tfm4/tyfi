package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class CsvSafetyTest {
  @Test
  void neutralizesFormulaPrefixesInText() {
    assertEquals("'=1+1", ApiController.safeCsv("=1+1"));
    assertEquals("'  @SUM(A1)", ApiController.safeCsv("  @SUM(A1)"));
    assertEquals("Ordinary merchant", ApiController.safeCsv("Ordinary merchant"));
  }
}
