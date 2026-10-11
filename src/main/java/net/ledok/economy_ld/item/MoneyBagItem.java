package net.ledok.economy_ld.item;

import net.ledok.economy_ld.util.CoinText;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Holds any mix of coins in one slot. It forms when one coin type is clicked onto another; clicking coins
 * or another bag onto it adds them, and right-clicking it with an empty cursor takes out the largest coins
 * it holds. Right-click in the world opens the bag screen; sneak + right-click deposits every coin carried.
 */
public class MoneyBagItem extends Item {
    /** Opens the bag screen for a hand; set by the client entrypoint, a no-op on a dedicated server. */
    public static Consumer<InteractionHand> screenOpener = hand -> {
    };

    public MoneyBagItem(Properties properties) {
        super(properties.stacksTo(1).component(ModItems.BAG_VALUE, 0L));
    }

    /**
     * Which bag texture shows, 0 to 3: the tie takes the color of the most valuable coin inside — bronze,
     * silver, gold, emerald. The model switches on the {@code economy_ld:bag_tier} predicate ({@code tier / 3}).
     */
    public static int tier(long value) {
        return value >= ModItems.EMERALD_COIN.value() ? 3
                : value >= ModItems.GOLD_COIN.value() ? 2
                : value >= ModItems.SILVER_COIN.value() ? 1 : 0;
    }

    public static long value(ItemStack stack) {
        return stack.getOrDefault(ModItems.BAG_VALUE, 0L);
    }

    public static ItemStack of(long value) {
        ItemStack bag = new ItemStack(ModItems.MONEY_BAG);
        bag.set(ModItems.BAG_VALUE, value);
        return bag;
    }

    /** A bag cursor clicked onto coins in a slot takes them in. */
    @Override
    public boolean overrideStackedOnOther(ItemStack bag, Slot slot, ClickAction action, Player player) {
        if (action != ClickAction.PRIMARY) {
            return false;
        }
        ItemStack target = slot.getItem();
        long added = Coins.valueOf(target);
        if (added <= 0L || !slot.allowModification(player)) {
            return false;
        }
        bag.set(ModItems.BAG_VALUE, value(bag) + added);
        slot.set(ItemStack.EMPTY);
        return true;
    }

    @Override
    public boolean overrideOtherStackedOnMe(ItemStack bag, ItemStack cursor, Slot slot, ClickAction action,
                                            Player player, SlotAccess access) {
        if (!slot.allowModification(player)) {
            return false;
        }
        if (action == ClickAction.PRIMARY) {
            long added = Coins.valueOf(cursor);
            if (added <= 0L) {
                return false;
            }
            bag.set(ModItems.BAG_VALUE, value(bag) + added);
            access.set(ItemStack.EMPTY);
            return true;
        }
        if (!cursor.isEmpty()) {
            return false;
        }
        Map<CoinItem, Long> coins = Coins.breakdown(value(bag));
        if (coins.isEmpty()) {
            slot.set(ItemStack.EMPTY);
            return true;
        }
        Map.Entry<CoinItem, Long> largest = coins.entrySet().iterator().next();
        int count = (int) Math.min(largest.getValue(), CoinItem.MAX_STACK);
        access.set(new ItemStack(largest.getKey(), count));
        slot.set(Coins.compact(value(bag) - largest.getKey().value() * count));
        return true;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        long value = value(stack);
        tooltip.add(Component.translatable("item.economy_ld.money_bag.tooltip.value", CoinText.amount(value))
                .withStyle(ChatFormatting.GOLD));
        for (Map.Entry<CoinItem, Long> entry : Coins.breakdown(value).entrySet()) {
            tooltip.add(Component.translatable("item.economy_ld.money_bag.tooltip.coin",
                    String.format(java.util.Locale.ROOT, "%,d", entry.getValue()),
                    entry.getKey().getName(new ItemStack(entry.getKey()))).withStyle(ChatFormatting.GRAY));
        }
        tooltip.add(Component.translatable("item.economy_ld.money_bag.tooltip.hint").withStyle(ChatFormatting.DARK_GRAY));
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        if (player.isShiftKeyDown()) {
            if (player instanceof ServerPlayer serverPlayer) {
                Coins.depositAll(serverPlayer);
            }
        } else if (level.isClientSide()) {
            screenOpener.accept(hand);
        }
        return InteractionResultHolder.sidedSuccess(player.getItemInHand(hand), level.isClientSide());
    }
}
