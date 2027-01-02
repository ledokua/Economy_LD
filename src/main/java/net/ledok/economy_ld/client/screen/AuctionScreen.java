package net.ledok.economy_ld.client.screen;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.ledok.economy_ld.auction.AuctionRecord;
import net.ledok.economy_ld.network.AuctionNetworking;
import net.ledok.economy_ld.network.packet.c2s.BuyoutAuctionC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.CancelAuctionC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.PlaceAuctionC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.PlaceBidC2SPacket;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket;
import net.ledok.economy_ld.util.CoinText;
import net.ledok.vectorlib.client.canvas.CanvasGroup;
import net.ledok.vectorlib.client.canvas.Icons;
import net.ledok.vectorlib.client.canvas.Shapes;
import net.ledok.vectorlib.client.canvas.TextNode;
import net.ledok.vectorlib.client.canvas.Theme;
import net.ledok.vectorlib.client.canvas.VectorCanvas;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Grid;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Justify;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.canvas.widget.Button;
import net.ledok.vectorlib.client.canvas.widget.Dropdown;
import net.ledok.vectorlib.client.canvas.widget.Label;
import net.ledok.vectorlib.client.canvas.widget.Modal;
import net.ledok.vectorlib.client.canvas.widget.NumberField;
import net.ledok.vectorlib.client.canvas.widget.VirtualList;
import net.ledok.vectorlib.client.canvas.widget.TextField;
import net.ledok.vectorlib.client.canvas.widget.Widget;
import net.ledok.vectorlib.client.canvas.widget.WidgetStyle;
import net.ledok.vectorlib.client.presentation.CanvasScreen;
import net.ledok.vectorlib.client.presentation.Placement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The auction house, laid out like WoW's classic Auction House on VectorLib: item-category sidebar on
 * the left, always-visible search on top, a table of <em>selectable</em> rows (no per-row buttons),
 * a bottom action bar — balance on the left, bid amount + Bid / Buyout / Cancel on the right, acting
 * on the selected row — and the Browse / My bids / My listings tabs along the bottom edge. Same
 * packets and data flow as before; listing an item still goes through the picker → form modals.
 */
public class AuctionScreen extends CanvasScreen {
    private static final float ROW_H = 40, ROW_GAP = 4, HEADER_H = 46, COL_H = 18, ACTION_H = 36, TABS_H = 26, SIDEBAR_W = 100;
    private static final EcoLayout LAYOUT = new EcoLayout(800, 460, 660, 360);
    private static final String TIME_ENDED_KEY = "economy_ld.screen.auction.time.ended";
    /** The server clamps start and buyout prices to this (a compile-time constant, inlined on the client). */
    private static final long MAX_PRICE = AuctionNetworking.MAX_PRICE;

    private static final WidgetStyle BTN_AMBER = flatButton(0xFFB07820, 0xFFF5B042, 0xFFF5C870);
    private static final WidgetStyle BTN_DANGER = flatButton(0xFF9A2A1C, 0xFFB83A2A, 0xFFD04040);
    private static final WidgetStyle BTN_INFO = flatButton(0xFF0D2540, 0xFF142E4E, 0xFF4A90D8);

    private enum Tab { BROWSE, MY_BIDS, MY_LISTINGS }


    private enum SortMode {
        TIME_LEFT, PRICE_ASC, PRICE_DESC, NAME;
        String label() {
            return switch (this) {
                case TIME_LEFT -> I18n.get("economy_ld.screen.auction.sort.time");
                case PRICE_ASC -> I18n.get("economy_ld.screen.auction.sort.price_asc");
                case PRICE_DESC -> I18n.get("economy_ld.screen.auction.sort.price_desc");
                case NAME -> I18n.get("economy_ld.screen.auction.sort.name");
            };
        }
    }

    private Tab activeTab = Tab.BROWSE;
    private ItemCategory activeCat = ItemCategory.ALL;
    private SortMode sortMode = SortMode.TIME_LEFT;
    private String searchQuery = "";

    private int lastSyncVersion = -1;

    private @Nullable UUID selectedId;
    private @Nullable UUID lastBidSeededFor;
    private List<AuctionRecord> lastFiltered = List.of();
    /** Whether the action bar was last updated for a selected auction that had already ended. */
    private boolean actionBarEnded;

    private Flex shell, sidebar, contentArea, tabsRow;
    private Label countLabel, balanceLabel;
    private Button bidButton, buyoutButton, cancelButton;
    private NumberField bidField;
    private @Nullable VirtualList<AuctionRecord> rowList;

    public AuctionScreen() {
        super(Component.translatable("economy_ld.screen.auction.title"),
                VectorCanvas.create(720, 400), Placement.Screen.center());
        canvas.theme(EcoTheme.current());
        fillWindow();
        lastSyncVersion = AuctionClientState.getSyncVersion();
        buildAll();
    }

    @Override
    protected void init() {
        placement(LAYOUT.placement(width, height));
        super.init();
    }

    // ---------------------------------------------------------------- shell

    private void buildAll() {
        canvas.closePopups();
        Theme t = canvas.theme();
        Flex root = shell = LAYOUT.shell(canvas);
        lastBidSeededFor = null; // the bid field is new, so it needs seeding again
        root.padding(Insets.of(8)); // keep content off the panel border art
        root.background(EcoTheme.panel(t));

        root.item(buildHeader(t));

        Flex body = root.item(Flex.row().gap(6).padding(Insets.of(0, 6)));
        body.sizing(Sizing.fill(), Sizing.expand());
        sidebar = body.item(Flex.column().gap(2).padding(Insets.of(4)).backgroundFill(t.surfaceAlt(), t.hairline(), 1));
        sidebar.sizing(Sizing.fixed(SIDEBAR_W), Sizing.fill());
        rebuildSidebar(t);
        Flex main = body.item(Flex.column().gap(4).padding(Insets.of(4)));
        main.sizing(Sizing.expand(), Sizing.fill());
        contentArea = main;

        root.item(buildActionBar(t));
        root.item(buildTabsRow(t));
        LAYOUT.layout(canvas);
        refreshContent();
    }

