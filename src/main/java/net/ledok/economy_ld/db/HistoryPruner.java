package net.ledok.economy_ld.db;

import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * Deletes old {@code transactions} and {@code shop_sales} rows in small batches (1.0.18). Each batch is its own task on
 * the database thread, queued after the one before it, so payments that arrive meanwhile run in between; the server
 * thread never waits for it.
 */
public final class HistoryPruner {
    /** Rows deleted per table in one task. */
    public static final int BATCH = 2000;

    private HistoryPruner() {
    }

    /**
     * Deletes every row written before {@code beforeSeconds} (epoch seconds).
     *
     * @param stop asked between batches; true ends the run early (the next run does the rest)
     * @return how many rows went from each table
     */
    public static CompletableFuture<EconomyDatabase.PrunedHistory> run(EconomyDatabase db, long beforeSeconds, BooleanSupplier stop) {
        return batch(db, beforeSeconds, stop, 0, 0);
    }

    private static CompletableFuture<EconomyDatabase.PrunedHistory> batch(EconomyDatabase db, long before, BooleanSupplier stop,
                                                                          int transactions, int sales) {
        return db.pruneHistory(before, BATCH).thenCompose(pruned -> {
            int t = transactions + pruned.transactions();
            int s = sales + pruned.shopSales();
            boolean more = pruned.transactions() >= BATCH || pruned.shopSales() >= BATCH;
            return more && !stop.getAsBoolean() ? batch(db, before, stop, t, s)
                    : CompletableFuture.completedFuture(new EconomyDatabase.PrunedHistory(t, s));
        });
    }
}
