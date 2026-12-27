package net.ledok.economy_ld.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.ledok.economy_ld.client.screen.ShopClientState;
import net.ledok.economy_ld.network.packet.s2c.ShopListingsSyncS2CPacket;
import net.ledok.economy_ld.network.packet.s2c.ShopSalesS2CPacket;

/**
 * Client-side shop receivers. They live under {@code client/} so common code never links client classes
 * (audit L16); the payload types are still registered in common by {@code ShopNetworking.registerPayloadTypes}.
 */
public final class ShopClientNetworking {
    private ShopClientNetworking() {
    }

    public static void register() {
        ClientPlayNetworking.registerGlobalReceiver(ShopListingsSyncS2CPacket.TYPE, (payload, context) ->
                ShopClientState.setListings(payload.shopId(), payload.adminShop(), payload.ownerOrOperator(), payload.ownerLabel(),
                        payload.openerBalance(), payload.listings(), payload.soldToday(), payload.adminCoinsToday(), payload.adminCoinsCap()));
        ClientPlayNetworking.registerGlobalReceiver(ShopSalesS2CPacket.TYPE, (payload, context) -> ShopClientState.setSales(payload));
    }
}
