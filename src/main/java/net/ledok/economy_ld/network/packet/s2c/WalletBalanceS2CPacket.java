package net.ledok.economy_ld.network.packet.s2c;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** The player's wallet balance, for the inventory's purse: on request, and after every coin deposit or withdrawal. */
public record WalletBalanceS2CPacket(long balance) implements CustomPacketPayload {
    public static final Type<WalletBalanceS2CPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "wallet_balance")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, WalletBalanceS2CPacket> CODEC =
            ByteBufCodecs.VAR_LONG.map(WalletBalanceS2CPacket::new, WalletBalanceS2CPacket::balance).cast();

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