    private Flex buildHeader(Theme t) {
        Flex header = Flex.row().gap(6).padding(Insets.of(8)).alignItems(Align.CENTER)
                .backgroundFill(t.surfaceAlt(), t.hairline(), 1);
        header.sizing(Sizing.fill(), Sizing.fixed(HEADER_H));

        Flex icon = Flex.row().justify(Justify.CENTER).alignItems(Align.CENTER).backgroundFill(0xFFF5B042);
        icon.sizing(Sizing.fixed(30), Sizing.fixed(30));
        icon.item(Icons.scales(18, 0xFF201210));
        header.item(icon);

        Flex title = Flex.column().gap(2);
        title.item(TextNode.of(I18n.get("economy_ld.screen.auction.title")).color(t.ink()));
        countLabel = title.item(Label.of(60, "").color(t.inkMid()).scale(0.75f));
        countLabel.sizing(Sizing.fill(), Sizing.content());
        header.item(title);

        // WoW-style: the search box is always there — and it soaks up all the leftover header space.
        TextField search = new TextField(140, searchQuery, v -> {
            searchQuery = v;
            refreshContent();
        });
        search.hint(I18n.get("economy_ld.screen.auction.search_hint"));
        search.maxLength(64);
        search.sizing(Sizing.expand(), Sizing.content());
        header.item(search.size(140, 24));

        List<String> sortLabels = new ArrayList<>();
        for (SortMode m : SortMode.values()) sortLabels.add(m.label());
        header.item(Dropdown.of(110, sortLabels, sortMode.label(), v -> {
            for (SortMode m : SortMode.values()) {
                if (m.label().equals(v)) { sortMode = m; break; }
            }
            refreshContent();
        }));
        Button list = Button.of(100,
                I18n.get("economy_ld.screen.auction.list_item"), this::openItemPicker);
        list.size(100, 24).style(BTN_AMBER);
        header.item(list);
        header.item(Button.icon(32, Icons::gear, this::toggleTheme).size(28, 24)).tooltip(Component.translatable("economy_ld.screen.theme_toggle"));
        header.item(Button.icon(32, Icons::close, this::onClose).size(28, 24));
        return header;
    }

    private void rebuildSidebar(Theme t) {
        sidebar.clear();
        for (ItemCategory cat : ItemCategory.values()) {
            Button b = Button.of(90, cat.label(), () -> {
                activeCat = cat;
                rebuildSidebar(canvas.theme());
                refreshContent();
            });
            b.align(TextNode.Align.LEFT).size(90, 15);
            b.sizing(Sizing.fill(), Sizing.content());
            if (cat == activeCat) b.style(BTN_AMBER);
            sidebar.item(b);
        }
    }

    /** WoW's bottom bar: your money on the left; bid amount + the actions for the selected row on the right. */
    private Flex buildActionBar(Theme t) {
        Flex bar = Flex.row().gap(6).padding(Insets.of(6, 8)).alignItems(Align.CENTER)
                .backgroundFill(t.surfaceAlt(), t.hairline(), 1);
        bar.sizing(Sizing.fill(), Sizing.fixed(ACTION_H));
        balanceLabel = bar.item(Label.of(60, "").color(t.accent()).scale(0.85f));
        balanceLabel.sizing(Sizing.expand(), Sizing.content());
        bidField = new NumberField(110, 1, v -> updateBidButton()).range(1, Long.MAX_VALUE);
        bidField.onChange(s -> updateBidButton());
        bar.item(bidField.size(110, 22)).tooltip(Component.literal(I18n.get("economy_ld.screen.auction.dialog.bid.your_bid")));
        bidButton = Button.of(56, I18n.get("economy_ld.screen.auction.btn.bid"), this::bidOnSelected);
        bidButton.size(56, 22);
        bar.item(bidButton);
        buyoutButton = Button.of(72, I18n.get("economy_ld.screen.auction.btn.buy_now"), this::buyoutSelected);
        buyoutButton.size(72, 22);
        bar.item(buyoutButton);
        cancelButton = Button.of(64, I18n.get("economy_ld.screen.auction.btn.cancel"), this::cancelSelected);
        cancelButton.size(64, 22);
        bar.item(cancelButton);
        return bar;
    }

    /** WoW's bottom tabs, plus the pager tucked into the right corner. */
    private Flex buildTabsRow(Theme t) {
        tabsRow = Flex.row().gap(2).padding(Insets.of(2, 6)).alignItems(Align.CENTER);
        tabsRow.sizing(Sizing.fill(), Sizing.fixed(TABS_H));
        rebuildTabs(t);
        return tabsRow;
    }

