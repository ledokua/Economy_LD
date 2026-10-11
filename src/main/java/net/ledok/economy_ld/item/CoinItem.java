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

/**
 * A physical coin worth a fixed amount of the wallet currency. Coins are a bearer form of the
 * balance: right-click deposits the held stack, sneak + right-click deposits every coin carried,
 * and {@code /withdraw} turns balance back into coins.
 */
public class CoinItem extends Item {
    public static final int MAX_STACK = 99;

    private final long value;
    private final int nameColor;

    public CoinItem(long value, int nameColor, Properties properties) {
        super(properties.stacksTo(MAX_STACK));
        this.value = value;
        this.nameColor = nameColor;
    }

    /**
     * Which of the four textures a stack shows, 0 to 3: one coin up to 16, two coins up to 32, three up to
     * 64, a pile above that. The coin models switch on it through the {@code economy_ld:stack_stage}
     * predicate, which the client reports as {@code stage / 3}.
     */
    public static int stackStage(int count) {
        return count <= 16 ? 0 : count <= 32 ? 1 : count <= 64 ? 2 : 3;
    }

    /** What one coin is worth in the wallet currency. */
    public long value() {
        return value;
    }

    @Override
    public Component getName(ItemStack stack) {
        return super.getName(stack).copy().withColor(nameColor);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.economy_ld.coin.tooltip.value", CoinText.amount(value))
                .withStyle(ChatFormatting.GRAY));
        if (stack.getCount() > 1) {
            tooltip.add(Component.translatable("item.economy_ld.coin.tooltip.stack",
                    CoinText.amount(value * stack.getCount())).withStyle(ChatFormatting.GRAY));
        }
        tooltip.add(Component.translatable("item.economy_ld.coin.tooltip.hint").withStyle(ChatFormatting.DARK_GRAY));
    }

    /** Clicking one coin type onto a different one bags them together in the slot. */
    @Override
    public boolean overrideOtherStackedOnMe(ItemStack coins, ItemStack cursor, Slot slot, ClickAction action,
                                            Player player, SlotAccess access) {
        if (action != ClickAction.PRIMARY || !(cursor.getItem() instanceof CoinItem) || cursor.is(this)) {
            return false;
        }
        ItemStack bag = MoneyBagItem.of(Coins.valueOf(coins) + Coins.valueOf(cursor));
        if (!slot.allowModification(player) || !slot.mayPlace(bag)) {
            return false;
        }
        slot.set(bag);
        access.set(ItemStack.EMPTY);
        return true;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        if (player instanceof ServerPlayer serverPlayer) {
            if (serverPlayer.isShiftKeyDown()) {
                Coins.depositAll(serverPlayer);
            } else {
                Coins.depositHand(serverPlayer, hand);
            }
        }
        return InteractionResultHolder.sidedSuccess(player.getItemInHand(hand), level.isClientSide());
    }
}
