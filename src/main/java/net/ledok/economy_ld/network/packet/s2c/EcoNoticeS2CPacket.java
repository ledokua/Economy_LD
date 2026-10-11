package net.ledok.economy_ld.network.packet.s2c;

import io.netty.buffer.ByteBuf;
import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * One player-facing notice, shown by the client as a toast. The server picks the translatable keys and
 * arguments, so text resolves in the client's language. {@code body} may be {@link Component#empty()},
 * in which case the toast shows only its title.
 */
public record EcoNoticeS2CPacket(Severity severity, Component title, Component body) implements CustomPacketPayload {
    public static final Type<EcoNoticeS2CPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "notice")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, EcoNoticeS2CPacket> CODEC = StreamCodec.composite(
            Severity.STREAM_CODEC, EcoNoticeS2CPacket::severity,
            ComponentSerialization.TRUSTED_STREAM_CODEC, EcoNoticeS2CPacket::title,
            ComponentSerialization.TRUSTED_STREAM_CODEC, EcoNoticeS2CPacket::body,
            EcoNoticeS2CPacket::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public enum Severity {
        SUCCESS,
        INFO,
        NEUTRAL,
        WARNING,
        ERROR;

        private static final Severity[] VALUES = values();

        /** VarInt id; an unknown id decodes as INFO instead of failing the connection. */
        public static final StreamCodec<ByteBuf, Severity> STREAM_CODEC = ByteBufCodecs.VAR_INT.map(
                i -> i >= 0 && i < VALUES.length ? VALUES[i] : INFO,
                Severity::ordinal
        );
    }
}
