package net.ledok.economy_ld.auction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.ToIntFunction;

/** Keeps the market packet under the size Minecraft accepts; a bigger one disconnects everyone who gets it. */
public final class MarketSize {
    /** Minecraft allows about 2 MB per packet after compression; this much fits even when nothing compresses. */
    public static final long MAX_BYTES = 1_900_000;
    /** An auction's names, prices and ids in the packet, generously. */
    public static final int ROW_BYTES = 300;

    private MarketSize() {
    }

    /** All of them when they fit into {@code maxBytes}, else without the biggest ones; the order stays. */
    public static <T> List<T> fitting(List<T> all, ToIntFunction<T> bytes, long maxBytes) {
        long total = 0;
        for (T entry : all) {
            total += bytes.applyAsInt(entry);
        }
        if (total <= maxBytes) {
            return all;
        }
        List<Integer> biggestFirst = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            biggestFirst.add(i);
        }
        biggestFirst.sort(Comparator.comparingInt((Integer i) -> bytes.applyAsInt(all.get(i))).reversed());
        java.util.Set<Integer> left = new java.util.HashSet<>();
        for (int i : biggestFirst) {
            if (total <= maxBytes) {
                break;
            }
            left.add(i);
            total -= bytes.applyAsInt(all.get(i));
        }
        List<T> kept = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            if (!left.contains(i)) {
                kept.add(all.get(i));
            }
        }
        return kept;
    }
}
