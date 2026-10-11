package net.ledok.economy_ld.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity;
import net.ledok.economy_ld.util.CoinText;
import net.ledok.economy_ld.util.CurrencyFormatter;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.Locale;

/**
 * Player feedback from the server: toasts through {@link EcoNoticeS2CPacket}, optionally mirrored to chat.
 * All methods must be called on the server main thread.
 * <p>
 * Translatable arguments must be {@link Component}, {@code String}, {@code Number} or {@code Boolean}
 * (anything else fails to encode), so pass values through {@link #money}, {@link #count} and {@link #item}.
 * <p>
 * The keyed overloads build {@code key + ".title"} and {@code key + ".body"}. Keys that lack either one
 * (body variants such as {@code economy_ld.screen.shop.toast.bought}, or body-only keys such as
 * {@code economy_ld.screen.auction.toast.cancel_forbidden.body}) must use the Component overloads.
 */
public final class EcoNotices {
    private EcoNotices() {
    }

    public static void registerPayloadType() {
        PayloadTypeRegistry.playS2C().register(EcoNoticeS2CPacket.TYPE, EcoNoticeS2CPacket.CODEC);
    }

    /** Toast only. A client without the notice channel gets the same text as one chat line instead. */
    public static void toast(ServerPlayer player, Severity severity, Component title, Component body) {
        if (ServerPlayNetworking.canSend(player, EcoNoticeS2CPacket.TYPE)) {
            ServerPlayNetworking.send(player, new EcoNoticeS2CPacket(severity, title, body));
        } else {
            player.sendSystemMessage(body.getString().isEmpty() ? title : title.copy().append(": ").append(body));
        }
    }

    /** Toast only, with {@code key.title} and {@code key.body} (the body gets {@code bodyArgs}). */
    public static void toast(ServerPlayer player, Severity severity, String key, Object... bodyArgs) {
        toast(player, severity, Component.translatable(key + ".title"), Component.translatable(key + ".body", bodyArgs));
    }

    /**
     * For events the player may miss: the chat line is always sent, the toast when the client can receive
     * it. There is no toast fallback, so the player never gets the chat text twice.
     */
    public static void toastAndChat(ServerPlayer player, Severity severity, Component title, Component body, Component chat) {
        player.sendSystemMessage(chat);
        if (ServerPlayNetworking.canSend(player, EcoNoticeS2CPacket.TYPE)) {
            ServerPlayNetworking.send(player, new EcoNoticeS2CPacket(severity, title, body));
        }
    }

    /** Keyed form of {@link #toastAndChat(ServerPlayer, Severity, Component, Component, Component)}; the chat line is the body. */
    public static void toastAndChat(ServerPlayer player, Severity severity, String key, Object... bodyArgs) {
        Component body = Component.translatable(key + ".body", bodyArgs);
        toastAndChat(player, severity, Component.translatable(key + ".title"), body, body);
    }

    /** Money with the coin glyph, as the screens show it. Command replies use {@link CurrencyFormatter} instead. */
    public static Component money(long amount) {
        return CoinText.amount(amount);
    }

    /** A grouped count, e.g. "1,500". */
    public static Component count(long n) {
        return Component.literal(String.format(Locale.ROOT, "%,d", n));
    }

    /** The stack's name as a Component, so vanilla names resolve in the client's language. */
    public static Component item(ItemStack stack) {
        return stack.getHoverName();
    }

    public static void failed(ServerPlayer player) {
        toast(player, Severity.ERROR, "economy_ld.screen.toast.failed");
    }

    /** Reports items that didn't fit and were dropped at the player's feet; does nothing for 0. */
    public static void droppedItems(ServerPlayer player, long dropped) {
        if (dropped > 0) {
            toast(player, Severity.WARNING, "economy_ld.screen.toast.inventory_full", count(dropped));
        }
    }
}
