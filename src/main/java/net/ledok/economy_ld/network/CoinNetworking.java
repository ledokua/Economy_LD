package net.ledok.economy_ld.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.item.CoinItem;
import net.ledok.economy_ld.item.Coins;
import net.ledok.economy_ld.item.ModItems;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.network.packet.c2s.MoneyBagActionC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.PurseC2SPacket;
import net.ledok.economy_ld.network.packet.s2c.WalletBalanceS2CPacket;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The money bag screen's packet, the inventory purse's packets, and the wallet actions behind the wallet bar in
 * Eden_LD's Mail tab ({@link #withdraw} and {@link #depositAll}, called by Eden_LD on the server). Everything is
 * validated here.
 */
public final class CoinNetworking {
    private static volatile net.minecraft.server.MinecraftServer server;

    private CoinNetworking() {
    }

    public static void registerPayloadTypes() {
        PayloadTypeRegistry.playC2S().register(MoneyBagActionC2SPacket.TYPE, MoneyBagActionC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(PurseC2SPacket.TYPE, PurseC2SPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(WalletBalanceS2CPacket.TYPE, WalletBalanceS2CPacket.CODEC);
    }

    public static void registerServerReceivers() {
        ServerPlayNetworking.registerGlobalReceiver(MoneyBagActionC2SPacket.TYPE, (payload, context) ->
                EconomyManager.onServer(context.server(), () -> {
                    // Only DEPOSIT reaches the database; taking coins out of a bag stays unlimited.
                    if (payload.action() != MoneyBagActionC2SPacket.Action.DEPOSIT
                            || net.ledok.economy_ld.util.ActionLimiter.allow(context.player(),
                            net.ledok.economy_ld.util.ActionLimiter.Kind.PURSE)) {
                        handleBag(payload, context.player());
                    }
                }));
        ServerPlayNetworking.registerGlobalReceiver(PurseC2SPacket.TYPE, (payload, context) ->
                EconomyManager.onServer(context.server(), () -> {
                    if (net.ledok.economy_ld.util.ActionLimiter.allow(context.player(),
                            net.ledok.economy_ld.util.ActionLimiter.Kind.PURSE)) {
                        handlePurse(payload, context.player());
                    }
                }));
        // An open purse shows the balance; any coin deposit or withdrawal (purse, right-click, command,
        // Eden's wallet bar) refreshes it.
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTED.register(started -> server = started);
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPED.register(stopped -> server = null);
        net.ledok.economy_ld.api.EconomyEvents.COINS_MOVED.add(uuid -> {
            if (server != null) {
                ServerPlayer player = server.getPlayerList().getPlayer(uuid);
                if (player != null) {
                    sendBalance(player);
                }
            }
        });
    }

    /** The most of one coin the purse withdraws at once: a full main inventory of it. */
    private static final int PURSE_MAX_PER_COIN = CoinItem.MAX_STACK * 36;

    private static void handlePurse(PurseC2SPacket payload, ServerPlayer player) {
        if (!EconomyManager.getInstance().isRunning()) {
            return;
        }
        switch (payload.action()) {
            case BALANCE -> sendBalance(player);
            case WITHDRAW -> {
                Map<CoinItem, Long> coins = new LinkedHashMap<>();
                for (int i = 0; i < ModItems.COINS.size() && i < payload.counts().size(); i++) {
                    int count = payload.counts().get(i);
                    if (count < 0 || count > PURSE_MAX_PER_COIN) {
                        return;
                    }
                    if (count > 0) {
                        coins.put(ModItems.COINS.get(i), (long) count);
                    }
                }
                if (!coins.isEmpty()) {
                    withdrawCoins(player, coins);
                }
            }
        }
    }

    /** Sends the player's balance to their purse (nothing when their client has no purse). */
    public static void sendBalance(ServerPlayer player) {
        if (!ServerPlayNetworking.canSend(player, WalletBalanceS2CPacket.TYPE)) {
            return;
        }
        UUID uuid = player.getUUID();
        var playerServer = player.server;
        EconomyManager.getInstance().getBalance(uuid, player.getName().getString())
                .whenComplete((balance, error) -> EconomyManager.onServer(playerServer, () -> {
                    ServerPlayer online = playerServer.getPlayerList().getPlayer(uuid);
                    if (error == null && online != null) {
                        ServerPlayNetworking.send(online, new WalletBalanceS2CPacket(balance));
                    }
                }));
    }

    /**
     * Deposits every coin and money bag the player carries into their wallet, with the usual toasts
     * (refused in creative mode, "no coins" when there are none). Server thread only.
     */
    public static void depositAll(ServerPlayer player) {
        if (!EconomyManager.getInstance().acceptsActionFrom(player)) {
            return; // the server is stopping (audit L3); says so once, not also "no coins"
        }
        if (player.isCreative()) {
            Coins.canDeposit(player); // explains why
        } else if (Coins.depositAll(player) == 0L) {
            EcoNotices.toast(player, Severity.NEUTRAL, "economy_ld.coin.toast.no_coins");
        }
    }

    /**
     * Withdraws {@code amount} from the player's wallet as coins, with the usual toasts (too little money,
     * no inventory space, done). Server thread only; amounts of 0 or less do nothing.
     */
    public static void withdraw(ServerPlayer player, long amount) {
        if (amount <= 0L) {
            return;
        }
        withdrawCoins(player, Coins.breakdown(amount));
    }

    /** Withdraws exactly these coins, with the same toasts as {@link #withdraw}. Server thread only. */
    public static void withdrawCoins(ServerPlayer player, Map<CoinItem, Long> coins) {
        long amount = Coins.valueOf(coins);
        Coins.WithdrawResult result = Coins.withdraw(player, coins, (success, error) -> {
            if (error != null) {
                EconomyLdMod.LOGGER.error("Coin withdrawal of {} for {} failed", amount,
                        player.getName().getString(), error);
                EcoNotices.failed(player);
            } else if (!success) {
                EcoNotices.toast(player, Severity.WARNING, "economy_ld.coin.toast.insufficient",
                        EcoNotices.money(amount));
            } else {
                EcoNotices.toast(player, Severity.SUCCESS, "economy_ld.coin.toast.withdrawn",
                        EcoNotices.money(amount));
            }
        });
        if (result == Coins.WithdrawResult.NO_SPACE) {
            EcoNotices.toast(player, Severity.WARNING, "economy_ld.coin.toast.no_space",
                    EcoNotices.count(Coins.coinCount(coins)));
        }
    }

    private static void handleBag(MoneyBagActionC2SPacket payload, ServerPlayer player) {
        switch (payload.action()) {
            case TAKE -> {
                if (payload.coinIndex() < 0 || payload.coinIndex() >= ModItems.COINS.size()) {
                    return;
                }
                CoinItem coin = ModItems.COINS.get(payload.coinIndex());
                Coins.takeFromBag(player, payload.hand(), coin, payload.count());
            }
            case TAKE_ALL -> Coins.emptyBag(player, payload.hand());
            case DEPOSIT -> Coins.depositHand(player, payload.hand());
        }
    }
}
