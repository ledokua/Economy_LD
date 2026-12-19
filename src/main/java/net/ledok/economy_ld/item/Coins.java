package net.ledok.economy_ld.item;

import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.api.EconomyEvents;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.network.AuctionNetworking;
import net.ledok.economy_ld.network.EcoNotices;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity;
import net.ledok.economy_ld.util.InventoryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

/**
 * Moves money between the wallet and physical coins. Every method runs on the server main thread.
 *
 * <p>Deposits take the coins out of the inventory before the wallet is credited, and withdrawals debit
 * the wallet before any coin is handed out, so a failed or slow database write can never mint money.
 * A failed deposit hands the coins back; a withdrawal whose player left or died meanwhile is refunded.
 */
public final class Coins {
    private Coins() {
    }

    public enum WithdrawResult {
        STARTED, NO_SPACE,
        /** The server is stopping (or no database is open): nothing happened, and the player was told. */
        UNAVAILABLE
    }

    /** What these coins are worth together. */
    public static long valueOf(Map<CoinItem, Long> coins) {
        long total = 0L;
        for (Map.Entry<CoinItem, Long> entry : coins.entrySet()) {
            total += entry.getKey().value() * entry.getValue();
        }
        return total;
    }

    /** The fewest coins worth exactly {@code amount}, highest value first; counts may exceed a stack. */
    public static Map<CoinItem, Long> breakdown(long amount) {
        Map<CoinItem, Long> coins = new LinkedHashMap<>();
        long remaining = amount;
        for (CoinItem coin : ModItems.COINS) {
            long count = remaining / coin.value();
            if (count > 0) {
                coins.put(coin, count);
                remaining -= count * coin.value();
            }
        }
        return coins;
    }

    /** What a coin stack or a money bag is worth; 0 for anything else. */
    public static long valueOf(ItemStack stack) {
        if (stack.isEmpty()) {
            return 0L;
        }
        if (stack.getItem() instanceof CoinItem coin) {
            return coin.value() * stack.getCount();
        }
        if (stack.getItem() instanceof MoneyBagItem) {
            return MoneyBagItem.value(stack);
        }
        return 0L;
    }

    /** {@code value} as the smallest holder: nothing, a single coin stack, or a money bag. */
    public static ItemStack compact(long value) {
        if (value <= 0L) {
            return ItemStack.EMPTY;
        }
        Map<CoinItem, Long> coins = breakdown(value);
        if (coins.size() == 1) {
            Map.Entry<CoinItem, Long> only = coins.entrySet().iterator().next();
            if (only.getValue() <= CoinItem.MAX_STACK) {
                return new ItemStack(only.getKey(), only.getValue().intValue());
            }
        }
        return MoneyBagItem.of(value);
    }

    /**
     * Creative players can take coins from the creative tab for free, so a deposit there would mint money.
     * Tells the player why and returns false.
     */
    public static boolean canDeposit(ServerPlayer player) {
        if (!EconomyManager.getInstance().acceptsActionFrom(player)) {
            return false;
        }
        if (player.isCreative()) {
            EcoNotices.toast(player, Severity.WARNING, "economy_ld.coin.toast.creative");
            return false;
        }
        return true;
    }

    /** Deposits the coin stack or money bag in {@code hand}. */
    public static void depositHand(ServerPlayer player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        long total = valueOf(stack);
        if (total <= 0L || !canDeposit(player)) {
            return;
        }
        List<ItemStack> taken = List.of(stack.copy());
        player.setItemInHand(hand, ItemStack.EMPTY);
        credit(player, total, taken);
    }

