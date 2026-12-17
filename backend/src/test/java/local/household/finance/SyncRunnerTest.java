package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class SyncRunnerTest {
  @Test
  void unavailableLeaseNeverContactsProvider() {
    JdbcTemplate db = mock(JdbcTemplate.class);
    TokenVault vault = mock(TokenVault.class);
    SyncApplier applier = mock(SyncApplier.class);
    FinancialProvider provider = mock(FinancialProvider.class);
    when(provider.id()).thenReturn("test");
    var runner = new SyncRunner(db, vault, applier, List.of(provider));
    assertFalse(runner.run(UUID.randomUUID(), true));
    verifyNoInteractions(vault, applier);
    verify(provider, never()).fetch(any(), any(), any());
  }

  @Test
  void mockIsDeterministicAndUsesStableSourceIdentities() {
    var mock = new MockProvider();
    UUID id = UUID.randomUUID();
    var a = mock.fetch(id, "synthetic-only", null);
    var b = mock.fetch(id, "synthetic-only", a.cursor());
    assertEquals(a, b);
    assertTrue(a.entries().stream().allMatch(e -> e.rawJson().contains("synthetic")));
    assertThrows(FinancialProvider.ProviderFailure.class, () -> mock.fetch(id, "bad", null));
  }
}
