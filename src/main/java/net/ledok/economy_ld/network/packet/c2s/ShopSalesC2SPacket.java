package net.ledok.economy_ld.network.packet.c2s;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** The owner asks for the sales history of the shop they have open (1.0.18). The server takes the shop from the menu. */
public record ShopSalesC2SPacket() implements CustomPacketPayload {
    public static final Type<ShopSalesC2SPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "shop_sales_request")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, ShopSalesC2SPacket> CODEC =
            StreamCodec.unit(new ShopSalesC2SPacket());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