    private void rebuildTabs(Theme t) {
        tabsRow.clear();
        record TabDef(Tab tab, String key) {}
        for (TabDef d : new TabDef[] {
                new TabDef(Tab.BROWSE, "economy_ld.screen.auction.tab.all"),
                new TabDef(Tab.MY_BIDS, "economy_ld.screen.auction.tab.my_bids"),
                new TabDef(Tab.MY_LISTINGS, "economy_ld.screen.auction.tab.my_listings") }) {
            String label = I18n.get(d.key());
            Button b = Button.of(Minecraft.getInstance().font.width(label) + 16, label, () -> {
                activeTab = d.tab();
                selectedId = null;
                rebuildTabs(canvas.theme());
                refreshContent();
            });
            b.size(Minecraft.getInstance().font.width(label) + 16, 20);
            if (d.tab() == activeTab) b.style(BTN_AMBER);
            tabsRow.item(b);
        }
    }

    // ---------------------------------------------------------------- selectable rows

    /** What a row's look depends on beyond hover: its selection and the Time Left text it shows. */
    private record RowState(boolean selected, String timeLeft) {}

    /** One auction as a selectable row — WoW-style: click to select, act from the bottom bar. */
    private final class AuctionRow extends Widget {
        private final AuctionRecord a;
        private final int index;
        private final @Nullable UUID myUuid;

        AuctionRow(AuctionRecord a, int index, @Nullable UUID myUuid) {
            super(100, ROW_H);
            this.a = a;
            this.index = index;
            this.myUuid = myUuid;
            // Rebuilds on selection changes and whenever the countdown text changes; the Time Left
            // color thresholds sit on those text changes, so the color follows within a second.
            bind(() -> new RowState(a.id().equals(selectedId),
                    EcoWidgets.formatTime(a.expiresAt() - System.currentTimeMillis() / 1000L, TIME_ENDED_KEY)));
        }

        @Override
        protected void rebuild() {
            Theme t = canvas() != null ? canvas().theme() : EcoTheme.PARCHMENT;
            boolean isSelected = a.id().equals(selectedId);
            int bg = isSelected ? (t.accent() & 0x00FFFFFF) | 0x40000000
                    : hovered ? (t.accent() & 0x00FFFFFF) | 0x18000000
                    : index % 2 == 0 ? t.rowA() : t.rowB();
            add(Shapes.rect(0, 0, width, height).fill(bg));
            if (isSelected) add(Shapes.rect(0.5f, 0.5f, width - 1, height - 1).stroke(t.accent(), 1));
            Flex cells = buildRowCells(t, a, myUuid);
            add(cells);
            cells.layoutIn(width, height);
        }

        @Override
        public boolean onMouseDown(float x, float y, int button) {
            if (button != 0) return false;
            selectedId = a.id().equals(selectedId) ? null : a.id();
            updateActionBar();
            return true;
        }

        @Override
        public Cursor cursor() { return Cursor.HAND; }
    }

    private Flex buildRowCells(Theme t, AuctionRecord a, @Nullable UUID myUuid) {
        boolean isMine = myUuid != null && myUuid.equals(a.sellerUuid());
        boolean isMyBid = myUuid != null && myUuid.equals(a.bidderUuid());
        boolean hasBids = a.bidderUuid() != null;
        long remaining = a.expiresAt() - System.currentTimeMillis() / 1000L;

        Flex row = Flex.row().gap(6).padding(Insets.of(4)).alignItems(Align.CENTER);
        row.sizing(Sizing.fill(), Sizing.fixed(ROW_H));

        Flex itemCell = Flex.row().gap(6).alignItems(Align.CENTER);
        itemCell.sizing(Sizing.expand(), Sizing.content());
        itemCell.item(new BadgedItemNode(a.itemStack().copyWithCount(a.quantity())));
        Flex itemTxt = Flex.column().gap(1);
        itemTxt.sizing(Sizing.expand(), Sizing.content());
        Label nameL = itemTxt.item(Label.of(40, a.itemStack().getHoverName().getString()
                + (a.quantity() > 1 ? " ×" + a.quantity() : "")).color(t.ink()));
        nameL.sizing(Sizing.fill(), Sizing.content());
        Label idL = itemTxt.item(Label.of(40, a.itemStack().getItem().toString()).color(t.inkDim()).scale(0.75f));
        idL.sizing(Sizing.fill(), Sizing.content());
        itemCell.item(itemTxt);
        row.item(itemCell);

        int bW = 92, tW = 84;
        int timeColor = remaining > 86400 ? t.inkMid() : remaining > 3600 ? t.warning() : t.danger();
        row.item(cellC(EcoWidgets.formatTime(remaining, TIME_ENDED_KEY), tW, timeColor));

        Label seller = Label.of(92, a.sellerName() + (isMine ? " " + I18n.get("economy_ld.screen.auction.you") : ""))
                .color(isMine ? t.warning() : t.inkMid()).scale(0.95f).align(TextNode.Align.CENTER);
        row.item(seller);

        row.item(a.buyoutAvailable()
                ? moneyCell(a.buyoutPrice(), bW, 0xFFB07820)
                : cellC("–", bW, t.inkDim()));
        int bidColor = isMyBid ? t.warning() : hasBids ? t.success() : t.inkMid();
        row.item(moneyCell(a.currentBid(), bW, bidColor));
        return row;
    }

    // ---------------------------------------------------------------- content

