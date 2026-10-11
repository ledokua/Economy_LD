package net.ledok.economy_ld.client.screen;

import net.ledok.vectorlib.client.canvas.TextNode;
import net.ledok.vectorlib.client.canvas.widget.Widget;

import java.util.function.LongFunction;

/**
 * A table cell that counts down to {@code expiresAt} on its own: it rebuilds only when the formatted text
 * changes, so the rest of the row (and any button in it) is never rebuilt by the clock.
 */
final class CountdownCell extends Widget {
    private final long expiresAt;
    private final String expiredKey;
    private final LongFunction<Integer> colorForRemaining;

    CountdownCell(float width, float height, long expiresAt, String expiredKey, LongFunction<Integer> colorForRemaining) {
        super(width, height);
        this.expiresAt = expiresAt;
        this.expiredKey = expiredKey;
        this.colorForRemaining = colorForRemaining;
        bind(this::text);
    }

    private long remaining() {
        return expiresAt - System.currentTimeMillis() / 1000L;
    }

    private String text() {
        return EcoWidgets.formatTime(remaining(), expiredKey);
    }

    @Override
    protected void rebuild() {
        add(TextNode.of(text()).color(colorForRemaining.apply(remaining())).scale(0.95f)
                .align(TextNode.Align.CENTER).at(width / 2, (height - 8) / 2));
    }
}
