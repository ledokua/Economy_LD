package net.ledok.economy_ld.api;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Server-side hooks other mods can listen to (NPCs_LD's dialog conditions, for one). Plain listener
 * lists, always fired on the server thread after the transaction has committed.
 */
public final class EconomyEvents {
    private EconomyEvents() {}

    /** One mod's broken listener is logged and skipped: it must not stop the server tick or the listeners after it. */
    private static <T> void each(List<T> listeners, java.util.function.Consumer<T> call) {
        for (T listener : listeners) {
            try {
                call.accept(listener);
            } catch (RuntimeException | LinkageError e) {
                net.ledok.economy_ld.EconomyLdMod.LOGGER.error("An Economy_LD event listener failed: {}",
                        listener.getClass().getName(), e);
            }
        }
    }

    /** A player bought from a shop: {@code count} items for {@code price} total, already paid and delivered. */
    @FunctionalInterface
    public interface Purchase {
        void onPurchase(ServerPlayer player, UUID shopId, boolean adminShop, ItemStack item, long count, long price);
    }

    public static final List<Purchase> PURCHASE = new CopyOnWriteArrayList<>();

    public static void firePurchase(ServerPlayer player, UUID shopId, boolean adminShop, ItemStack item, long count, long price) {
        each(PURCHASE, l -> l.onPurchase(player, shopId, adminShop, item, count, price));
    }

    /**
     * A player's mail changed — new mail, or one read, claimed, deleted or recalled; {@code player}
     * null means everyone's (a mail to all players). Fired on the server thread, at most once per
     * player per tick, only for online players.
     */
    @FunctionalInterface
    public interface MailChanged {
        void onMailChanged(@org.jetbrains.annotations.Nullable UUID player);
    }

    public static final List<MailChanged> MAIL_CHANGED = new CopyOnWriteArrayList<>();

    public static void fireMailChanged(@org.jetbrains.annotations.Nullable UUID player) {
        each(MAIL_CHANGED, l -> l.onMailChanged(player));
    }

    /**
     * A player's coins moved between their wallet and their inventory — a deposit or a withdrawal
     * committed — so their balance changed. Fired on the server thread after the database write.
     */
    @FunctionalInterface
    public interface CoinsMoved {
        void onCoinsMoved(UUID player);
    }

    public static final List<CoinsMoved> COINS_MOVED = new CopyOnWriteArrayList<>();

    public static void fireCoinsMoved(UUID player) {
        each(COINS_MOVED, l -> l.onCoinsMoved(player));
    }
}
