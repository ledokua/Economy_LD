package net.ledok.economy_ld.client.screen;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.ledok.economy_ld.item.CoinItem;
import net.ledok.economy_ld.item.Coins;
import net.ledok.economy_ld.item.ModItems;
import net.ledok.economy_ld.item.MoneyBagItem;
import net.ledok.economy_ld.network.packet.c2s.MoneyBagActionC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.MoneyBagActionC2SPacket.Action;
import net.ledok.economy_ld.util.CoinText;
import net.ledok.vectorlib.client.canvas.Icons;
import net.ledok.vectorlib.client.canvas.ItemStackNode;
import net.ledok.vectorlib.client.canvas.TextNode;
import net.ledok.vectorlib.client.canvas.Theme;
import net.ledok.vectorlib.client.canvas.VectorCanvas;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.canvas.widget.Button;
import net.ledok.vectorlib.client.canvas.widget.Label;
import net.ledok.vectorlib.client.presentation.CanvasScreen;
import net.ledok.vectorlib.client.presentation.Placement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import java.util.Locale;
import java.util.Map;

/**
 * Opened by right-clicking a money bag: one row per coin tier with buttons to take 1, 10 or a stack, plus
 * Take All and Deposit. Any tier can be taken while the bag's value covers it, so the bag makes change.
 * The screen only reads the bag in the player's hand; every action is a packet the server re-checks.
 * It closes itself once that hand no longer holds a bag (emptied, deposited, or compacted into coins).
 */
public class MoneyBagScreen extends CanvasScreen {
    private static final float W = 300, H = 236, ROW_H = 30;
    private static final EcoLayout LAYOUT = new EcoLayout((int) W, (int) H, (int) W, (int) H);

    private final InteractionHand hand;
    private long shownValue = -1;

    public MoneyBagScreen(InteractionHand hand) {
        super(Component.translatable("economy_ld.screen.bag.title"), VectorCanvas.create(W, H), Placement.Screen.center());
        this.hand = hand;
        canvas.theme(EcoTheme.current());
    }

    @Override
    protected void init() {
        placement(LAYOUT.placement(width, height));
        super.init();
        long value = bagValue();
        if (value >= 0) build(value);
    }

    /** The value of the bag in {@link #hand}, or -1 when that hand holds no bag. */
    private long bagValue() {
        var player = Minecraft.getInstance().player;
        if (player == null) return -1;
        ItemStack stack = player.getItemInHand(hand);
        return stack.getItem() instanceof MoneyBagItem ? MoneyBagItem.value(stack) : -1;
    }

    private void build(long value) {
        shownValue = value;
        canvas.clear();
        Theme t = canvas.theme();
        Flex root = canvas.add(Flex.column().gap(6).padding(Insets.of(12)));
        root.sizing(Sizing.fill(), Sizing.fill());
        root.background(EcoTheme.panel(t));

        Flex head = Flex.row().gap(8).alignItems(Align.CENTER);
        head.sizing(Sizing.fill(), Sizing.content());
        head.item(new ItemStackNode(MoneyBagItem.of(value)));
        Flex title = Flex.column().gap(2);
        title.item(TextNode.of(I18n.get("economy_ld.screen.bag.title")).color(t.ink()));
        title.item(TextNode.of(Component.translatable("economy_ld.screen.bag.holds", CoinText.amount(value)))
                .color(t.inkMid()).scale(0.8f));
        head.item(title);
        head.spacer();
        head.item(Button.icon(24, Icons::close, this::onClose).size(24, 20));
        root.item(head);

        Map<CoinItem, Long> inside = Coins.breakdown(value);
        for (int i = 0; i < ModItems.COINS.size(); i++) {
            root.item(coinRow(t, i, ModItems.COINS.get(i), value, inside.getOrDefault(ModItems.COINS.get(i), 0L)));
        }

        Flex actions = Flex.row().gap(6).alignItems(Align.CENTER);
        actions.sizing(Sizing.fill(), Sizing.content());
        actions.spacer();
        actions.item(Button.of(90, I18n.get("economy_ld.screen.bag.take_all"), () -> send(Action.TAKE_ALL, 0, 0))
                .size(90, 22));
        actions.item(Button.of(90, I18n.get("economy_ld.screen.bag.deposit"), () -> send(Action.DEPOSIT, 0, 0))
                .size(90, 22)).tooltip(Component.translatable("economy_ld.screen.bag.deposit_hint"));
        root.item(actions);

        root.layoutIn(W, H);
    }

    private Flex coinRow(Theme t, int index, CoinItem coin, long value, long inBag) {
        long canTake = value / coin.value();
        Flex row = Flex.row().gap(6).padding(Insets.of(4, 6)).alignItems(Align.CENTER)
                .backgroundFill(index % 2 == 0 ? t.rowA() : t.rowB());
        row.sizing(Sizing.fill(), Sizing.fixed(ROW_H));
        row.item(new ItemStackNode(new ItemStack(coin)));
        Flex text = Flex.column().gap(1);
        text.sizing(Sizing.expand(), Sizing.content());
        ItemStack one = new ItemStack(coin);
        Label name = text.item(Label.of(60, coin.getName(one)).scale(0.9f));
        name.sizing(Sizing.fill(), Sizing.content());
        Label count = text.item(Label.of(60, I18n.get("economy_ld.screen.bag.in_bag",
                String.format(Locale.ROOT, "%,d", inBag))).color(t.inkDim()).scale(0.7f));
        count.sizing(Sizing.fill(), Sizing.content());
        row.item(text);

        int stack = (int) Math.min(CoinItem.MAX_STACK, canTake);
        row.item(takeButton(28, "1", index, 1, canTake >= 1));
        row.item(takeButton(28, "10", index, 10, canTake >= 10));
        row.item(takeButton(46, I18n.get("economy_ld.screen.bag.stack"), index, Math.max(1, stack), canTake >= 1));
        return row;
    }

    private Button takeButton(float width, String label, int coinIndex, int count, boolean enabled) {
        Button b = Button.of(width, label, () -> send(Action.TAKE, coinIndex, count));
        b.size(width, 18);
        b.enabled(enabled);
        return b;
    }

    private void send(Action action, int coinIndex, int count) {
        ClientPlayNetworking.send(new MoneyBagActionC2SPacket(hand, action, coinIndex, count));
    }

    @Override
    public void tick() {
        super.tick();
        long value = bagValue();
        if (value < 0) {
            onClose();
        } else if (value != shownValue) {
            build(value);
        }
    }

    /** The inventory key closes it, like a container screen, whatever that key is bound to. */
    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (super.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }
        if (minecraft != null && minecraft.options.keyInventory.matches(keyCode, scanCode)) {
            onClose();
            return true;
        }
        return false;
    }
}
