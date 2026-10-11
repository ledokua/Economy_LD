package net.ledok.economy_ld.util;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;

import java.util.Locale;

/**
 * Money as text with the gold coin drawn inline, through the {@code economy_ld:coin} bitmap font. Used
 * wherever the client renders an amount (screens, coin tooltips, client-side toasts); chat and command
 * replies keep {@link CurrencyFormatter}'s configured symbol.
 */
public final class CoinText {
    private static final ResourceLocation FONT = ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID, "coin");

    private CoinText() {
    }

    /** The coin glyph alone. White, because font glyphs are tinted by the text color. */
    public static MutableComponent icon() {
        return Component.literal("").withStyle(style -> style.withFont(FONT).withColor(0xFFFFFF));
    }

    /** "1,250 ●" — a grouped amount followed by the coin. The number takes the surrounding text color. */
    public static MutableComponent amount(long amount) {
        return Component.literal(String.format(Locale.ROOT, "%,d ", amount)).append(icon());
    }
}