    private void refreshContent() {
        Theme t = canvas.theme();
        List<AuctionRecord> all = AuctionClientState.getAuctions();
        lastFiltered = applyFilterAndSort(all);

        countLabel.text(I18n.get("economy_ld.screen.auction.active_count", all.size()));
        balanceLabel.text(Component.translatable("economy_ld.screen.auction.balance",
                CoinText.amount(AuctionClientState.getPlayerBalance())));

        if (selectedId != null && lastFiltered.stream().noneMatch(a -> a.id().equals(selectedId))) selectedId = null;

        float keepScroll = rowList != null ? rowList.scrollY() : 0;
        contentArea.clear();
        rowList = null;
        if (lastFiltered.isEmpty()) {
            buildEmpty(t);
            updateActionBar();
            return;
        }

        // Column header gets a right inset matching the scrollbar lane, so it lines up with the rows.
        Flex colH = contentArea.item(Flex.row().gap(6).padding(Insets.of(4, 15, 4, 4)).alignItems(Align.CENTER)
                .backgroundFill(t.surfaceAlt()));
        colH.sizing(Sizing.fill(), Sizing.fixed(COL_H));
        int bW = 92, tW = 84;
        colH.item(hCellE(I18n.get("economy_ld.screen.auction.col.item"), t.inkMid()));
        colH.item(hCellC(I18n.get("economy_ld.screen.auction.col.time_left"), tW, t.inkMid()));
        colH.item(hCellC(I18n.get("economy_ld.screen.auction.col.seller"), 92, t.inkMid()));
        colH.item(hCellC(I18n.get("economy_ld.screen.auction.col.buyout"), bW, t.inkMid()));
        colH.item(hCellC(I18n.get("economy_ld.screen.auction.col.current_bid"), bW, t.inkMid()));

        UUID myUuid = Minecraft.getInstance().player != null ? Minecraft.getInstance().player.getUUID() : null;
        // Each slot is a row plus the gap under it; the row widget only covers the top ROW_H.
        rowList = new VirtualList<>(100, 100, ROW_H + ROW_GAP,
                (auction, index, rowWidth) -> new AuctionRow(auction, index, myUuid).size(rowWidth, ROW_H));
        rowList.barWidth(10).wheelStep(ROW_H + ROW_GAP);
        rowList.sizing(Sizing.fill(), Sizing.expand());
        contentArea.item(rowList);
        rowList.items(lastFiltered);
        rowList.scrollTo(keepScroll);
        updateActionBar();
    }

    private void buildEmpty(Theme t) {
        Flex empty = contentArea.item(Flex.column().gap(8).justify(Justify.CENTER).alignItems(Align.CENTER)
                .backgroundFill(t.rowB()));
        empty.sizing(Sizing.fill(), Sizing.expand());
        String key = switch (activeTab) {
            case BROWSE -> "economy_ld.screen.auction.empty.all";
            case MY_LISTINGS -> "economy_ld.screen.auction.empty.my_listings";
            case MY_BIDS -> "economy_ld.screen.auction.empty.my_bids";
        };
        empty.item(TextNode.of(I18n.get(key)).color(t.inkMid()));
        if (activeTab != Tab.MY_BIDS) {
            Button list = Button.of(160, I18n.get("economy_ld.screen.auction.list_an_item"), this::openItemPicker);
            list.style(BTN_AMBER);
            empty.item(list);
        }
    }

    // ---------------------------------------------------------------- selection + bottom-bar actions

    private @Nullable AuctionRecord selected() {
        if (selectedId == null) return null;
        return lastFiltered.stream().filter(a -> a.id().equals(selectedId)).findFirst().orElse(null);
    }

    private void updateActionBar() {
        AuctionRecord sel = selected();
        UUID myUuid = Minecraft.getInstance().player != null ? Minecraft.getInstance().player.getUUID() : null;
        boolean isMine = sel != null && myUuid != null && myUuid.equals(sel.sellerUuid());
        long remaining = sel == null ? 0 : sel.expiresAt() - System.currentTimeMillis() / 1000L;
        actionBarEnded = sel != null && remaining <= 0;
        buyoutButton.enabled(sel != null && !isMine && sel.buyoutAvailable() && remaining > 0);
        cancelButton.enabled(sel != null && isMine);
        bidField.enabled(sel != null && !isMine && remaining > 0);
        if (sel != null && !sel.id().equals(lastBidSeededFor)) {
            lastBidSeededFor = sel.id();
            long minBid = sel.currentBid() + 1;
            // A bid can't go past the buy-now price: reaching it buys the auction at that price (audit L11).
            long maxBid = sel.buyoutAvailable() ? Math.max(minBid, sel.buyoutPrice()) : Long.MAX_VALUE;
            bidField.range(minBid, maxBid).value(minBid);
        }
        if (sel == null) lastBidSeededFor = null;
        updateBidButton();
    }

    /** BID only with a bid that can be placed as typed: the field would raise a lower one to the minimum unasked. */
    private void updateBidButton() {
        if (bidButton == null) {
            return;
        }
        AuctionRecord sel = selected();
        var player = Minecraft.getInstance().player;
        bidButton.enabled(sel != null && (player == null || !player.getUUID().equals(sel.sellerUuid()))
                && sel.expiresAt() - System.currentTimeMillis() / 1000L > 0 && !bidField.invalid());
    }

    private void bidOnSelected() {
        AuctionRecord sel = selected();
        if (sel == null) return;
        long bid = bidField.value();
        if (bid <= sel.currentBid()) {
            EcoToasts.post(EcoNoticeS2CPacket.Severity.ERROR,
                    Component.translatable("economy_ld.screen.auction.toast.bid_too_low.title"),
                    Component.translatable("economy_ld.screen.auction.dialog.bid.error_greater",
                            CoinText.amount(sel.currentBid())));
            return;
        }
        // At the buy-now price it is a buyout: confirm it like BUY NOW. The server settles such a bid the same way.
        if (sel.buyoutAvailable() && bid >= sel.buyoutPrice()) {
            openBuyoutConfirm(sel);
            return;
        }
        ClientPlayNetworking.send(new PlaceBidC2SPacket(sel.id(), bid));
    }

