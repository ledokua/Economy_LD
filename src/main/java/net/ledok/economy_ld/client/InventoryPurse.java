package net.ledok.economy_ld.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.ledok.economy_ld.item.CoinItem;
import net.ledok.economy_ld.item.ModItems;
import net.ledok.economy_ld.network.packet.c2s.PurseC2SPacket;
import net.ledok.economy_ld.network.packet.s2c.WalletBalanceS2CPacket;
import net.ledok.economy_ld.util.CoinText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The purse in the survival inventory, like Numismatic Overhaul's: a money bag button at the top right of the
 * inventory opens a panel beside it with the wallet balance and one row per coin. ▲ / ▼ (Shift: by 10, or the mouse
 * wheel over the row) pick how many of each coin to take; clicking a coin fills its row with as many as the balance
 * pays for, up to a stack, and right-clicking it clears the row. Withdraw pays out exactly those coins. The server
 * checks everything again ({@code CoinNetworking}); the balance comes from it on opening and after every coin move.
 */
public final class InventoryPurse {
    private static final int W = 84;
    private static final int PAD = 5;
    private static final int ROW_H = 20;
    private static final int BUTTON_H = 14;
    private static final int H = PAD + 11 + ModItems.COINS.size() * ROW_H + 3 + BUTTON_H + PAD;
    private static final int MAX_PER_COIN = CoinItem.MAX_STACK * 36;

    /** Whether the panel is open; it stays open across inventory openings in one session. */
    private static boolean open;
    /** The wallet balance from the server; -1 until it has answered. */
    private static long balance = -1;
    /** How many of each coin ({@code ModItems.COINS} order) the player picked. */
    private static final int[] COUNTS = new int[ModItems.COINS.size()];

    private InventoryPurse() {
    }

