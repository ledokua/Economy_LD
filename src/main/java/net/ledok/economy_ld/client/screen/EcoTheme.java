package net.ledok.economy_ld.client.screen;

import net.ledok.economy_ld.client.EcoClientConfig;
import net.ledok.vectorlib.client.canvas.CanvasNode;
import net.ledok.vectorlib.client.canvas.NineSlicePanel;
import net.ledok.vectorlib.client.canvas.Rect;
import net.ledok.vectorlib.client.canvas.Shapes;
import net.ledok.vectorlib.client.canvas.Theme;
import net.ledok.vectorlib.client.canvas.widget.WidgetStyle;
import net.minecraft.resources.ResourceLocation;

import java.util.function.Function;

/**
 * Economy's primary look: the parchment theme from NPCs_LD's dialog styles, adapted to app screens.
 * Textures are bundled in this mod ({@code assets/economy_ld/textures/gui/parchment/}, copied from
 * NPCs_LD so there is no asset dependency); the palette matches the dialog style's inks
 * (dark browns on paper). The gear button toggles parchment ↔ vanilla, and the choice is saved in the
 * client config, so every screen opens on it, after a restart too.
 */
final class EcoTheme {
    private EcoTheme() {}

    private static ResourceLocation tex(String name) {
        return ResourceLocation.fromNamespaceAndPath("economy_ld", "textures/gui/parchment/" + name + ".png");
    }

    private static WidgetStyle.Skin.NineSlice button(String name) {
        return new WidgetStyle.Skin.NineSlice(tex(name), 32, 16, 4);
    }

    static final WidgetStyle PARCHMENT_WIDGETS = new WidgetStyle(
            button("button_normal"), button("button_hover"), button("button_hover"), button("button_disabled"),
            new WidgetStyle.Skin.Flat(0x2E2B1B0E, 0xFF5A4632, 1, 2),
            new WidgetStyle.Skin.Flat(0x2E2B1B0E, 0xFF7A4A1E, 1, 2),
            new WidgetStyle.Skin.NineSlice(tex("panel"), 48, 48, 8),
            0xFF3B2612, 0xFF000000, 0xFF7A7060, 0xFF8A7A60, 0xFF7A4A1E, 0x557A4A1E,
            20, 20, 4, false);

    static final Theme PARCHMENT = new Theme(
            0xFFF3EAD3, 0xFFE9DDBF, 0xFF5A4632,
            0xFF2B1B0E, 0xFF4A2E16, 0xFF8A7A60,
            0xFF7A4A1E, 0xFF3E6B2F, 0xFF9A6A10, 0xFF8B2F23,
            0x00000000, 0x1A5A4632, 0x88000000,
            PARCHMENT_WIDGETS);

    /** The theme every Economy screen opens on: the player's saved choice (parchment unless changed). */
    static Theme current() {
        return EcoClientConfig.get().darkTheme() ? Theme.VANILLA : PARCHMENT;
    }

    /** The gear button: switch between parchment and vanilla, remember it, and return the new theme. */
    static Theme toggle(Theme from) {
        boolean dark = from == PARCHMENT;
        EcoClientConfig.get().darkTheme(dark);
        return dark ? Theme.VANILLA : PARCHMENT;
    }

    /** Root/dialog panel: the tiled parchment nine-slice on parchment, a flat rounded card otherwise. */
    static Function<Rect, CanvasNode> panel(Theme t) {
        if (t == PARCHMENT) {
            return r -> NineSlicePanel.of(tex("panel"), 48, 48)
                    .insets(8).centerMode(NineSlicePanel.Mode.TILE)
                    .bounds(0, 0, r.width(), r.height());
        }
        return r -> Shapes.roundRect(0, 0, r.width(), r.height(), 3)
                .fill(t.surface() | 0xFF000000).stroke(t.hairline(), 1);
    }
}