    private void buyoutSelected() {
        AuctionRecord sel = selected();
        if (sel != null) openBuyoutConfirm(sel);
    }

    private void cancelSelected() {
        AuctionRecord sel = selected();
        if (sel == null) return;
        if (sel.bidderUuid() != null) openCancelBlockedDialog();
        else ClientPlayNetworking.send(new CancelAuctionC2SPacket(sel.id()));
    }

    // ---------------------------------------------------------------- filter / sort

    private List<AuctionRecord> applyFilterAndSort(List<AuctionRecord> all) {
        UUID myUuid = Minecraft.getInstance().player != null ? Minecraft.getInstance().player.getUUID() : null;
        var stream = all.stream();
        if (myUuid != null) {
            stream = switch (activeTab) {
                case MY_LISTINGS -> stream.filter(a -> myUuid.equals(a.sellerUuid()));
                case MY_BIDS -> stream.filter(a -> myUuid.equals(a.bidderUuid()));
                default -> stream;
            };
        }
        if (activeCat != ItemCategory.ALL) stream = stream.filter(a -> activeCat.matches(a.itemStack()));
        if (!searchQuery.isBlank()) {
            String[] tokens = searchQuery.trim().toLowerCase(Locale.ROOT).split("\\s+");
            stream = stream.filter(a -> {
                for (String token : tokens) {
                    if (token.startsWith("@")) {
                        String ns = token.substring(1);
                        String itemId = a.itemStack().getItem().toString().toLowerCase(Locale.ROOT);
                        String namespace = itemId.contains(":") ? itemId.split(":")[0] : itemId;
                        if (!namespace.contains(ns)) return false;
                    } else if (token.startsWith("#")) {
                        String tq = token.substring(1);
                        boolean match = a.itemStack().getTags().anyMatch(tag -> {
                            String path = tag.location().getPath().toLowerCase(Locale.ROOT);
                            String full = tag.location().toString().toLowerCase(Locale.ROOT);
                            return path.contains(tq) || full.contains(tq);
                        });
                        if (!match) return false;
                    } else {
                        String name = a.itemStack().getHoverName().getString().toLowerCase(Locale.ROOT);
                        String id = a.itemStack().getItem().toString().toLowerCase(Locale.ROOT);
                        if (!name.contains(token) && !id.contains(token)) return false;
                    }
                }
                return true;
            });
        }
        long now = System.currentTimeMillis() / 1000L;
        stream = switch (sortMode) {
            case TIME_LEFT -> stream.sorted(Comparator.comparingLong(a -> a.expiresAt() - now));
            case PRICE_ASC -> stream.sorted(Comparator.comparingLong(AuctionRecord::currentBid));
            case PRICE_DESC -> stream.sorted(Comparator.comparingLong(AuctionRecord::currentBid).reversed());
            case NAME -> stream.sorted(Comparator.comparing(a -> a.itemStack().getHoverName().getString()));
        };
        return stream.collect(Collectors.toList());
    }

    // ---------------------------------------------------------------- dialogs

    private Flex dialogPanel(Theme t, float width) {
        Flex panel = Flex.column().gap(10).padding(Insets.of(14));
        panel.sizing(Sizing.fixed(width), Sizing.content());
        panel.background(EcoTheme.panel(t));
        return panel;
    }

    private Flex infoBox(Theme t) {
        Flex info = Flex.column().gap(4).padding(Insets.of(10)).backgroundFill(t.rowB(), t.hairline(), 1);
        info.sizing(Sizing.fill(), Sizing.content());
        return info;
    }

    private Flex buildItemCard(Theme t, AuctionRecord a) {
        Flex card = Flex.row().gap(10).padding(Insets.of(12)).alignItems(Align.CENTER)
                .backgroundFill(t.rowB(), t.hairline(), 1);
        card.sizing(Sizing.fill(), Sizing.content());
        card.item(new BadgedItemNode(a.itemStack().copyWithCount(a.quantity())));
        Flex ct = Flex.column().gap(2);
        ct.item(TextNode.of(a.itemStack().getHoverName().getString()
                + (a.quantity() > 1 ? " ×" + a.quantity() : "")).color(t.ink()));
        ct.item(TextNode.of(I18n.get("economy_ld.screen.auction.seller_prefix", a.sellerName()))
                .color(t.inkDim()).scale(0.8f));
        card.item(ct);
        return card;
    }

    private void openBuyoutConfirm(AuctionRecord a) {
        if (!a.buyoutAvailable()) return;
        Theme t = canvas.theme();
        Flex panel = dialogPanel(t, 400);
        Modal[] modal = new Modal[1];

        Flex head = Flex.column().gap(3).padding(Insets.of(10, 12, 8, 16));
        head.sizing(Sizing.fill(), Sizing.content());
        head.background(r -> {
            CanvasGroup bg = new CanvasGroup();
            bg.add(Shapes.rect(0, 0, r.width(), r.height()).fill(0x30B07820));
            bg.add(Shapes.rect(0, 0, 3, r.height()).fill(0xFFB07820));
            return bg;
        });
        head.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.buyout.title")).color(t.warning()));
        head.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.buyout.subtitle")).color(t.inkDim()).scale(0.8f));
        panel.item(head);
        panel.item(buildItemCard(t, a));

        Flex info = infoBox(t);
        info.item(TextNode.of(Component.translatable("economy_ld.screen.auction.dialog.buyout.price",
                CoinText.amount(a.buyoutPrice()))).color(t.warning()).scale(0.85f));
        info.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.buyout.note")).color(t.inkMid()).scale(0.8f));
        panel.item(info);

        Flex actions = Flex.row().gap(6).justify(Justify.END);
        actions.sizing(Sizing.fill(), Sizing.content());
        actions.item(Button.of(90, I18n.get("economy_ld.screen.auction.btn.cancel"), () -> modal[0].close()).size(90, 24));
        Button confirm = new Button(180, Component.translatable("economy_ld.screen.auction.dialog.buyout.confirm",
                CoinText.amount(a.buyoutPrice())), () -> {
            ClientPlayNetworking.send(new BuyoutAuctionC2SPacket(a.id()));
            modal[0].close();
        });
        confirm.size(180, 24).style(BTN_AMBER);
        actions.item(confirm);
        panel.item(actions);

        panel.layoutIn(-1, -1);
        modal[0] = Modal.open(canvas, panel);
    }

