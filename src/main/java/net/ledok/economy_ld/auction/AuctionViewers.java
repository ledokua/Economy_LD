package net.ledok.economy_ld.auction;

import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.util.PermissionHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who has the auction house open, and from where (audit M3, M4). A player is added when the server opens the screen
 * for them — from an Auction Block or {@code /ah}, which already apply {@code auction.accessMode} — and removed when
 * their client reports the screen closed, or when they leave.
 * <ul>
 *   <li>Market updates go only to these players, instead of to everyone online.</li>
 *   <li>Auction actions are accepted only from them. In {@code block} mode a player without
 *   {@code economy_ld.auction.remote} who opened it from a block must stay near that block.</li>
 * </ul>
 * A client older than 1.0.11 never reports closing: it stays listed until it leaves, which is the old behavior.
 */
public final class AuctionViewers {
    /** How far (blocks) a block-mode player may move from the Auction Block they opened it from: 8, like vanilla menus. */
    private static final double MAX_DISTANCE_SQ = 8 * 8;

    /** Where a player opened the auction house: a block, or {@code null} for {@code /ah}. */
    private record Opened(@Nullable ResourceKey<Level> dimension, @Nullable BlockPos block) {
    }

    private static final Map<UUID, Opened> OPEN = new ConcurrentHashMap<>();

    private AuctionViewers() {
    }

    /** The server opened the auction house for this player, from an Auction Block at {@code block} or remotely (null). */
    public static void opened(ServerPlayer player, @Nullable BlockPos block) {
        OPEN.put(player.getUUID(), new Opened(block == null ? null : player.level().dimension(),
                block == null ? null : block.immutable()));
    }

    /** The player closed the screen or left. */
    public static void closed(UUID player) {
        OPEN.remove(player);
    }

    public static Set<UUID> viewers() {
        return OPEN.keySet();
    }

    /** Whether this player may act in the auction house now. */
    public static boolean canAct(ServerPlayer player) {
        Opened opened = OPEN.get(player.getUUID());
        if (opened == null) {
            return false;
        }
        if (!"block".equals(EconomyManager.getInstance().getAuctionConfig_accessMode())
                || PermissionHelper.check(player, "economy_ld.auction.remote", 2)) {
            return true;
        }
        // Block mode, no remote access: only while still at the block the screen was opened from.
        return opened.block() != null
                && player.level().dimension().equals(opened.dimension())
                && player.distanceToSqr(opened.block().getX() + 0.5, opened.block().getY() + 0.5,
                opened.block().getZ() + 0.5) <= MAX_DISTANCE_SQ;
    }
}
