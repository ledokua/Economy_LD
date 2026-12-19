package net.ledok.economy_ld.screen;

import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerType;
import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.MenuType;

public final class ModMenus {
    public static MenuType<ShopBrowseScreenHandler> SHOP_BROWSE;

    private ModMenus() {
    }

    public static void register() {
        SHOP_BROWSE = Registry.register(
                BuiltInRegistries.MENU,
                id("shop_browse"),
                // Carries the shop id to the client with the open packet (audit L15); client and server must match.
                new ExtendedScreenHandlerType<>(ShopBrowseScreenHandler::new, ShopBrowseScreenHandler.OpenData.STREAM_CODEC)
        );
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, path);
    }
}
