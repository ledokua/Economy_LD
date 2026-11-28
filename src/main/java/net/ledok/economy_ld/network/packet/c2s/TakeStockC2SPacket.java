package net.ledok.economy_ld.network.packet.c2s;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** The owner takes {@code quantity} items out of a listing's stock into their inventory (TAKE, beside RESTOCK). */
public record TakeStockC2SPacket(UUID listingId, int quantity) implements CustomPacketPayload {
    public static final Type<TakeStockC2SPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "take_stock")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, TakeStockC2SPacket> CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, TakeStockC2SPacket::listingId,
            ByteBufCodecs.VAR_INT, TakeStockC2SPacket::quantity,
            TakeStockC2SPacket::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
