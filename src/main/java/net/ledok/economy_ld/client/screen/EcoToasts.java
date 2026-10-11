package net.ledok.economy_ld.client.screen;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity;
import net.ledok.vectorlib.client.ClientEvents;
import net.ledok.vectorlib.client.canvas.CanvasGroup;
import net.ledok.vectorlib.client.canvas.CanvasNode;
import net.ledok.vectorlib.client.canvas.Icons;
import net.ledok.vectorlib.client.canvas.Rect;
import net.ledok.vectorlib.client.canvas.Shapes;
import net.ledok.vectorlib.client.canvas.TextNode;
import net.ledok.vectorlib.client.canvas.Theme;
import net.ledok.vectorlib.client.canvas.VectorCanvas;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.canvas.widget.Toast;
import net.ledok.vectorlib.client.presentation.CanvasOverlay;
import net.ledok.vectorlib.client.presentation.CanvasScreen;
import net.ledok.vectorlib.client.presentation.Placement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Economy's only toast surface: one HUD overlay canvas that shows every {@link EcoNoticeS2CPacket} (plus the
 * few client-side validation messages), over any open screen or on the HUD. Screens never make toasts
 * themselves, so each result shows exactly once and outlives closing or replacing the screen.
 * <ul>
 *   <li>Notices queue FIFO; one identical to a visible or queued notice merges into "×N" instead.</li>
 *   <li>Every toast is {@link #MAX_W} wide and grows taller for longer text; it stacks bottom-right,
 *       lifted above the hunger and air rows. Opening a screen changes neither the place nor the width, only
 *       whether the toasts draw over it, so a toast never jumps or reflows.</li>
 *   <li>Each toast has a close button; it is clickable whenever the cursor is free (any screen the toasts are
 *       visible on) through {@link #onScreenClick}, since overlays themselves never receive input.</li>
 *   <li>The stack is capped by the height its placement may use, and at {@link #MAX_VISIBLE} toasts.</li>
 *   <li>While the pause menu (or anything opened from it) or a loading screen is up, new notices wait, and
 *       barely-seen toasts are queued again, because toast deadlines run on wall-clock time.</li>
 * </ul>
 * All state is render-thread only; {@link #clear} marshals itself there.
 */
public final class EcoToasts {
    private EcoToasts() {}

    private static final int EDGE = 16;
    /** {@link Toast#restack}'s inset from the canvas corner (private in VectorLib). */
    private static final int TOAST_MARGIN = 8;
    /** {@link Toast#restack}'s gap between stacked toasts. */
    private static final int SPACING = 4;
    /** Half the old width: long messages wrap onto more lines and the toast grows taller instead. */
    private static final float MAX_W = 160;
    /** Lifted stack: toast bottoms this far above the window bottom, clear of the hunger, air and mount rows. */
    private static final int STATUS_ROWS_TOP = 60;
    private static final int MAX_VISIBLE = 4;
    private static final int MAX_PENDING = 64;
    private static final long SHORT_MS = 4000, LONG_MS = 6000;
    /** A toast shown for less than this when the game pauses is shown again afterwards. */
    private static final long SEEN_MS = 1500;
    /** Added to each toast's own deadline, longer than a tick: the canvas' prune must never run before pump's. */
    private static final long PRUNE_GRACE_MS = 100;

    /** 16 px from the right, bottoms above the hunger, air and mount rows (restack adds its own margin). */
    private static final Placement.Screen LIFTED_PLACEMENT =
            Placement.Screen.bottomRight(0).offset(-(EDGE - TOAST_MARGIN), -(STATUS_ROWS_TOP - TOAST_MARGIN));

    private static final class Pending {
        final Severity severity;
        final Component title, body;
        int count = 1;

        Pending(Severity severity, Component title, Component body) {
            this.severity = severity;
            this.title = title;
            this.body = body;
        }

        boolean same(Pending o) {
            return severity == o.severity && title.equals(o.title) && body.equals(o.body);
        }
    }

    /** A visible toast; theme, width and deadline are kept so it can be rebuilt at another width. */
    private record Live(Pending n, Theme theme, float width, Toast toast, long shownAt, long deadline) {}

    /** The queue head, built once to measure it and reused while it waits for room. */
    private record Built(Pending n, int count, Theme theme, float width, Flex node) {
        boolean matches(Pending p, Theme t, float w) {
            return n == p && count == p.count && theme == t && width == w;
        }
    }

    /** Where toasts go this tick, how wide new ones are, and how much height the stack may use. */
    private record Layout(Placement.Screen placement, float width, float budget) {}

    private static final String CLOSE_ID = "economy_ld_toast_close";
    private static final float CLOSE_SIZE = 10;

    private static final ArrayDeque<Pending> PENDING = new ArrayDeque<>();
    private static final List<Live> LIVE = new ArrayList<>();
    private static @Nullable VectorCanvas canvas;
    private static @Nullable CanvasOverlay.Handle handle;
    private static @Nullable Built candidate;
    private static boolean inPauseChain;

    public static void register() {
        // Fabric already runs play receivers on the render thread.
        ClientPlayNetworking.registerGlobalReceiver(EcoNoticeS2CPacket.TYPE, (payload, context) -> post(payload));
        ClientTickEvents.END_CLIENT_TICK.register(EcoToasts::tick);
        ClientEvents.DISCONNECTED.add(EcoToasts::clear);
    }

    /** Render thread only. */
    public static void post(EcoNoticeS2CPacket notice) {
        post(notice.severity(), notice.title(), notice.body());
    }

    /** Render thread only. An empty {@code body} shows the title alone. */
    public static void post(Severity severity, Component title, Component body) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return; // a receiver task that ran after the disconnect
        Pending n = new Pending(severity, title, body);
        if (!holding(mc)) {
            for (int i = 0; i < LIVE.size(); i++) {
                Live l = LIVE.get(i);
                if (!l.n().same(n)) continue;
                // Rebuilt as the newest toast, with "×N" and a fresh deadline.
                l.toast().removeFromParent();
                LIVE.remove(i);
                l.n().count++;
                showNow(mc, l.n(), layout(mc));
                pump(mc);
                return;
            }
        }
        Pending queued = findPending(n);
        if (queued != null) {
            queued.count++;
        } else {
            if (PENDING.size() >= MAX_PENDING) {
                PENDING.pollFirst();
                EconomyLdMod.LOGGER.debug("Economy toast queue is full; dropped the oldest notice");
            }
            PENDING.addLast(n);
        }
        pump(mc);
    }

    /** Any thread. Disconnect can fire on the network thread, so the work hops to the render thread. */
    public static void clear() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.isSameThread()) clearNow();
        else mc.execute(EcoToasts::clearNow);
    }

    private static void clearNow() {
        PENDING.clear();
        LIVE.clear();
        candidate = null;
        // VectorLib's hideAll doesn't touch the canvas: unexpired toasts would come back next session.
        if (canvas != null) canvas.overlays().clear();
        if (handle != null) handle.hide();
        handle = null;
        inPauseChain = false;
    }

    /** 20 Hz; client ticks keep running while the game is paused. */
    private static void tick(Minecraft mc) {
        if (mc.player == null) {
            if (!PENDING.isEmpty() || !LIVE.isEmpty() || handle != null) clearNow();
            return;
        }
        pump(mc);
    }

    // ---------------------------------------------------------------- queue

    private static void pump(Minecraft mc) {
        long now = System.currentTimeMillis();
        LIVE.removeIf(l -> {
            if (l.toast().parent() != null && now < l.deadline()) return false;
            l.toast().removeFromParent(); // the canvas prunes expired toasts only when it draws
            return true;
        });

        Layout lay = layout(mc);
        if (holding(mc)) {
            // Newest first, each pushed to the front: the barely-seen ones return in their original order.
            for (int i = LIVE.size() - 1; i >= 0; i--) {
                Live l = LIVE.get(i);
                if (now - l.shownAt() >= SEEN_MS) continue;
                l.toast().removeFromParent();
                LIVE.remove(i);
                requeueFront(l.n());
            }
        } else {
            if (LIVE.stream().anyMatch(l -> l.width() != lay.width())) rebuildLive(lay.width(), now);
            float used = 0;
            for (Live l : LIVE) used += height(l.toast()) + SPACING;
            // A narrower rebuild or a smaller budget (effect icons, GUI scale) can push the stack past its room:
            // the newest go back to the queue. Same rule as admission below, so nothing is trimmed and re-shown.
            while (LIVE.size() > 1 && used - SPACING > lay.budget()) {
                Live l = LIVE.remove(LIVE.size() - 1);
                l.toast().removeFromParent();
                used -= height(l.toast()) + SPACING;
                requeueFront(l.n());
            }
            Theme t = themeFor(mc.screen);
            while (!PENDING.isEmpty() && LIVE.size() < MAX_VISIBLE) {
                Pending next = PENDING.peekFirst();
                for (int i = 0; i < LIVE.size(); i++) {
                    Live l = LIVE.get(i);
                    if (!l.n().same(next)) continue;
                    // Queued while holding: merge with the twin that stayed up instead of stacking a second copy.
                    l.toast().removeFromParent();
                    LIVE.remove(i);
                    used -= height(l.toast()) + SPACING;
                    next.count += l.n().count;
                    break;
                }
                float h = height(measure(next, t, lay.width()));
                // The first toast always shows, even in a window too small for it.
                if (!LIVE.isEmpty() && used + h > lay.budget()) break;
                PENDING.pollFirst();
                showNow(mc, next, lay);
                used += h + SPACING;
            }
        }
        sync(lay);
    }

    private static void showNow(Minecraft mc, Pending n, Layout lay) {
        if (canvas == null) canvas = VectorCanvas.create(0, 0);
        Theme t = themeFor(mc.screen);
        Flex node = measure(n, t, lay.width());
        candidate = null;
        long duration = durationFor(n.severity);
        long now = System.currentTimeMillis();
        LIVE.add(new Live(n, t, lay.width(), Toast.show(canvas, node, duration + PRUNE_GRACE_MS), now, now + duration));
    }

    /**
     * A window too narrow for {@link #MAX_W} (high GUI scale) narrows the toasts, so visible ones are rebuilt
     * at the new width when the window or GUI scale changes. Order, theme and deadlines are kept.
     */
    private static void rebuildLive(float width, long now) {
        List<Live> old = new ArrayList<>(LIVE);
        LIVE.clear();
        for (Live l : old) {
            l.toast().removeFromParent();
            long left = l.deadline() - now;
            if (left <= 0) continue;
            Toast toast = Toast.show(canvas, build(l.theme(), l.n(), width), left + PRUNE_GRACE_MS);
            LIVE.add(new Live(l.n(), l.theme(), width, toast, l.shownAt(), l.deadline()));
        }
    }

    /**
     * Applies the tick's placement; hides the overlay while idle and shows it again when needed. The canvas stays
     * 0×0 at the anchor, so restack grows the stack upward from it in every mode.
     */
    private static void sync(Layout lay) {
        if (LIVE.isEmpty()) {
            if (handle != null) handle.hide();
            handle = null;
            return;
        }
        // Showing again also recovers from VectorLib's hideAll on disconnect.
        if (handle == null || !handle.isShown()) {
            handle = CanvasOverlay.show(canvas, lay.placement());
            handle.overScreens(EcoToasts::drawsOverScreen);
        }
        handle.placement(lay.placement());
    }

    private static void requeueFront(Pending n) {
        Pending dup = findPending(n);
        if (dup != null) {
            PENDING.remove(dup);
            n.count += dup.count;
        }
        PENDING.addFirst(n);
    }

    private static @Nullable Pending findPending(Pending n) {
        for (Pending p : PENDING) {
            if (p.same(n)) return p;
        }
        return null;
    }

    private static Flex measure(Pending n, Theme t, float width) {
        Built b = candidate;
        if (b == null || !b.matches(n, t, width)) {
            b = new Built(n, n.count, t, width, build(t, n, width));
            candidate = b;
        }
        return b.node();
    }

    private static float height(CanvasNode node) {
        Rect b = node.bounds();
        return b == null ? 0 : b.height();
    }

    private static long durationFor(Severity severity) {
        return switch (severity) {
            case WARNING, ERROR -> LONG_MS;
            case SUCCESS, INFO, NEUTRAL -> SHORT_MS;
        };
    }

    // ---------------------------------------------------------------- pause and screens

    /** Pause menu chain or terrain loading: new notices wait instead of showing unseen. */
    private static boolean holding(Minecraft mc) {
        Screen s = mc.screen;
        syncPauseLatch(s);
        return inPauseChain || s instanceof ReceivingLevelScreen || s instanceof LevelLoadingScreen;
    }

    /** The overlay's over-screens predicate. */
    private static boolean drawsOverScreen(Screen s) {
        syncPauseLatch(s);
        return !inPauseChain && !(s instanceof ChatScreen);
    }

    /**
     * The NPCs_LD pause latch, made unable to stick. Only a pause screen that shows its menu sets it; screens
     * reached from that menu (options and the like, not distinguishable by class) keep it. Back in game, or on
     * a screen that can't be part of the pause chain, it clears: containers (CanvasHandledScreen included),
     * canvas UIs, death, chat, and the menu-less F3+Esc pause. So a screen swapped in over the chain by the
     * server or a poller can't hold every notice until it closes.
     */
    private static void syncPauseLatch(@Nullable Screen s) {
        if (s == null) {
            inPauseChain = false;
        } else if (s instanceof PauseScreen pause) {
            inPauseChain = pause.showsPauseMenu();
        } else if (s instanceof AbstractContainerScreen<?> || s instanceof CanvasScreen
                || s instanceof DeathScreen || s instanceof ChatScreen) {
            inPauseChain = false;
        }
    }

    /** Economy screens lend their current theme; anywhere else the player's saved theme. */
    private static Theme themeFor(@Nullable Screen s) {
        if (s instanceof ShopScreen shop) return shop.canvas().theme();
        if (s instanceof AuctionScreen auction) return auction.canvas().theme();
        return EcoTheme.current();
    }

    // ---------------------------------------------------------------- placement

    private static Layout layout(Minecraft mc) {
        int w = mc.getWindow().getGuiScaledWidth();
        int h = mc.getWindow().getGuiScaledHeight();
        // Lifted above the status rows so the hotbar stays clear; long chat lines can run under it, which the
        // owner accepted over covering boss bars and the Arenas_LD run timer at the top.
        return new Layout(LIFTED_PLACEMENT, Mth.clamp(w - 2f * EDGE - TOAST_MARGIN, 1, MAX_W),
                h - STATUS_ROWS_TOP - belowEffects(mc));
    }

    /**
     * How far down the lifted stack must stop: below the effect icons (Gui.renderEffects: 24 px, beneficial row
     * at y 1, harmful at 27, +15 in demo), or the plain edge margin without effects.
     */
    private static int belowEffects(Minecraft mc) {
        boolean beneficial = false, harmful = false;
        if (mc.player != null) {
            for (MobEffectInstance effect : mc.player.getActiveEffects()) {
                if (!effect.showIcon()) continue;
                if (effect.getEffect().value().isBeneficial()) beneficial = true;
                else harmful = true;
            }
        }
        if (!beneficial && !harmful) return EDGE;
        int rowTop = (mc.isDemo() ? 16 : 1) + (harmful ? 26 : 0);
        return Math.max(EDGE, rowTop + 24 + 2);
    }

    // ---------------------------------------------------------------- look

    /** The ✕ in a toast's top-right corner; {@link #onScreenClick} finds it by id. */
    private static CanvasNode closeButton(Theme t) {
        CanvasGroup close = new CanvasGroup();
        close.id(CLOSE_ID);
        close.add(Shapes.rect(0, 0, CLOSE_SIZE, CLOSE_SIZE).fill(0x00000000));
        close.add(Icons.close(CLOSE_SIZE - 2, t.inkMid()).at(1, 1));
        return close;
    }

    // ---------------------------------------------------------------- closing

    /**
     * A click on any screen, before the screen sees it. Overlays never receive input, so this is how a toast's
     * ✕ works: only while the cursor is free and the toasts are visible on that screen (drawn over it, or under
     * the transparent chat). Returns true when it closed a toast, and the screen must not get the click.
     */
    public static boolean onScreenClick(Screen screen, double mouseX, double mouseY, int button) {
        if (button != 0 || LIVE.isEmpty() || canvas == null || handle == null || !handle.isShown()) return false;
        if (!drawsOverScreen(screen) && !(screen instanceof ChatScreen)) return false;
        Minecraft mc = Minecraft.getInstance();
        Layout lay = layout(mc);
        float[] origin = lay.placement().resolve(mc.getWindow().getGuiScaledWidth(),
                mc.getWindow().getGuiScaledHeight(), canvas.width(), canvas.height());
        float scale = lay.placement().scale();
        float rx = (float) (mouseX - origin[0]) / scale, ry = (float) (mouseY - origin[1]) / scale;
        for (int i = LIVE.size() - 1; i >= 0; i--) {
            Live l = LIVE.get(i);
            CanvasNode close = l.toast().find(CLOSE_ID);
            if (close == null) continue;
            float[] local = close.rootToLocal(rx, ry);
            // A little slack around the 10-unit box: it is a small target.
            if (local[0] < -2 || local[1] < -2 || local[0] > CLOSE_SIZE + 2 || local[1] > CLOSE_SIZE + 2) continue;
            l.toast().removeFromParent();
            LIVE.remove(i);
            pump(mc);
            return true;
        }
        return false;
    }

    /** The approved toast look, from theme tokens only: panel, severity stripe and title, wrapped body. */
    private static Flex build(Theme t, Pending n, float w) {
        int accent = switch (n.severity) {
            case SUCCESS -> t.success();
            case INFO -> t.accent();
            case NEUTRAL -> t.inkMid();
            case WARNING -> t.warning();
            case ERROR -> t.danger();
        };
        Flex box = Flex.column().gap(4).padding(Insets.of(10, 12, 10, 16)); // top, right, bottom, left
        box.sizing(Sizing.fixed(w), Sizing.content());
        box.background(r -> {
            CanvasGroup bg = new CanvasGroup();
            bg.add(Shapes.rect(0, 0, r.width(), r.height()).fill(t.surface() | 0xE0000000).stroke(t.hairline(), 1));
            bg.add(Shapes.rect(0, 0, 3, r.height()).fill(accent));
            return bg;
        });
        int textW = (int) (w - 28);
        Component title = n.count > 1 ? n.title.copy().append(" ×" + n.count) : n.title;
        Flex head = Flex.row().gap(6);
        head.sizing(Sizing.fill(), Sizing.content());
        TextNode titleNode = TextNode.of(title).color(accent).scale(0.9f).maxWidth((int) (textW - CLOSE_SIZE - 6));
        head.item(titleNode);
        head.spacer();
        head.item(closeButton(t));
        box.item(head);
        if (!n.body.getString().isEmpty()) {
            box.item(TextNode.of(n.body).color(t.inkMid()).scale(0.8f).maxWidth(textW));
        }
        box.layoutIn(-1, -1);
        return box;
    }
}
