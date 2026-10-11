package net.ledok.economy_ld.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.item.CoinItem;
import net.ledok.economy_ld.item.Coins;
import net.ledok.economy_ld.item.ModItems;
import net.ledok.economy_ld.network.packet.c2s.MoneyBagActionC2SPacket;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity;
import net.minecraft.server.level.ServerPlayer;

/**
 * The money bag screen's packet, and the wallet actions behind the wallet bar in Eden_LD's Mail tab
 * ({@link #withdraw} and {@link #depositAll}, called by Eden_LD on the server). Everything is validated here.
 */
public final class CoinNetworking {
    private CoinNetworking() {
    }

    public static void registerPayloadTypes() {
        PayloadTypeRegistry.playC2S().register(MoneyBagActionC2SPacket.TYPE, MoneyBagActionC2SPacket.CODEC);
    }

    public static void registerServerReceivers() {
        ServerPlayNetworking.registerGlobalReceiver(MoneyBagActionC2SPacket.TYPE, (payload, context) ->
                context.server().execute(() -> handleBag(payload, context.player())));
    }

    /**
     * Deposits every coin and money bag the player carries into their wallet, with the usual toasts
     * (refused in creative mode, "no coins" when there are none). Server thread only.
     */
    public static void depositAll(ServerPlayer player) {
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
        Coins.WithdrawResult result = Coins.withdraw(player, amount, (success, error) -> {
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
                    EcoNotices.count(Coins.coinCount(Coins.breakdown(amount))));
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
