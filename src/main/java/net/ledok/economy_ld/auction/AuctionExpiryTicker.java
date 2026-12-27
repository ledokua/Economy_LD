package net.ledok.economy_ld.auction;

import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.network.AuctionNetworking;
import net.ledok.economy_ld.network.EcoNotices;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

public class AuctionExpiryTicker {
    private int auctionTickCounter = 0;
    private int cleanupTickCounter = 0;
    /** Once a day (24 h of ticks); the pass at server start is EconomyManager's. */
    private static final int HISTORY_PRUNE_TICKS = 24 * 60 * 60 * 20;
    private int historyTickCounter = 0;
    /** The pass runs every second, so a failing database logs its stack trace once, not every second. */
    private volatile boolean expiryFailing;

    public void onServerTick(MinecraftServer server) {
        if (!EconomyManager.getInstance().isRunning()) {
            return;
        }
        if (++auctionTickCounter >= 20) {
            auctionTickCounter = 0;
            EconomyManager.getInstance().processExpiredAuctions(
                    EconomyManager.getInstance().getAuctionConfig_serverTaxPercent(),
                    server.registryAccess()
            ).thenAccept(affectedUuids -> EconomyManager.onServer(server, () -> {
                // Results (returned items, payouts, won items) are mailed; Eden_LD's Mail tab tells the players.
                expiryFailing = false;
                // Audit L11: settled auctions must leave the open screens, which otherwise kept showing them.
                if (affectedUuids != null && !affectedUuids.isEmpty()) {
                    AuctionNetworking.syncAuctionsToAll(server);
                }
            })).exceptionally(e -> {
                if (!expiryFailing) {
                    expiryFailing = true;
                    EconomyLdMod.LOGGER.warn("Auction expiry pass failed; repeats are logged at debug until it recovers", e);
                } else {
                    EconomyLdMod.LOGGER.debug("Auction expiry pass failed again", e);
                }
                return null;
            });
        }

        if (++cleanupTickCounter >= 1200) {
            cleanupTickCounter = 0;
            EconomyManager.getInstance().mailDatabase().cleanExpiredMail().exceptionally(e -> {
                EconomyLdMod.LOGGER.warn("Expired mail cleanup failed", e);
                return null;
            });
        }

        if (++historyTickCounter >= HISTORY_PRUNE_TICKS) {
            historyTickCounter = 0;
            EconomyManager.getInstance().pruneOldHistory();
        }
    }
}
