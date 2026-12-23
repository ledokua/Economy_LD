package net.ledok.economy_ld.client.compat;

import net.fabricmc.loader.api.FabricLoader;
import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Eden_LD's gear level badge ("Lv. N" in the gear tier's color, suggestion #75) on items in this mod's screens. The
 * level, the tier color, the count rule and the player's on/off setting all stay Eden_LD's. Agreed with Eden_LD:
 * <ol>
 *     <li>its client API {@code net.ledok.eden_ld.api.client.EdenGearLevelBadgeApi.draw(GuiGraphics, ItemStack,
 *     float x, float y, float size)} (Eden_LD 1.3.182+), which positions, scales and flushes the badge itself;</li>
 *     <li>else {@code net.ledok.eden_ld.client.GearLevelBadge.draw(GuiGraphics, Font, ItemStack, int, int)} (since
 *     1.3.134; Eden_LD keeps its name and signature for this call), positioned, scaled and flushed here.</li>
 * </ol>
 * Looked up by name once, only when Eden_LD is loaded, so Economy_LD has no dependency on it. Neither present, or a
 * failure while drawing, means no badge (logged once), never a crash.
 */
public final class GearLevelBadges {

    private static final String API = "net.ledok.eden_ld.api.client.EdenGearLevelBadgeApi";
    private static final String FALLBACK = "net.ledok.eden_ld.client.GearLevelBadge";
    private static boolean looked;
    /** {@code EdenGearLevelBadgeApi.draw(GuiGraphics, ItemStack, float, float, float)}, or null. */
    private static @Nullable MethodHandle api;
    /** {@code GearLevelBadge.draw(GuiGraphics, Font, ItemStack, int, int)}, or null (only looked up without the API). */
    private static @Nullable MethodHandle fallback;

    private GearLevelBadges() {
    }

    /** Whether a badge can be drawn at all (a usable Eden_LD present). Client thread. */
    public static boolean available() {
        if (!looked) {
            looked = true;
            find();
        }
        return api != null || fallback != null;
    }

    /**
     * Draws the badge over an item icon whose top-left corner is at {@code (x, y)} in the current pose and that is
     * {@code size} wide, and flushes it so later layers (popups, tooltips) cover it. Render thread.
     */
    public static void draw(GuiGraphics graphics, Font font, ItemStack stack, float x, float y, float size) {
        if (!available()) {
            return;
        }
        try {
            if (api != null) {
                api.invokeExact(graphics, stack, x, y, size);
                return;
            }
            MethodHandle handle = fallback;
            graphics.pose().pushPose();
            try {
                graphics.pose().translate(x, y, 0);
                float scale = size / 16f;
                if (scale != 1) {
                    graphics.pose().scale(scale, scale, 1);
                }
                handle.invokeExact(graphics, font, stack, 0, 0);
            } finally {
                graphics.pose().popPose();
            }
            // The fallback puts the badge into the screen's text batch without a flush.
            graphics.flush();
        } catch (Throwable t) {
            api = null; // stop trying; one log line
            fallback = null;
            EconomyLdMod.LOGGER.warn("Eden_LD's gear level badge failed; it is turned off in Economy_LD screens", t);
        }
    }

    private static void find() {
        if (!FabricLoader.getInstance().isModLoaded("eden_ld")) {
            return;
        }
        ClassLoader loader = GearLevelBadges.class.getClassLoader();
        try {
            api = MethodHandles.publicLookup().findStatic(Class.forName(API, true, loader), "draw",
                    MethodType.methodType(void.class, GuiGraphics.class, ItemStack.class,
                            float.class, float.class, float.class));
            return;
        } catch (ReflectiveOperationException | LinkageError e) {
            // Eden_LD older than 1.3.182: the fallback below.
        }
        try {
            fallback = MethodHandles.publicLookup().findStatic(Class.forName(FALLBACK, true, loader), "draw",
                    MethodType.methodType(void.class, GuiGraphics.class, Font.class, ItemStack.class,
                            int.class, int.class));
        } catch (ReflectiveOperationException | LinkageError e) {
            EconomyLdMod.LOGGER.info("Eden_LD is loaded but has no gear level badge Economy_LD can call (needs "
                    + "1.3.134+; {}); shop and auction items show no level", e.toString());
        }
    }
}
