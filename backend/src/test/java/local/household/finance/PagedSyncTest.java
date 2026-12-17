package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PagedSyncTest {
  FinancialProvider.Delta delta(String next) {
    return new FinancialProvider.Delta(List.of(), List.of(), List.of(), next);
  }

  @Test
  void paginationMutationRestartsAtOriginalCursor() {
    var cursors = new ArrayList<String>();
    var calls = new AtomicInteger();
    var result =
        PagedSync.collect(
            "committed",
            cursor -> {
              cursors.add(cursor);
              int n = calls.incrementAndGet();
              if (n == 2) throw new PagedSync.PaginationMutation();
              return new PagedSync.Page(delta(n == 1 ? "partial" : "finished"), n == 1);
            });
    assertEquals(List.of("committed", "partial", "committed"), cursors);
    assertEquals("finished", result.cursor());
  }

  @Test
  void failedPageProducesNoPartialResult() {
    assertThrows(
        FinancialProvider.ProviderFailure.class,
        () ->
            PagedSync.collect(
                "old",
                cursor -> {
                  if (cursor.equals("old")) return new PagedSync.Page(delta("new"), true);
                  throw new FinancialProvider.ProviderFailure(false, 60);
                }));
  }

  @Test
  void stuckCursorFailsInsteadOfLooping() {
    assertThrows(
        IllegalStateException.class,
        () -> PagedSync.collect("old", cursor -> new PagedSync.Page(delta("old"), true)));
  }
}
