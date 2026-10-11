package net.ledok.economy_ld.network.packet.c2s;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** From the inbox's wallet bar: take {@code amount} out as coins, or deposit every coin carried. */
public record WalletActionC2SPacket(Action action, long amount) implements CustomPacketPayload {
    public enum Action { WITHDRAW, DEPOSIT_ALL }

    public static final Type<WalletActionC2SPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "wallet_action")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, WalletActionC2SPacket> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeEnum(payload.action);
                buf.writeLong(payload.amount);
            },
            buf -> new WalletActionC2SPacket(buf.readEnum(Action.class), buf.readLong())
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
