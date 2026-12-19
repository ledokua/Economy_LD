package net.ledok.economy_ld.network.packet.c2s;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** The client closed the auction house screen: it no longer needs market updates (see {@code AuctionViewers}). */
public record AuctionClosedC2SPacket() implements CustomPacketPayload {
    public static final AuctionClosedC2SPacket INSTANCE = new AuctionClosedC2SPacket();

    public static final Type<AuctionClosedC2SPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "auction_closed")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, AuctionClosedC2SPacket> CODEC = StreamCodec.unit(INSTANCE);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
