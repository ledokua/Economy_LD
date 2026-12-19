package net.ledok.economy_ld.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.ledok.economy_ld.client.screen.AuctionClientState;
import net.ledok.economy_ld.network.packet.s2c.AuctionListSyncS2CPacket;
import net.ledok.economy_ld.network.packet.s2c.OpenAuctionScreenS2CPacket;

/**
 * Client-side auction receivers. They live under {@code client/} so common code never links client classes
 * (audit L16); the payload types are still registered in common by {@code AuctionNetworking.registerPayloadTypes}.
 */
public final class AuctionClientNetworking {
    private AuctionClientNetworking() {
    }

    public static void register() {
        ClientPlayNetworking.registerGlobalReceiver(AuctionListSyncS2CPacket.TYPE, (payload, context) -> {
            AuctionClientState.setAuctions(payload.auctions());
            AuctionClientState.setPlayerBalance(payload.playerBalance());
            AuctionClientState.setListingFeePercent(payload.listingFeePercent());
        });
        ClientPlayNetworking.registerGlobalReceiver(OpenAuctionScreenS2CPacket.TYPE, (payload, context) ->
                AuctionClientState.markOpenRequested());
    }
}
