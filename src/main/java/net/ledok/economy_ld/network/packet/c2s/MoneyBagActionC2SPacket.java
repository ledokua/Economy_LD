package net.ledok.economy_ld.network.packet.c2s;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;

/**
 * From the money bag screen, acting on the bag in {@code hand}: take {@code count} coins of the tier at
 * {@code coinIndex} (an index into {@code ModItems.COINS}), take everything, or deposit the bag.
 */
public record MoneyBagActionC2SPacket(InteractionHand hand, Action action, int coinIndex, int count)
        implements CustomPacketPayload {
    public enum Action { TAKE, TAKE_ALL, DEPOSIT }

    public static final Type<MoneyBagActionC2SPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "money_bag_action")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, MoneyBagActionC2SPacket> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeEnum(payload.hand);
                buf.writeEnum(payload.action);
                buf.writeVarInt(payload.coinIndex);
                buf.writeVarInt(payload.count);
            },
            buf -> new MoneyBagActionC2SPacket(buf.readEnum(InteractionHand.class), buf.readEnum(Action.class),
                    buf.readVarInt(), buf.readVarInt())
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