    public static void register() {
        ClientPlayNetworking.registerGlobalReceiver(WalletBalanceS2CPacket.TYPE, (payload, context) -> {
            balance = payload.balance();
            clampToBalance();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            // The next server starts with the panel closed, like a fresh session.
            open = false;
            balance = -1;
            java.util.Arrays.fill(COUNTS, 0);
        });
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            // Only where the server runs Economy_LD with a purse.
            if (screen instanceof InventoryScreen inventory && ClientPlayNetworking.canSend(PurseC2SPacket.TYPE)) {
                Panel panel = new Panel(inventory);
                Screens.getButtons(screen).add(new ToggleButton(inventory));
                // The panel is drawn after the whole screen (over the recipe book, when a narrow window puts it there)
                // and takes its clicks and scrolls before the screen does.
                ScreenEvents.afterRender(screen).register((s, graphics, mouseX, mouseY, delta) -> {
                    if (open) {
                        panel.draw(graphics, mouseX, mouseY);
                    }
                });
                net.ledok.economy_ld.util.ClickGuard guard = new net.ledok.economy_ld.util.ClickGuard();
                ScreenMouseEvents.allowMouseClick(screen).register((s, mouseX, mouseY, button) ->
                        guard.press(button, open && panel.mouseClicked(mouseX, mouseY, button)));
                ScreenMouseEvents.allowMouseRelease(screen).register((s, mouseX, mouseY, button) -> guard.release(button));
                ScreenMouseEvents.allowMouseScroll(screen).register((s, mouseX, mouseY, scrollX, scrollY) ->
                        !(open && panel.mouseScrolled(mouseX, mouseY, scrollX, scrollY)));
                if (open) {
                    requestBalance();
                }
            }
        });
    }

    private static int panelX(InventoryScreen screen) {
        int x = screen.leftPos + screen.imageWidth + 2;
        return x + W > screen.width - 2 ? Math.max(2, screen.width - W - 2) : x;
    }

    /**
     * The area EMI's item list must leave free for the open panel, as {x, y, width, height} in screen pixels, or null
     * while it is closed (or the server has no purse); see {@code compat.EconomyEmiPlugin}. It is the panel's whole
     * column, top to bottom of the screen, not just the panel: EMI shrinks its list along the area's longer side, so a
     * full-height column keeps the list's full height beside the panel instead of squeezing it into the strip above.
     */
    public static int[] emiExclusion(InventoryScreen screen) {
        if (!open || !ClientPlayNetworking.canSend(PurseC2SPacket.TYPE)) {
            return null;
        }
        return new int[]{panelX(screen), 0, W, screen.height};
    }

    private static void requestBalance() {
        ClientPlayNetworking.send(new PurseC2SPacket(PurseC2SPacket.Action.BALANCE, List.of()));
    }

    private static long total() {
        long total = 0;
        for (int i = 0; i < COUNTS.length; i++) {
            total += ModItems.COINS.get(i).value() * COUNTS[i];
        }
        return total;
    }

    /** Most of coin {@code i} the row may hold with the other rows as they are. */
    private static int maxFor(int i) {
        if (balance < 0) {
            return MAX_PER_COIN;
        }
        long value = ModItems.COINS.get(i).value();
        long others = total() - value * COUNTS[i];
        return (int) Math.max(0, Math.min(MAX_PER_COIN, (balance - others) / value));
    }

    /** A balance that went down (spent elsewhere) shrinks the picked coins to fit, smallest coins first. */
    private static void clampToBalance() {
        if (balance < 0) {
            return;
        }
        for (int i = COUNTS.length - 1; i >= 0 && total() > balance; i--) {
            COUNTS[i] = Math.min(COUNTS[i], maxFor(i));
        }
    }

    private static void setCount(int i, int count) {
        int clamped = Math.max(0, Math.min(maxFor(i), count));
        if (clamped != COUNTS[i]) {
            COUNTS[i] = clamped;
            Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.CHAIN_PLACE, 1.6f, 0.4f));
        }
    }

    private static int step() {
        return Screen.hasShiftDown() ? 10 : 1;
    }

    private static void withdraw() {
        if (total() <= 0 || balance >= 0 && total() > balance) {
            return;
        }
        List<Integer> counts = new ArrayList<>();
        for (int count : COUNTS) {
            counts.add(count);
        }
        ClientPlayNetworking.send(new PurseC2SPacket(PurseC2SPacket.Action.WITHDRAW, counts));
        java.util.Arrays.fill(COUNTS, 0);
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1f));
    }

    // ---------------------------------------------------------------- the money bag button

    /** The money bag at the inventory's top right corner, above the crafting result; opens and closes the panel. */
    private static final class ToggleButton extends AbstractWidget {
        private static final ItemStack ICON = new ItemStack(ModItems.MONEY_BAG);
        private final InventoryScreen screen;

        ToggleButton(InventoryScreen screen) {
            super(0, 0, 16, 16, Component.translatable("economy_ld.purse.title"));
            this.screen = screen;
            setTooltip(Tooltip.create(Component.translatable("economy_ld.purse.toggle")));
            place();
        }

        /** Follows the panel, which a recipe book opening beside it moves. */
        private void place() {
            setPosition(screen.leftPos + screen.imageWidth - 21, screen.topPos + 5);
        }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            place();
            if (isHovered() || open) {
                graphics.fill(getX() - 1, getY() - 1, getX() + 17, getY() + 17, 0x40FFFFFF);
            }
            graphics.renderItem(ICON, getX(), getY());
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            open = !open;
            if (open) {
                requestBalance();
            }
            Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1f));
        }

        @Override
        public void playDownSound(net.minecraft.client.sounds.SoundManager handler) {
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    // ---------------------------------------------------------------- the panel

    /**
     * The panel beside the inventory: balance, one row per coin, Withdraw. Not one of the screen's widgets: it is
     * drawn after the screen and hit-tested by the screen's mouse hooks, so nothing (the recipe book) covers it.
     */
    private static final class Panel extends AbstractWidget {
        private static final int ARROW_W = 12;
        private static final int ARROW_H = 8;
        private static final Component WITHDRAW_LABEL = Component.translatable("economy_ld.purse.withdraw");
        private static final Component PICK_TIP = Component.translatable("economy_ld.purse.pick_tip");
        private static final Component LOADING = Component.literal("…");
        private final InventoryScreen screen;

        // What the draw shows, rebuilt only when the balance, a count or the language changes (not every frame).
        private long shownBalance = Long.MIN_VALUE;
        private String shownLanguage;
        private Component balanceText;
        private int balanceWidth;
        private final int[] shownCounts = new int[COUNTS.length];
        private final ItemStack[] rowStacks = new ItemStack[COUNTS.length];
        private final String[] rowCounts = new String[COUNTS.length];
        private final Component[] rowTips = new Component[COUNTS.length];
        private long shownTotal = -1;
        private Component withdrawTip;
        {
            java.util.Arrays.fill(shownCounts, -1);
        }

        /** Refreshes the cached texts and stacks that changed since the last draw. */
        private void refreshCache(Font font) {
            String language = Minecraft.getInstance().getLanguageManager().getSelected();
            if (balance != shownBalance || !language.equals(shownLanguage)) {
                shownBalance = balance;
                shownLanguage = language;
                balanceText = balance < 0 ? LOADING : CoinText.amount(balance);
                balanceWidth = font.width(balanceText);
            }
            for (int i = 0; i < COUNTS.length; i++) {
                if (COUNTS[i] != shownCounts[i]) {
                    shownCounts[i] = COUNTS[i];
                    CoinItem coin = ModItems.COINS.get(i);
                    rowStacks[i] = new ItemStack(coin, Math.max(1, Math.min(CoinItem.MAX_STACK, COUNTS[i])));
                    rowCounts[i] = String.format(Locale.ROOT, "×%,d", COUNTS[i]);
                }
                if (rowTips[i] == null) {
                    CoinItem coin = ModItems.COINS.get(i);
                    rowTips[i] = Component.translatable("economy_ld.purse.row", coin.getName(new ItemStack(coin)),
                            CoinText.amount(coin.value()));
                }
            }
            long total = total();
            if (total != shownTotal) {
                shownTotal = total;
                withdrawTip = total > 0 ? Component.translatable("economy_ld.purse.withdraw_tip", CoinText.amount(total)) : PICK_TIP;
            }
        }

        Panel(InventoryScreen screen) {
            super(0, 0, W, H, Component.translatable("economy_ld.purse.title"));
            this.screen = screen;
            place();
        }

        /** Right of the inventory; a window too narrow for that gets it over the inventory's right edge. */
        void place() {
            setPosition(panelX(screen), screen.topPos + 4);
        }

        void draw(GuiGraphics g, int mouseX, int mouseY) {
            place();
            g.pose().pushPose();
            g.pose().translate(0, 0, 300);
            renderWidget(g, mouseX, mouseY, 0);
            g.pose().popPose();
            if (tooltip != null) {
                g.renderTooltip(Minecraft.getInstance().font, Minecraft.getInstance().font.split(tooltip, 200),
                        mouseX, mouseY);
            }
        }

        /** The tooltip for the part under the mouse, set by the last draw. */
        private Component tooltip;

        /** Coin {@code i}'s row: bronze at the top, emerald at the bottom ({@code ModItems.COINS} runs high to low). */
        private int rowY(int i) {
            return getY() + PAD + 11 + (COUNTS.length - 1 - i) * ROW_H;
        }

        private int arrowX() {
            return getX() + W - PAD - ARROW_W;
        }

        private int buttonY() {
            return getY() + PAD + 11 + COUNTS.length * ROW_H + 3;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            Font font = Minecraft.getInstance().font;
            int x = getX(), y = getY();
            // The inventory's own look: light gray with a bevel and a dark outline.
            g.fill(x, y, x + W, y + H, 0xFF000000);
            g.fill(x + 1, y + 1, x + W - 1, y + H - 1, 0xFFC6C6C6);
            g.fill(x + 1, y + 1, x + W - 2, y + 2, 0xFFFFFFFF);
            g.fill(x + 1, y + 1, x + 2, y + H - 2, 0xFFFFFFFF);
            g.fill(x + 2, y + H - 2, x + W - 1, y + H - 1, 0xFF555555);
            g.fill(x + W - 2, y + 2, x + W - 1, y + H - 1, 0xFF555555);

            refreshCache(font);
            int bw = balanceWidth;
            float scale = bw > W - 2 * PAD ? (W - 2f * PAD) / bw : 1f;
            g.pose().pushPose();
            g.pose().translate(x + W / 2f - bw * scale / 2f, y + PAD, 0);
            g.pose().scale(scale, scale, 1);
            g.drawString(font, balanceText, 0, 0, 0xFF404040, false);
            g.pose().popPose();

            tooltip = null;
            for (int i = 0; i < COUNTS.length; i++) {
                int ry = rowY(i);
                g.renderItem(rowStacks[i], x + PAD, ry + 1);
                g.drawString(font, rowCounts[i], x + PAD + 20, ry + 5, COUNTS[i] > 0 ? 0xFF202020 : 0xFF8B8B8B, false);
                boolean upOn = COUNTS[i] < maxFor(i);
                boolean downOn = COUNTS[i] > 0;
                drawArrow(g, font, arrowX(), ry + 1, true, upOn, isOver(mouseX, mouseY, arrowX(), ry + 1, ARROW_W, ARROW_H));
                drawArrow(g, font, arrowX(), ry + 1 + ARROW_H + 1, false, downOn,
                        isOver(mouseX, mouseY, arrowX(), ry + 1 + ARROW_H + 1, ARROW_W, ARROW_H));
                if (isOver(mouseX, mouseY, x + PAD, ry, W - 2 * PAD - ARROW_W, ROW_H)) {
                    tooltip = rowTips[i];
                }
            }

            long total = shownTotal;
            boolean canWithdraw = total > 0 && (balance < 0 || total <= balance);
            int by = buttonY();
            boolean hover = isOver(mouseX, mouseY, x + PAD, by, W - 2 * PAD, BUTTON_H);
            int fill = !canWithdraw ? 0xFF6E6E6E : hover ? 0xFF3C63F0 : 0xFF2B4FD8;
            g.fill(x + PAD, by, x + W - PAD, by + BUTTON_H, 0xFF101A40);
            g.fill(x + PAD + 1, by + 1, x + W - PAD - 1, by + BUTTON_H - 1, fill);
            Component label = WITHDRAW_LABEL;
            g.drawString(font, label, x + W / 2 - font.width(label) / 2, by + 3, canWithdraw ? 0xFFFFFFFF : 0xFFB0B0B0, true);
            if (hover) {
                tooltip = withdrawTip;
            }
        }

        private static void drawArrow(GuiGraphics g, Font font, int ax, int ay, boolean up, boolean enabled, boolean hover) {
            int fill = !enabled ? 0xFF8A6A4A : hover ? 0xFFE09A4A : 0xFFC07A30;
            g.fill(ax, ay, ax + ARROW_W, ay + ARROW_H, 0xFF5A3410);
            g.fill(ax + 1, ay + 1, ax + ARROW_W - 1, ay + ARROW_H - 1, fill);
            // A small triangle, drawn row by row so it stays crisp.
            int cx = ax + ARROW_W / 2;
            for (int r = 0; r < 3; r++) {
                int half = up ? r : 2 - r;
                g.fill(cx - half - 1, ay + 2 + r, cx + half + 1, ay + 3 + r, enabled ? 0xFFFFFFFF : 0xFFC8B8A8);
            }
        }

        private static boolean isOver(double mx, double my, int x, int y, int w, int h) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }

        @Override
        public boolean mouseClicked(double mx, double my, int button) {
            place();
            if (!isOver(mx, my, getX(), getY(), W, H) || button != 0 && button != 1) {
                return false;
            }
            for (int i = 0; i < COUNTS.length; i++) {
                int ry = rowY(i);
                if (isOver(mx, my, arrowX(), ry + 1, ARROW_W, ARROW_H)) {
                    setCount(i, COUNTS[i] + step());
                    return true;
                }
                if (isOver(mx, my, arrowX(), ry + 1 + ARROW_H + 1, ARROW_W, ARROW_H)) {
                    setCount(i, COUNTS[i] - step());
                    return true;
                }
                if (isOver(mx, my, getX() + PAD, ry, W - 2 * PAD - ARROW_W, ROW_H)) {
                    setCount(i, button == 1 ? 0 : Math.min(CoinItem.MAX_STACK, maxFor(i)));
                    return true;
                }
            }
            if (button == 0 && isOver(mx, my, getX() + PAD, buttonY(), W - 2 * PAD, BUTTON_H)) {
                withdraw();
            }
            // Clicks anywhere on the panel stay here, so they never drop the carried item.
            return true;
        }

        @Override
        public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
            place();
            if (!isOver(mx, my, getX(), getY(), W, H) || scrollY == 0) {
                return false;
            }
            for (int i = 0; i < COUNTS.length; i++) {
                if (isOver(mx, my, getX(), rowY(i), W, ROW_H)) {
                    setCount(i, COUNTS[i] + (scrollY > 0 ? step() : -step()));
                    return true;
                }
            }
            return true;
        }

        @Override
        public void playDownSound(net.minecraft.client.sounds.SoundManager handler) {
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }
}
