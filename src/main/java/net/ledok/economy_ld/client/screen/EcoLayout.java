package net.ledok.economy_ld.client.screen;

import net.ledok.vectorlib.client.canvas.CanvasNode;
import net.ledok.vectorlib.client.canvas.VectorCanvas;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Justify;
import net.ledok.vectorlib.client.canvas.layout.LayoutContainer;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.presentation.Placement;

/**
 * Vanilla-like sizing for the Economy screens, the same approach as Arenas_LD's lobby screens: the
 * canvas fills the window, the panel ("shell") is centered and capped at a design size, so at GUI scale 1
 * on a large monitor it stays a panel instead of a stretched sheet. Below a minimum size the whole canvas
 * scales down instead of letting fixed-width columns slide over each other.
 */
record EcoLayout(int maxW, int maxH, int minW, int minH) {
    private static final int MARGIN = 8;

    /** Placement for {@code init()}: 1:1 when the GUI-scaled window fits the minimum, shrunk to fit otherwise. */
    Placement.Screen placement(int guiW, int guiH) {
        float scale = Math.min(1f, Math.min(guiW / (float) (minW + 2 * MARGIN), guiH / (float) (minH + 2 * MARGIN)));
        return Placement.Screen.center().scale(scale);
    }

    float shellWidth(float canvasW) {
        return Math.max(minW, Math.min(maxW, canvasW - 2 * MARGIN));
    }

    float shellHeight(float canvasH) {
        return Math.max(minH, Math.min(maxH, canvasH - 2 * MARGIN));
    }

    /**
     * Clears the canvas and adds a full-canvas root that centers the returned shell, already sized. The
     * caller gives the shell its background, padding and content, then calls {@link #layout}.
     */
    Flex shell(VectorCanvas canvas) {
        canvas.clear();
        Flex root = canvas.add(Flex.column());
        root.sizing(Sizing.fill(), Sizing.fill());
        root.justify(Justify.CENTER).alignItems(Align.CENTER);
        Flex shell = root.item(Flex.column());
        shell.sizing(Sizing.fixed(shellWidth(canvas.width())), Sizing.fixed(shellHeight(canvas.height())));
        return shell;
    }

    /** Lays the root out over the whole canvas; a root added after the screen's own reflow needs this once. */
    void layout(VectorCanvas canvas) {
        for (CanvasNode child : canvas.children()) {
            if (child instanceof LayoutContainer container) container.layoutIn(canvas.width(), canvas.height());
        }
    }

    /** Follows a window resize without rebuilding, so open dialogs and scroll positions survive. */
    void resize(VectorCanvas canvas, Flex shell) {
        shell.sizing(Sizing.fixed(shellWidth(canvas.width())), Sizing.fixed(shellHeight(canvas.height())));
        layout(canvas);
    }
}
