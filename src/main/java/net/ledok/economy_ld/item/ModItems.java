package net.ledok.economy_ld.item;

import com.mojang.serialization.Codec;
import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.block.ModBlocks;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.List;

public final class ModItems {
    // Each tier is worth 100 of the one below; a stack caps at 99 so it never equals the next coin.
    public static final CoinItem BRONZE_COIN = new CoinItem(1L, 0xC07A4A, new Item.Properties());
    public static final CoinItem SILVER_COIN = new CoinItem(100L, 0xB8B8B8, new Item.Properties());
    public static final CoinItem GOLD_COIN = new CoinItem(10_000L, 0xF0B53C, new Item.Properties());
    public static final CoinItem EMERALD_COIN = new CoinItem(1_000_000L, 0x4FB84A, new Item.Properties());

    /** What a money bag holds, in the wallet currency. Registered before the bag that defaults it. */
    public static final DataComponentType<Long> BAG_VALUE = Registry.register(
            BuiltInRegistries.DATA_COMPONENT_TYPE, id("bag_value"),
            DataComponentType.<Long>builder().persistent(Codec.LONG).networkSynchronized(ByteBufCodecs.VAR_LONG).build());
    public static final MoneyBagItem MONEY_BAG = new MoneyBagItem(new Item.Properties());

    /** Highest value first, the order {@link Coins#breakdown(long)} pays out in. */
    public static final List<CoinItem> COINS = List.of(EMERALD_COIN, GOLD_COIN, SILVER_COIN, BRONZE_COIN);

    private ModItems() {
    }

    public static void register() {
        Registry.register(BuiltInRegistries.ITEM, id("bronze_coin"), BRONZE_COIN);
        Registry.register(BuiltInRegistries.ITEM, id("silver_coin"), SILVER_COIN);
        Registry.register(BuiltInRegistries.ITEM, id("gold_coin"), GOLD_COIN);
        Registry.register(BuiltInRegistries.ITEM, id("emerald_coin"), EMERALD_COIN);
        Registry.register(BuiltInRegistries.ITEM, id("money_bag"), MONEY_BAG);

        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, id("main"), FabricItemGroup.builder()
                .title(Component.translatable("itemGroup.economy_ld"))
                .icon(() -> new ItemStack(GOLD_COIN))
                .displayItems((parameters, output) -> {
                    output.accept(ModBlocks.SHOP_BLOCK);
                    output.accept(ModBlocks.AUCTION_BLOCK);
                    output.accept(ModBlocks.ADMIN_SHOP_BLOCK);
                    output.accept(BRONZE_COIN);
                    output.accept(SILVER_COIN);
                    output.accept(GOLD_COIN);
                    output.accept(EMERALD_COIN);
                })
                .build());
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, path);
    }
}
