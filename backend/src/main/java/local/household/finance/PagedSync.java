package local.household.finance;

import java.util.*;

/** Collect a provider delta before handing anything to the transactional applier. */
public final class PagedSync {
  private PagedSync() {}

  public record Page(FinancialProvider.Delta delta, boolean hasMore) {}

  @FunctionalInterface
  public interface Fetcher {
    Page fetch(String cursor);
  }

  public static final class PaginationMutation extends RuntimeException {}

  public static FinancialProvider.Delta collect(String originalCursor, Fetcher fetcher) {
    for (int attempt = 0; attempt < 3; attempt++) {
      Map<String, FinancialProvider.RemoteAccount> accounts = new LinkedHashMap<>();
      List<FinancialProvider.Entry> entries = new ArrayList<>();
      List<FinancialProvider.Removal> removed = new ArrayList<>();
      List<FinancialProvider.BalanceObservation> balances = new ArrayList<>();
      String cursor = originalCursor;
      try {
        for (int pageNumber = 0; pageNumber < 1000; pageNumber++) {
          Page page = fetcher.fetch(cursor);
          var delta = page.delta();
          delta
              .accounts()
              .forEach(
                  a ->
                      accounts.merge(
                          a.id(), a, (old, next) -> next.asOf().isBefore(old.asOf()) ? old : next));
          entries.addAll(delta.entries());
          removed.addAll(delta.removed());
          balances.addAll(delta.observations());
          if (entries.size() + removed.size() + balances.size() > 100000)
            throw new IllegalStateException("Provider update exceeds safe batch limit");
          if (!page.hasMore())
            return new FinancialProvider.Delta(
                List.copyOf(accounts.values()),
                List.copyOf(entries),
                List.copyOf(removed),
                delta.cursor(),
                List.copyOf(balances));
          if (delta.cursor() == null || Objects.equals(cursor, delta.cursor()))
            throw new IllegalStateException("Provider pagination cursor did not advance");
          cursor = delta.cursor();
        }
        throw new IllegalStateException("Provider exceeded pagination limit");
      } catch (PaginationMutation mutation) {
        // Restart the WHOLE update from its original committed cursor, never its partial cursor.
        if (attempt == 2) throw mutation;
      }
    }
    throw new IllegalStateException("Pagination could not complete");
  }
}
