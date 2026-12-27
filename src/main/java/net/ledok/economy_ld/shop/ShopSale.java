package net.ledok.economy_ld.shop;

import net.minecraft.world.item.ItemStack;

/**
 * One trade at a player shop, for the owner's sales history (1.0.18).
 *
 * @param bought    true: a player bought from the shop (the owner earned coins); false: a player sold to it (the owner paid)
 * @param player    the other player's name; empty when it isn't known
 * @param item      what was traded, as one item; empty when it can't be read any more
 * @param items     how many items
 * @param coins     what the whole trade cost
 * @param timestamp when, in epoch seconds
 */
public record ShopSale(boolean bought, String player, ItemStack item, long items, long coins, long timestamp) {
}
