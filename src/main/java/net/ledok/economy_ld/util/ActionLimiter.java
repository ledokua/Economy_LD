package net.ledok.economy_ld.util;

import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A per-player rate limit for economy packets (audit M2). Every shop, auction or purse action queues work on the one
 * database thread, so a client sending them in a loop would delay everyone's economy. A player may run one action of
 * each kind per {@link #MIN_GAP_MS}; faster ones are dropped. A person clicking never gets near it.
 */
public final class ActionLimiter {
    public enum Kind { SHOP, AUCTION, PURSE }

    /** Shortest gap between two actions of one kind by one player: 100 ms, at most 10 per second. */
    public static final long MIN_GAP_MS = 100;

    private static final Map<UUID, long[]> LAST = new ConcurrentHashMap<>();

    private ActionLimiter() {
    }

    /** Whether this action may run now; records it when it may. */
    public static boolean allow(ServerPlayer player, Kind kind) {
        long now = System.currentTimeMillis();
        long[] last = LAST.computeIfAbsent(player.getUUID(), id -> new long[Kind.values().length]);
        if (now - last[kind.ordinal()] < MIN_GAP_MS) {
            return false;
        }
        last[kind.ordinal()] = now;
        return true;
    }

    /** Forgets a player who left. */
    public static void forget(UUID player) {
        LAST.remove(player);
    }
}
