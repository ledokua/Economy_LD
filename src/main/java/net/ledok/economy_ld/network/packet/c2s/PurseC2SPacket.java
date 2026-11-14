package net.ledok.economy_ld.network.packet.c2s;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/**
 * From the inventory's purse: {@code BALANCE} asks for the wallet balance (the panel just opened), {@code WITHDRAW}
 * pays out exactly {@code counts} coins, one count per {@code ModItems.COINS} entry in that order.
 */
public record PurseC2SPacket(Action action, List<Integer> counts) implements CustomPacketPayload {
    public enum Action { BALANCE, WITHDRAW }

    public static final Type<PurseC2SPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "purse")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, PurseC2SPacket> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeEnum(payload.action);
                buf.writeVarInt(payload.counts.size());
                payload.counts.forEach(buf::writeVarInt);
            },
            buf -> {
                Action action = buf.readEnum(Action.class);
                int size = Math.min(16, buf.readVarInt());
                Integer[] counts = new Integer[size];
                for (int i = 0; i < size; i++) {
                    counts[i] = buf.readVarInt();
                }
                return new PurseC2SPacket(action, List.of(counts));
            }
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