    private void openCancelBlockedDialog() {
        Theme t = canvas.theme();
        Flex panel = dialogPanel(t, 360);
        Modal[] modal = new Modal[1];
        panel.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.cancel_blocked.title")).color(t.danger()));
        panel.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.cancel_blocked.body"))
                .color(t.inkMid()).scale(0.85f).maxWidth(330));
        Flex actions = Flex.row().justify(Justify.END);
        actions.sizing(Sizing.fill(), Sizing.content());
        Button ok = Button.of(70, I18n.get("economy_ld.screen.auction.btn.ok"), () -> modal[0].close());
        ok.size(70, 24).style(BTN_AMBER);
        actions.item(ok);
        panel.item(actions);
        panel.layoutIn(-1, -1);
        modal[0] = Modal.open(canvas, panel);
    }

    // ---------------------------------------------------------------- item picker → listing form

    private static final class ItemButton extends Widget {
        private final ItemStack stack;
        private final Runnable onPick;
        private boolean pressed;

        ItemButton(ItemStack stack, Runnable onPick) {
            super(36, 36);
            this.stack = stack;
            this.onPick = onPick;
        }

        @Override
        protected void rebuild() {
            add(Shapes.rect(0, 0, width, height)
                    .fill(hovered ? 0x44B07820 : 0x18000000)
                    .stroke(hovered ? 0xFFB07820 : 0xFF5A4632, 1));
            add(BadgedItemNode.placed(stack, (width - 16) / 2, (height - 16) / 2));
        }

        @Override
        public boolean onMouseDown(float x, float y, int button) {
            if (button != 0) return false;
            pressed = true;
            return true;
        }

        @Override
        public void onMouseUp(float x, float y, int button) {
            boolean inside = pressed && bounds().contains(x, y);
            pressed = false;
            if (inside) onPick.run();
        }

        @Override
        public Cursor cursor() { return Cursor.HAND; }
    }

    private void openItemPicker() {
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;
        Theme t = canvas.theme();
        List<ItemStack> slots = EcoWidgets.mergedInventoryStacks(mc.player.getInventory());

        Flex panel = dialogPanel(t, 420);
        Modal[] modal = new Modal[1];
        Flex head = Flex.row().alignItems(Align.CENTER);
        head.sizing(Sizing.fill(), Sizing.content());
        Flex ht = Flex.column().gap(2);
        ht.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.picker.title")).color(t.ink()));
        ht.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.picker.subtitle")).color(t.inkDim()).scale(0.75f));
        head.item(ht);
        head.spacer();
        head.item(Button.icon(24, Icons::close, () -> modal[0].close()).size(24, 22));
        panel.item(head);

        Flex body = Flex.column().padding(Insets.of(8)).backgroundFill(t.rowB(), t.hairline(), 1);
        body.sizing(Sizing.fill(), Sizing.content());
        if (slots.isEmpty()) {
            body.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.picker.empty")).color(t.inkDim()));
        } else {
            Grid grid = new Grid(9).cell(38, 38).gap(2).cellAlign(Align.CENTER);
            for (ItemStack s : slots) {
                grid.item(new ItemButton(s, () -> { modal[0].close(); openListDialog(s); }));
            }
            body.item(grid);
        }
        panel.item(body);

        Flex actions = Flex.row().justify(Justify.END);
        actions.sizing(Sizing.fill(), Sizing.content());
        actions.item(Button.of(90, I18n.get("economy_ld.screen.auction.btn.cancel"), () -> modal[0].close()).size(90, 24));
        panel.item(actions);

        panel.layoutIn(-1, -1);
        modal[0] = Modal.open(canvas, panel);
    }

    private Flex numberField(Theme t, String label, String hint, NumberField input, Component suffix) {
        Flex field = Flex.column().gap(4);
        field.sizing(Sizing.fixed(215), Sizing.content());
        Flex fh = Flex.row().alignItems(Align.CENTER);
        fh.sizing(Sizing.fill(), Sizing.content());
        fh.item(TextNode.of(label).color(t.inkMid()).scale(0.8f));
        fh.spacer();
        fh.item(TextNode.of(hint).color(t.inkDim()).scale(0.7f));
        field.item(fh);
        Flex wrap = Flex.row().gap(6).alignItems(Align.CENTER);
        wrap.sizing(Sizing.fill(), Sizing.content());
        input.maxLength(16);
        input.sizing(Sizing.expand(), Sizing.content());
        wrap.item(input);
        wrap.item(TextNode.of(suffix).color(t.inkDim()));
        field.item(wrap);
        return field;
    }

    private void openListDialog(ItemStack selectedStack) {
        var mc = Minecraft.getInstance();
        if (mc.level == null) return;
        Theme t = canvas.theme();

        NumberField startField = new NumberField(160, 100, null).range(1, MAX_PRICE);
        NumberField buyoutField = new NumberField(160, 0, null).range(0, MAX_PRICE);
        // selectedStack is the picker's merged stack, so its count is everything the player owns; 2304 is the
        // server's cap. Unstackable items never show this field, so it stays at 1 for them.
        NumberField qtyField = new NumberField(160, 1, null).range(1, Math.min(2304, selectedStack.getCount()));
        long[] durationSec = { 3600L };

        Flex panel = dialogPanel(t, 480);
        Modal[] modal = new Modal[1];

        Flex head = Flex.row().gap(6).alignItems(Align.CENTER);
        head.sizing(Sizing.fill(), Sizing.content());
        Flex ht = Flex.column().gap(2);
        ht.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.list.title")).color(t.ink()));
        ht.item(TextNode.of(selectedStack.getItem().toString().toUpperCase(Locale.ROOT)).color(t.inkDim()).scale(0.75f));
        head.item(ht);
        head.spacer();
        head.item(Button.of(70, "◀ " + I18n.get("economy_ld.screen.auction.btn.back"),
                () -> { modal[0].close(); openItemPicker(); }).size(70, 22));
        head.item(Button.icon(24, Icons::close, () -> modal[0].close()).size(24, 22));
        panel.item(head);

        Flex card = Flex.row().gap(10).padding(Insets.of(12)).alignItems(Align.CENTER)
                .backgroundFill(t.rowB(), t.hairline(), 1);
        card.sizing(Sizing.fill(), Sizing.content());
        card.item(new BadgedItemNode(selectedStack));
        Flex ct = Flex.column().gap(2);
        ct.item(TextNode.of(selectedStack.getHoverName().getString()).color(t.ink()));
        ct.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.list.taken_note")).color(t.inkDim()).scale(0.75f));
        card.item(ct);
        panel.item(card);

        // Wrapped to the panel's inner width (480 - 2 × 14): the fee line runs past the edge in one line (1.0.15).
        TextNode feeLabel = TextNode.of(I18n.get("economy_ld.screen.auction.dialog.list.fee_hint"))
                .color(t.inkDim()).scale(0.8f).maxWidth(450);
        Runnable updateFee = () -> {
            if (!startField.invalid()) {
                int feePercent = AuctionClientState.getListingFeePercent();
                // As the server charges it: on the higher of start price and buyout (audit L11).
                long buyout = buyoutField.invalid() ? 0L : buyoutField.value();
                long feeAmount = (Math.max(startField.value(), buyout) * feePercent) / 100L;
                feeLabel.text(Component.translatable("economy_ld.screen.auction.dialog.list.fee",
                        CoinText.amount(feeAmount), feePercent));
            } else {
                feeLabel.text(I18n.get("economy_ld.screen.auction.dialog.list.fee_hint"));
            }
        };

        Flex row1 = Flex.row().gap(12);
        row1.sizing(Sizing.fill(), Sizing.content());
        row1.item(numberField(t, I18n.get("economy_ld.screen.auction.field.start_price"),
                I18n.get("economy_ld.screen.auction.field.start_price_hint"), startField, CoinText.icon()));
        row1.item(numberField(t, I18n.get("economy_ld.screen.auction.field.buyout"),
                I18n.get("economy_ld.screen.auction.field.buyout_hint"), buyoutField, CoinText.icon()));
        panel.item(row1);

        if (selectedStack.getMaxStackSize() > 1) {
            Flex row2 = Flex.row().gap(12);
            row2.sizing(Sizing.fill(), Sizing.content());
            row2.item(numberField(t, I18n.get("economy_ld.screen.auction.field.quantity"),
                    I18n.get("economy_ld.screen.auction.field.quantity_hint"), qtyField, Component.literal("×")));
            panel.item(row2);
        }

        Flex durationHead = Flex.row().alignItems(Align.CENTER);
        durationHead.sizing(Sizing.fill(), Sizing.content());
        durationHead.item(TextNode.of(I18n.get("economy_ld.screen.auction.dialog.list.duration")).color(t.inkMid()).scale(0.8f));
        durationHead.spacer();
        TextNode selectedDurLabel = durationHead.item(TextNode.of(I18n.get("economy_ld.screen.auction.dur.1h"))
                .color(t.warning()).scale(0.8f));
        panel.item(durationHead);
        Flex dBtns = Flex.row().gap(6);
        dBtns.sizing(Sizing.fill(), Sizing.content());
        record Dur(String label, long secs) {}
        Dur[] durations = {
                new Dur(I18n.get("economy_ld.screen.auction.dur.1h"), 3600),
                new Dur(I18n.get("economy_ld.screen.auction.dur.6h"), 21600),
                new Dur(I18n.get("economy_ld.screen.auction.dur.24h"), 86400),
                new Dur(I18n.get("economy_ld.screen.auction.dur.48h"), 172800),
        };
        Runnable[] restyle = new Runnable[1];
        List<Button> durButtons = new ArrayList<>();
        for (Dur d : durations) {
            Button b = Button.of(90, d.label(), () -> {
                durationSec[0] = d.secs();
                selectedDurLabel.text(d.label());
                restyle[0].run();
            });
            b.size(90, 24);
            durButtons.add(b);
            dBtns.item(b);
        }
        restyle[0] = () -> {
            for (int i = 0; i < durations.length; i++) {
                durButtons.get(i).style(durations[i].secs() == durationSec[0] ? BTN_AMBER : canvas.theme().widgets());
            }
        };
        restyle[0].run();
        panel.item(dBtns);
        panel.item(feeLabel);

        TextNode errLabel = panel.item(TextNode.of("").color(t.danger()).scale(0.8f));

        Flex actions = Flex.row().gap(6).justify(Justify.END);
        actions.sizing(Sizing.fill(), Sizing.content());
        actions.item(Button.of(90, I18n.get("economy_ld.screen.auction.btn.cancel"), () -> modal[0].close()).size(90, 24));
        Button listBtn = Button.of(100, I18n.get("economy_ld.screen.auction.btn.list_item"), () -> {
            // Pressing List blurs the focused field first, which snaps it into range, so value() is always valid here.
            long startPrice = startField.value();
            long buyout = buyoutField.value();
            if (buyout > 0 && buyout <= startPrice) { errLabel.text(I18n.get("economy_ld.screen.auction.dialog.list.err_buyout")); return; }
            int qty = (int) qtyField.value(); // range tops out at 2304
            // The merged stack's count can exceed the codec's 1..99 limit; the server takes the amount from qty.
            if (!(selectedStack.copyWithCount(1).saveOptional(mc.level.registryAccess()) instanceof CompoundTag nbt)) {
                errLabel.text(I18n.get("economy_ld.screen.auction.dialog.list.err_serialize"));
                return;
            }
            ClientPlayNetworking.send(new PlaceAuctionC2SPacket(nbt, qty, startPrice, buyout > 0 ? buyout : null, durationSec[0]));
            modal[0].close();
        });
        listBtn.size(100, 24).style(BTN_AMBER);
        actions.item(listBtn);
        // Early feedback: List is disabled while a field shows its red border. Valid values (typed, stepped, or
        // snapped into range on blur) arrive through onValue; onChange only has to catch edits left invalid.
        Runnable onEdit = () -> {
            errLabel.text("");
            updateFee.run();
            listBtn.enabled(!startField.invalid() && !buyoutField.invalid() && !qtyField.invalid());
        };
        for (NumberField f : new NumberField[] { startField, buyoutField, qtyField }) {
            f.onValue(v -> onEdit.run());
            f.onChange(s -> { if (f.invalid()) onEdit.run(); });
        }
        onEdit.run(); // show the fee for the prefilled start price right away
        panel.item(actions);

        panel.layoutIn(-1, -1);
        modal[0] = Modal.open(canvas, panel);
    }

    // ---------------------------------------------------------------- cells & lifecycle

    private Label cell(String text, float width, int color) {
        return Label.of(width, text).color(color).scale(0.95f);
    }

    private Label cellC(String text, float width, int color) {
        return cell(text, width, color).align(TextNode.Align.CENTER);
    }

    /** A centered amount with the coin glyph. */
    private Label moneyCell(long amount, float width, int color) {
        return Label.of(width, CoinText.amount(amount)).color(color).scale(0.95f).align(TextNode.Align.CENTER);
    }

    // Column-header cells: 20% larger than row text, stronger ink.
    private Label hCell(String text, float width, int color) {
        return Label.of(width, text).color(color).scale(0.96f);
    }

    private Label hCellC(String text, float width, int color) {
        return hCell(text, width, color).align(TextNode.Align.CENTER);
    }

    private Label hCellE(String text, int color) {
        Label l = hCell(text, 50, color);
        l.sizing(Sizing.expand(), Sizing.content());
        return l;
    }

    private static WidgetStyle flatButton(int fill, int hover, int stroke) {
        WidgetStyle b = WidgetStyle.MODERN;
        WidgetStyle.Skin n = new WidgetStyle.Skin.Flat(fill, stroke, 1, 2);
        WidgetStyle.Skin h = new WidgetStyle.Skin.Flat(hover, stroke, 1, 2);
        return new WidgetStyle(n, h, h, b.buttonDisabled(), b.field(), b.fieldFocused(), b.popup(),
                b.text(), b.textHover(), b.textDisabled(), b.hint(), stroke, b.selection(),
                b.buttonHeight(), b.fieldHeight(), b.padding(), true);
    }

    private void toggleTheme() {
        canvas.theme(EcoTheme.toggle(canvas.theme()));
        buildAll();
    }

    @Override
    protected void onCanvasResized(float width, float height) {
        LAYOUT.resize(canvas, shell);
    }

    /** Tells the server the auction house is closed, so it stops sending market updates (audit M3). */
    @Override
    public void removed() {
        super.removed();
        if (net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.canSend(
                net.ledok.economy_ld.network.packet.c2s.AuctionClosedC2SPacket.TYPE)) {
            net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.send(
                    net.ledok.economy_ld.network.packet.c2s.AuctionClosedC2SPacket.INSTANCE);
        }
    }

    @Override
    public void tick() {
        super.tick();
        int sv = AuctionClientState.getSyncVersion();
        if (sv != lastSyncVersion) {
            lastSyncVersion = sv;
            refreshContent();
        }
        // Bid / Buy Now must disable once the selected auction runs out. Only on the flip: enabled() rebuilds widgets.
        AuctionRecord sel = selected();
        boolean ended = sel != null && sel.expiresAt() <= System.currentTimeMillis() / 1000L;
        if (ended != actionBarEnded) updateActionBar();
    }

    /**
     * The inventory key closes the screen, whatever it is bound to (audit L15). Letter keys reach here even while
     * typing (TextField takes characters via charTyped), so it is skipped then.
     */
    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (super.keyPressed(keyCode, scanCode, modifiers)) return true;
        if (minecraft != null && minecraft.options.keyInventory.matches(keyCode, scanCode)
                && !(input.focusedNode() instanceof TextField)) {
            onClose();
            return true;
        }
        return false;
    }
}
