package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class MoneyTest {
  @Test
  void liabilitiesSubtractAndOverdrawnCashReducesNetWorth() {
    assertEquals(
        new BigDecimal("-125.50"), Money.contribution("CREDIT_CARD", new BigDecimal("125.50")));
    assertEquals(new BigDecimal("-5.00"), Money.contribution("CHECKING", new BigDecimal("-5.00")));
    assertThrows(
        IllegalArgumentException.class, () -> Money.contribution("MORTGAGE", new BigDecimal("-1")));
  }

  @Test
  void decimalLimitsAndPrecision() {
    assertEquals("0.3", Money.text(Money.parse("0.1").add(Money.parse("0.2"))));
    assertThrows(IllegalArgumentException.class, () -> Money.parse("0.000000001"));
    assertThrows(IllegalArgumentException.class, () -> Money.parse("10000000000000000"));
    assertEquals("9999999999999999.99999999", Money.text(Money.parse("9999999999999999.99999999")));
  }
}
