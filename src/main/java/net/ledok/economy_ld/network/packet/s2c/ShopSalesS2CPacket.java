package net.ledok.economy_ld.network.packet.s2c;

import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.shop.ShopSale;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A shop's newest trades, newest first, for its owner (1.0.18).
 *
 * @param totalDays the days {@code earned} and {@code paid} cover
 * @param keepDays  how long the server keeps sales (0 = forever)
 */
public record ShopSalesS2CPacket(UUID shopId, int totalDays, long earned, long paid, int keepDays, List<ShopSale> sales)
        implements CustomPacketPayload {
    public static final Type<ShopSalesS2CPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "shop_sales")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, ShopSalesS2CPacket> CODEC = StreamCodec.of(
            ShopSalesS2CPacket::write,
            ShopSalesS2CPacket::read
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void write(RegistryFriendlyByteBuf buf, ShopSalesS2CPacket payload) {
        buf.writeUUID(payload.shopId);
        buf.writeVarInt(payload.totalDays);
        buf.writeVarLong(payload.earned);
        buf.writeVarLong(payload.paid);
        buf.writeVarInt(payload.keepDays);
        buf.writeVarInt(payload.sales.size());
        for (ShopSale sale : payload.sales) {
            buf.writeBoolean(sale.bought());
            buf.writeUtf(sale.player(), 64);
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, sale.item());
            buf.writeVarLong(sale.items());
            buf.writeVarLong(sale.coins());
            buf.writeVarLong(sale.timestamp());
        }
    }

    private static ShopSalesS2CPacket read(RegistryFriendlyByteBuf buf) {
        UUID shopId = buf.readUUID();
        int totalDays = buf.readVarInt();
        long earned = buf.readVarLong();
        long paid = buf.readVarLong();
        int keepDays = buf.readVarInt();
        int size = buf.readVarInt();
        List<ShopSale> sales = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            sales.add(new ShopSale(buf.readBoolean(), buf.readUtf(64), ItemStack.OPTIONAL_STREAM_CODEC.decode(buf),
                    buf.readVarLong(), buf.readVarLong(), buf.readVarLong()));
        }
        return new ShopSalesS2CPacket(shopId, totalDays, earned, paid, keepDays, sales);
    }
}
