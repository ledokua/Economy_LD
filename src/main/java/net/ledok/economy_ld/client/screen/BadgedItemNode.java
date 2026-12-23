package net.ledok.economy_ld.client.screen;

import com.mojang.blaze3d.vertex.PoseStack;
import net.ledok.economy_ld.client.compat.GearLevelBadges;
import net.ledok.vectorlib.client.canvas.CanvasRenderContext;
import net.ledok.vectorlib.client.canvas.ItemStackNode;
import net.ledok.vectorlib.client.canvas.Rect;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;

/**
 * An {@link ItemStackNode} that also shows Eden_LD's gear level badge (suggestion #75; {@link GearLevelBadges}) in
 * the bottom-left corner, as Eden_LD draws it in container slots. Without Eden_LD it is a plain item node.
 * Placed with {@link #placed} (a transform), since ItemStackNode's own position fields are private.
 */
public class BadgedItemNode extends ItemStackNode {

    public BadgedItemNode(ItemStack stack) {
        super(stack);
    }

    /** A 16×16 badged item at {@code (x, y)}. */
    public static BadgedItemNode placed(ItemStack stack, float x, float y) {
        BadgedItemNode node = new BadgedItemNode(stack);
        node.at(x, y);
        return node;
    }

    @Override
    protected void draw(CanvasRenderContext ctx) {
        super.draw(ctx);
        GuiGraphics graphics = ctx.graphics();
        ItemStack stack = stack();
        if (graphics == null || stack.isEmpty() || !GearLevelBadges.available()) {
            return;
        }
        Rect cell = bounds();
        PoseStack pose = ctx.pose();
        pose.pushPose();
        // A depth step past the item's own (vanilla adds its +150/+200 item depths, and the badge its +180, on top).
        pose.translate(0, 0, ctx.nextZ());
        // Positioned and scaled to the item's cell, and flushed, by GearLevelBadges / Eden_LD.
        GearLevelBadges.draw(graphics, ctx.font(), stack, cell.x(), cell.y(), cell.width());
        pose.popPose();
    }
}