    /**
     * Deposits every coin and money bag in the player's inventory, offhand included.
     *
     * @return the amount being deposited, or 0 when the player carried no coins or is in creative mode
     */
    public static long depositAll(ServerPlayer player) {
        if (!canDeposit(player)) {
            return 0L;
        }
        Inventory inventory = player.getInventory();
        long total = 0L;
        List<ItemStack> taken = new ArrayList<>();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            long value = valueOf(stack);
            if (value > 0L) {
                total += value;
                taken.add(stack.copy());
                inventory.setItem(i, ItemStack.EMPTY);
            }
        }
        if (total > 0L) {
            credit(player, total, taken);
        }
        return total;
    }

    private static void credit(ServerPlayer player, long total, List<ItemStack> taken) {
        EconomyManager manager = EconomyManager.getInstance();
        MinecraftServer server = player.server;
        UUID uuid = player.getUUID();
        String name = player.getName().getString();
        manager.give(uuid, name, total)
                .thenCompose(v -> log("COIN_DEPOSIT", null, uuid, total, taken.size() + " stacks"))
                .whenComplete((v, error) -> EconomyManager.onServer(server, () -> {
                    if (error != null) {
                        EconomyLdMod.LOGGER.error("Coin deposit of {} for {} failed, returning the coins", total, name, error);
                        returnCoins(server, uuid, name, taken);
                        return;
                    }
                    ServerPlayer online = live(server, uuid);
                    if (online != null) {
                        playCoinSound(online);
                        EcoNotices.toast(online, Severity.SUCCESS, "economy_ld.coin.toast.deposited", EcoNotices.money(total));
                    }
                    EconomyEvents.fireCoinsMoved(uuid);
                }));
    }

    private static void returnCoins(MinecraftServer server, UUID uuid, String name, List<ItemStack> taken) {
        ServerPlayer online = live(server, uuid);
        if (online == null) {
            for (ItemStack stack : taken) {
                EconomyManager.getInstance().deliverItem(uuid, stack, stack.getCount(), "COIN_DEPOSIT_FAILED")
                        .exceptionally(e -> {
                            EconomyLdMod.LOGGER.error("Lost {} returned coins for {}", stack, name, e);
                            return null;
                        });
            }
            return;
        }
        long dropped = 0L;
        for (ItemStack stack : taken) {
            dropped += InventoryOps.giveOrDrop(online, stack, stack.getCount());
        }
        EcoNotices.failed(online);
        EcoNotices.droppedItems(online, dropped);
    }

    /**
     * The player as they are now: the entity captured before an async call is replaced on respawn and
     * dropped on logout, and items handed to it would be lost. Null unless they are online and alive.
     */
    private static @Nullable ServerPlayer live(MinecraftServer server, UUID uuid) {
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        return player != null && player.isAlive() ? player : null;
    }

    /** Logs a transaction; a failure (or a database closed mid-flight) is only a warning, never a failed move. */
    private static CompletableFuture<Void> log(String type, @Nullable UUID from, @Nullable UUID to, long amount, String note) {
        try {
            return EconomyManager.getInstance().logTransaction(type, from, to, amount, note)
                    .exceptionally(e -> {
                        EconomyLdMod.LOGGER.warn("Failed to log {} of {}", type, amount, e);
                        return null;
                    });
        } catch (RuntimeException e) {
            EconomyLdMod.LOGGER.warn("Failed to log {} of {}", type, amount, e);
            return CompletableFuture.completedFuture(null);
        }
    }

    /**
     * Debits {@code amount} and hands it out as coins. Refuses up front when the coins would not fit
     * in the main inventory, so a large withdrawal never floods the ground with stacks.
     *
     * @param onDone called on the server thread with {@code true} on success, {@code false} for
     *               insufficient funds, or an exception when the database failed
     */
    public static WithdrawResult withdraw(ServerPlayer player, long amount,
                                          BiConsumer<Boolean, Throwable> onDone) {
        return withdraw(player, breakdown(amount), onDone);
    }

    /**
     * Debits what these exact coins are worth and hands them out (the inventory's purse picks coins by hand).
     * Same rules as {@link #withdraw(ServerPlayer, long, BiConsumer)}.
     */
    public static WithdrawResult withdraw(ServerPlayer player, Map<CoinItem, Long> coins,
                                          BiConsumer<Boolean, Throwable> onDone) {
        long amount = valueOf(coins);
        EconomyManager manager = EconomyManager.getInstance();
        if (!manager.acceptsActionFrom(player)) {
            return WithdrawResult.UNAVAILABLE;
        }
        if (!fits(player.getInventory(), coins)) {
            return WithdrawResult.NO_SPACE;
        }
        MinecraftServer server = player.server;
        UUID uuid = player.getUUID();
        String name = player.getName().getString();
        manager.take(uuid, name, amount)
                .thenCompose(taken -> Boolean.TRUE.equals(taken)
                        ? log("COIN_WITHDRAW", uuid, null, amount, coinCount(coins) + " coins").thenApply(v -> true)
                        : CompletableFuture.completedFuture(false))
                .whenComplete((taken, error) -> EconomyManager.onServer(server, () -> {
                    if (error == null && Boolean.TRUE.equals(taken)) {
                        ServerPlayer online = live(server, uuid);
                        if (online == null) {
                            manager.give(uuid, name, amount).exceptionally(e -> {
                                EconomyLdMod.LOGGER.error("Failed to refund withdrawal of {} for {}", amount, name, e);
                                return null;
                            });
                            return;
                        }
                        long dropped = 0L;
                        for (Map.Entry<CoinItem, Long> entry : coins.entrySet()) {
                            dropped += InventoryOps.giveOrDrop(online, new ItemStack(entry.getKey()), entry.getValue());
                        }
                        playCoinSound(online);
                        EcoNotices.droppedItems(online, dropped);
                        EconomyEvents.fireCoinsMoved(uuid);
                    }
                    onDone.accept(error == null && Boolean.TRUE.equals(taken), error);
                }));
        return WithdrawResult.STARTED;
    }

    /**
     * Takes {@code count} coins of one tier out of the money bag in {@code hand}, making change when the bag
     * holds larger coins: any tier works as long as the bag's value covers it. What is left is compacted, so a
     * bag holding a single stack's worth turns back into that stack. No database is involved.
     */
    public static void takeFromBag(ServerPlayer player, InteractionHand hand, CoinItem coin, int count) {
        ItemStack bag = player.getItemInHand(hand);
        if (!(bag.getItem() instanceof MoneyBagItem) || count < 1 || count > CoinItem.MAX_STACK) {
            return;
        }
        long value = MoneyBagItem.value(bag);
        long cost = coin.value() * count;
        if (cost > value) {
            return;
        }
        player.setItemInHand(hand, compact(value - cost));
        EcoNotices.droppedItems(player, InventoryOps.giveOrDrop(player, new ItemStack(coin), count));
        playCoinSound(player);
    }

    /** Pours the whole money bag in {@code hand} into the inventory as the fewest coins; overflow drops. */
    public static void emptyBag(ServerPlayer player, InteractionHand hand) {
        ItemStack bag = player.getItemInHand(hand);
        if (!(bag.getItem() instanceof MoneyBagItem)) {
            return;
        }
        Map<CoinItem, Long> coins = breakdown(MoneyBagItem.value(bag));
        player.setItemInHand(hand, ItemStack.EMPTY);
        long dropped = 0L;
        for (Map.Entry<CoinItem, Long> entry : coins.entrySet()) {
            dropped += InventoryOps.giveOrDrop(player, new ItemStack(entry.getKey()), entry.getValue());
        }
        EcoNotices.droppedItems(player, dropped);
        playCoinSound(player);
    }

    public static long coinCount(Map<CoinItem, Long> coins) {
        return coins.values().stream().mapToLong(Long::longValue).sum();
    }

    /** Whether the coins fit into the 36 main slots, topping up partial stacks first. */
    private static boolean fits(Inventory inventory, Map<CoinItem, Long> coins) {
        long emptySlots = 0L;
        for (ItemStack stack : inventory.items) {
            if (stack.isEmpty()) {
                emptySlots++;
            }
        }
        long slotsNeeded = 0L;
        for (Map.Entry<CoinItem, Long> entry : coins.entrySet()) {
            long room = 0L;
            for (ItemStack stack : inventory.items) {
                if (stack.is(entry.getKey()) && stack.getComponentsPatch().isEmpty()) {
                    room += stack.getMaxStackSize() - stack.getCount();
                }
            }
            long rest = Math.max(0L, entry.getValue() - room);
            slotsNeeded += (rest + CoinItem.MAX_STACK - 1) / CoinItem.MAX_STACK;
            if (slotsNeeded > emptySlots) {
                return false;
            }
        }
        return true;
    }

    private static void playCoinSound(ServerPlayer player) {
        player.playNotifySound(SoundEvents.CHAIN_PLACE, SoundSource.PLAYERS, 0.6f, 1.6f);
    }
}
