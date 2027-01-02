package net.ledok.economy_ld.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.ledok.economy_ld.util.ClickGuard;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.client.screen.AuctionScreen;
import net.ledok.economy_ld.client.screen.AuctionClientState;
import net.ledok.economy_ld.client.screen.EcoToasts;
import net.ledok.economy_ld.client.screen.MoneyBagScreen;
import net.ledok.economy_ld.client.screen.ShopClientState;
import net.ledok.economy_ld.client.screen.ShopScreen;
import net.ledok.economy_ld.screen.ModMenus;
import net.ledok.economy_ld.item.CoinItem;
import net.ledok.economy_ld.item.ModItems;
import net.ledok.economy_ld.item.MoneyBagItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.renderer.item.ItemProperties;
import net.minecraft.resources.ResourceLocation;

public class EconomyLdModClient implements ClientModInitializer {

    private int lastOpenVersion = -1;

    @Override
    public void onInitializeClient() {
        MenuScreens.register(ModMenus.SHOP_BROWSE, ShopScreen::new); // VectorLib port (owo original: ShopBrowseScreen)
        ShopClientNetworking.register();
        AuctionClientNetworking.register();
        EcoToasts.register(); // notice receiver + the HUD toast overlay shared by every screen
        InventoryPurse.register(); // the money bag button + withdraw panel in the survival inventory
        // Toast close buttons: overlays take no input, so clicks are checked before any screen handles them.
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            ClickGuard guard = new ClickGuard(); // so closing a toast never drops the carried stack
            ScreenMouseEvents.allowMouseClick(screen).register((s, mouseX, mouseY, button) ->
                    guard.press(button, EcoToasts.onScreenClick(s, mouseX, mouseY, button)));
            ScreenMouseEvents.allowMouseRelease(screen).register((s, mouseX, mouseY, button) -> guard.release(button));
        });
        ResourceLocation stackStage = ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "stack_stage");
        for (CoinItem coin : ModItems.COINS) {
            ItemProperties.register(coin, stackStage,
                    (stack, level, entity, seed) -> CoinItem.stackStage(stack.getCount()) / 3f);
        }
        MoneyBagItem.screenOpener = hand -> Minecraft.getInstance().setScreen(new MoneyBagScreen(hand));
        ItemProperties.register(ModItems.MONEY_BAG, ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "bag_tier"),
                (stack, level, entity, seed) -> MoneyBagItem.tier(MoneyBagItem.value(stack)) / 3f);

        // Session state is per-server; the open-version sentinels must return to -1 alongside the
        // counters, or the reset-to-0 counters would read as a new open request after reconnect.
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ShopClientState.clear();
            AuctionClientState.clear();
            lastOpenVersion = -1;
        });

        // Open auction screen when server sends OpenAuctionScreenS2CPacket
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            int v = AuctionClientState.getOpenVersion();
            if (lastOpenVersion == -1) {
                lastOpenVersion = v;
                return;
            }
            if (v != lastOpenVersion) {
                lastOpenVersion = v;
                if (client.screen instanceof AuctionScreen) {
                    return; // opened twice: replacing it would report the auction house closed to the server
                }
                client.setScreen(new AuctionScreen()); // VectorLib port (owo original: AuctionBrowseScreen)
            }
        });
    }
}
