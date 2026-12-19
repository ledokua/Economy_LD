package net.ledok.economy_ld.util;

import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.manager.EconomyManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.UUID;

/**
 * Server-side inventory helpers shared by shop and auction networking.
 * All methods must be called on the server main thread.
 */
public final class InventoryOps {
    private InventoryOps() {
    }

    /**
     * Normalizes a template stack through a serialization round-trip so component
     * ordering differences don't break {@link ItemStack#isSameItemSameComponents}.
     */
    private static ItemStack normalize(ServerPlayer player, ItemStack stack) {
        try {
            String encoded = ItemStackSerializationUtil.toBase64(stack, player.registryAccess());
            return ItemStackSerializationUtil.fromBase64(encoded, player.registryAccess());
        } catch (Exception e) {
            EconomyLdMod.LOGGER.warn("Failed to normalize item stack for matching, falling back to original", e);
            return stack;
        }
    }

    /** Counts matching items in the 36 main slots; worn armor and the off-hand are never counted or taken. */
    public static int countMatchingItems(ServerPlayer player, ItemStack template) {
        ItemStack normalizedTemplate = normalize(player, template);
        int available = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (stack.isEmpty()) {
                continue;
            }
            ItemStack normalizedStack;
            try {
                String encoded = ItemStackSerializationUtil.toBase64(stack.copyWithCount(1), player.registryAccess());
                normalizedStack = ItemStackSerializationUtil.fromBase64(encoded, player.registryAccess());
            } catch (Exception e) {
                continue;
            }
            if (!ItemStack.isSameItemSameComponents(normalizedStack, normalizedTemplate)) {
                continue;
            }
            available += stack.getCount();
        }
        return available;
    }

    /** How many of the template item the 36 main slots can still take: empty slots and matching partial stacks. */
    public static int freeSpaceFor(ServerPlayer player, ItemStack template) {
        int max = Math.max(1, template.getMaxStackSize());
        long space = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (stack.isEmpty()) {
                space += max;
            } else if (ItemStack.isSameItemSameComponents(stack, template)) {
                space += Math.max(0, max - stack.getCount());
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, space);
    }

    /** Takes up to {@code wanted} matching items from the 36 main slots; returns how many it took. */
    public static int removeMatchingItems(ServerPlayer player, ItemStack template, int wanted) {
        ItemStack normalizedTemplate = normalize(player, template);
        int removed = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (stack.isEmpty()) {
                continue;
            }
            ItemStack normalizedStack;
            try {
                String encoded = ItemStackSerializationUtil.toBase64(stack.copyWithCount(1), player.registryAccess());
                normalizedStack = ItemStackSerializationUtil.fromBase64(encoded, player.registryAccess());
            } catch (Exception e) {
                continue;
            }
            if (!ItemStack.isSameItemSameComponents(normalizedStack, normalizedTemplate)) {
                continue;
            }
            int take = Math.min(wanted - removed, stack.getCount());
            stack.shrink(take);
            removed += take;
            if (removed >= wanted) {
                break;
            }
        }
        return removed;
    }

    /**
     * Gives {@code totalAmount} of the template item, splitting into legal stacks; drops what doesn't fit.
     *
     * @return the number of items dropped at the player's feet (0 when everything fit)
     */
    public static long giveOrDrop(ServerPlayer player, ItemStack template, long totalAmount) {
        long remaining = totalAmount;
        long dropped = 0;
        int maxStack = Math.max(1, template.getMaxStackSize());
        while (remaining > 0) {
            int toGiveCount = (int) Math.min(remaining, maxStack);
            ItemStack toGive = template.copyWithCount(toGiveCount);
            boolean added = player.getInventory().add(toGive);
            // Inventory.add leaves the remainder in the stack and returns false after a partial insert too.
            if (!added && !toGive.isEmpty()) {
                dropped += toGive.getCount();
                player.drop(toGive, false);
            }
            remaining -= toGiveCount;
        }
        return dropped;
    }

    /**
     * Gives items without ever dropping them: what fits goes into the live player's inventory, the rest (or
     * everything, when they are offline or dead) is mailed. For deliveries that can be far larger than an
     * inventory, such as bulk shop buys and returned shop stock (audit L12).
     *
     * @return the number of items mailed (0 when everything fit)
     */
    public static long giveOrMailOverflow(MinecraftServer server, UUID playerUuid, ItemStack template, long totalAmount) {
        if (totalAmount <= 0 || template.isEmpty()) {
            return 0L;
        }
        long remaining = totalAmount;
        ServerPlayer live = server.getPlayerList().getPlayer(playerUuid);
        if (live != null && live.isAlive() && !live.hasDisconnected()) {
            int maxStack = Math.max(1, template.getMaxStackSize());
            while (remaining > 0) {
                int count = (int) Math.min(remaining, maxStack);
                ItemStack give = template.copyWithCount(count);
                live.getInventory().add(give);
                // Inventory.add leaves the remainder in the stack; once something is left, nothing more fits.
                remaining -= count - give.getCount();
                if (!give.isEmpty()) {
                    break;
                }
            }
            live.inventoryMenu.sendAllDataToRemote();
        }
        long mailed = remaining;
        while (remaining > 0) {
            int count = (int) Math.min(remaining, Integer.MAX_VALUE);
            EconomyManager.getInstance().deliverItem(playerUuid, template, count, UNDELIVERED_REASON);
            remaining -= count;
        }
        return mailed;
    }

    /** Mail reason for items a player was owed but could not be handed, see {@link #giveOrMail}. */
    public static final String UNDELIVERED_REASON = "UNDELIVERED_ITEMS";

    /**
     * Gives items after an async step, when the player who started it may have logged out or died
     * meanwhile: re-resolves them by UUID, hands the items to the live player (dropping what does not
     * fit, like {@link #giveOrDrop}), and mails everything when they are offline or dead.
     *
     * @return the number of items dropped at the player's feet (0 when everything fit or was mailed)
     */
    public static long giveOrMail(MinecraftServer server, UUID playerUuid, ItemStack template, long totalAmount) {
        if (totalAmount <= 0 || template.isEmpty()) {
            return 0L;
        }
        ServerPlayer live = server.getPlayerList().getPlayer(playerUuid);
        if (live != null && live.isAlive()) {
            long dropped = giveOrDrop(live, template, totalAmount);
            live.inventoryMenu.sendAllDataToRemote();
            return dropped;
        }
        long remaining = totalAmount;
        while (remaining > 0) {
            int count = (int) Math.min(remaining, Integer.MAX_VALUE);
            EconomyManager.getInstance().deliverItem(playerUuid, template, count, UNDELIVERED_REASON);
            remaining -= count;
        }
        return 0L;
    }
}
