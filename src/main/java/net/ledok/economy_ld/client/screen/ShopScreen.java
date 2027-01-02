package net.ledok.economy_ld.client.screen;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.ledok.economy_ld.network.ShopNetworking;
import net.ledok.economy_ld.network.packet.c2s.AddListingC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.BuyItemC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.RemoveListingC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.RestockListingC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.TakeStockC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.SellItemC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.ShopSalesC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.UpdateListingC2SPacket;
import net.ledok.economy_ld.network.packet.s2c.ShopSalesS2CPacket;
import net.ledok.economy_ld.screen.ShopBrowseScreenHandler;
import net.ledok.economy_ld.shop.ShopListing;
import net.ledok.economy_ld.shop.ShopSale;
import net.ledok.economy_ld.util.CoinText;
import net.ledok.vectorlib.client.canvas.CanvasGroup;
import net.ledok.vectorlib.client.canvas.Icons;
import net.ledok.vectorlib.client.canvas.Rect;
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
import net.ledok.vectorlib.client.presentation.CanvasHandledScreen;
import net.ledok.vectorlib.client.presentation.Placement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The shop on VectorLib — port of {@link ShopBrowseScreen} (kept for reference until verified), and
 * the first real {@link CanvasHandledScreen}: registered via {@code MenuScreens.register}, page state
 * lives in the menu, the server tears it down by invalidating the menu. Same packets and i18n keys;
 * dialogs are chained {@link Modal}s and the field validation states (active/invalid/dimmed borders)
 * are kept from the original.
 */
public class ShopScreen extends CanvasHandledScreen<ShopBrowseScreenHandler> {
    private static final UUID ZERO_UUID = new UUID(0L, 0L);
    private static final float ROW_H = 52, ROW_GAP = 4, HEADER_H = 50, FOOTER_H = 46, SEARCH_H = 30, COL_H = 18;
    private static final EcoLayout LAYOUT = new EcoLayout(780, 460, 740, 330);

    // Shop accent is purple; buy is green, remove is red.
    private static final WidgetStyle BTN_PURPLE = flatButton(0xFF9A77E8, 0xFFAA8AF0, 0xFFC4AFFF);
    private static final WidgetStyle BTN_GREEN = flatButton(0xFF1A2E1A, 0xFF244A24, 0xFF3A7A3A);
    private static final WidgetStyle BTN_SELL = flatButton(0xFF1E1A2E, 0xFF2A2244, 0xFF6A52B8);
    private static final WidgetStyle BTN_DANGER = flatButton(0xFF9A2A1C, 0xFFB83A2A, 0xFFD04040);
    // Pastel on the dark vanilla theme, deep enough to read on parchment.
    private static int buyColor(Theme t) { return t == EcoTheme.PARCHMENT ? 0xFF2F6B28 : 0xFF8EDB84; }
    private static int sellColor(Theme t) { return t == EcoTheme.PARCHMENT ? 0xFF5B3FA8 : 0xFFB899F2; }
    private static int purple(Theme t) { return t == EcoTheme.PARCHMENT ? 0xFF6A4AB8 : 0xFF9D81EA; }

    private enum SortMode {
        NAME, BUY_PRICE, SELL_PRICE, STOCK;
        String label() {
            return switch (this) {
                case NAME -> I18n.get("economy_ld.screen.shop.sort.name");
                case BUY_PRICE -> I18n.get("economy_ld.screen.shop.sort.buy");
                case SELL_PRICE -> I18n.get("economy_ld.screen.shop.sort.sell");
                case STOCK -> I18n.get("economy_ld.screen.shop.sort.stock");
            };
        }
    }

    private SortMode sortMode = SortMode.NAME;
    private ItemCategory activeCat = ItemCategory.ALL;
    private String searchQuery = "";

    private int lastSyncVersion = -1;

    private Flex root, sidebar, contentArea;
    /** Spotlight part ids: the opener's balance, and a listing's BUY / SELL button (suffix: the item's id). */
    public static final String PART_BALANCE = "economy_ld:shop/balance";
    public static final String PART_BUY = "economy_ld:shop/buy/";
    public static final String PART_SELL = "economy_ld:shop/sell/";

    private static String itemKey(ShopListing listing) {
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(listing.itemStack().getItem()).toString();
    }

    private TextNode titleLabel, tagLabel, ownerLabel, countLabel, balanceLabel;
    private Button newListingButton;
    private @Nullable VirtualList<ShopListing> rowList;
    /** Whether the sidebar shows SALES; known once the first sync says who may manage the shop. */
    private boolean salesShown;
    /** The open sales window's part that waits for the server's answer; null while the window is closed. */
    private @Nullable Flex salesBody, salesPanel;

    public ShopScreen(ShopBrowseScreenHandler handler, Inventory inventory, Component title) {
        super(handler, inventory, title, VectorCanvas.create(700, 400), Placement.Screen.center());
        canvas.theme(EcoTheme.current());
        fillWindow();
        if (!handler.getShopId().equals(ZERO_UUID)) {
            ShopClientState.beginShop(handler.getShopId());
        }
        lastSyncVersion = ShopClientState.getSyncVersion();
        buildAll();
    }

    @Override
    protected void init() {
        placement(LAYOUT.placement(width, height));
        super.init();
    }

    private UUID activeShopId() {
        UUID fromMenu = menu.getShopId();
        return fromMenu.equals(ZERO_UUID) ? ShopClientState.getLastShopId() : fromMenu;
    }

    // ---------------------------------------------------------------- shell

    private void buildAll() {
        canvas.closePopups();
        Theme t = canvas.theme();
        root = LAYOUT.shell(canvas);
        root.padding(Insets.of(8)); // keep content off the panel border art
        root.background(EcoTheme.panel(t));

        root.item(buildHeader(t));
        Flex body = root.item(Flex.row().gap(6));
        body.sizing(Sizing.fill(), Sizing.expand());
        sidebar = body.item(Flex.column().gap(2).padding(Insets.of(4)).backgroundFill(t.surfaceAlt(), t.hairline(), 1));
        sidebar.sizing(Sizing.fixed(100), Sizing.fill());
        rebuildSidebar(t);
        contentArea = body.item(Flex.column().gap(4).padding(Insets.of(4)));
        contentArea.sizing(Sizing.expand(), Sizing.fill());
        LAYOUT.layout(canvas);
        refreshContent();
    }

    private Flex buildHeader(Theme t) {
        Flex header = Flex.row().gap(8).padding(Insets.of(8)).alignItems(Align.CENTER)
                .backgroundFill(t.surfaceAlt(), t.hairline(), 1);
        header.sizing(Sizing.fill(), Sizing.fixed(HEADER_H));

        Flex icon = Flex.row().justify(Justify.CENTER).alignItems(Align.CENTER).backgroundFill(0xFF9C7AE8);
        icon.sizing(Sizing.fixed(34), Sizing.fixed(34));
        icon.item(Icons.coin(20, 0xFF201333));
        header.item(icon);

        Flex title = Flex.column().gap(2);
        titleLabel = title.item(TextNode.of("").color(t.ink()));
        Flex sub = Flex.row().gap(6).alignItems(Align.CENTER);
        tagLabel = sub.item(TextNode.of("").color(purple(t)).scale(0.75f));
        ownerLabel = sub.item(TextNode.of("").color(t.inkMid()).scale(0.75f));
        countLabel = sub.item(TextNode.of("").color(t.inkMid()).scale(0.75f));
        balanceLabel = sub.item(TextNode.of("").color(purple(t)).scale(0.75f));
        // Named parts, so tutorials (VectorLib Spotlight, NPCs_LD dialogs) can point at them. Ids are stable.
        balanceLabel.id(PART_BALANCE);
        title.item(sub);
        header.item(title);

        // Like the auction house: the search box is always there and soaks up the leftover space.
        TextField search = new TextField(140, searchQuery, v -> {
            searchQuery = v;
            refreshContent();
        });
        search.hint(I18n.get("economy_ld.screen.shop.search_hint"));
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
        newListingButton = Button.of(120,
                I18n.get("economy_ld.screen.shop.btn.new_listing"), this::openItemPicker);
        newListingButton.size(120, 24).style(BTN_PURPLE);
        header.item(newListingButton);
        header.item(Button.icon(32, Icons::gear, this::toggleTheme).size(32, 24)).tooltip(Component.translatable("economy_ld.screen.theme_toggle"));
        header.item(Button.icon(32, Icons::close, this::onClose).size(32, 24));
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
            if (cat == activeCat) b.style(BTN_PURPLE);
            sidebar.item(b);
        }
        salesShown = canShowSales();
        if (salesShown) {
            sidebar.spacer();
            Button sales = Button.of(90, I18n.get("economy_ld.screen.shop.btn.sales"), this::openSalesDialog);
            sales.size(90, 18).tooltip(Component.translatable("economy_ld.screen.shop.btn.sales_tip"));
            sales.sizing(Sizing.fill(), Sizing.content());
            sidebar.item(sales);
        }
    }

    /** Player shops only, for whoever manages them; an older server (before 1.0.18) keeps no sales history. */
    private boolean canShowSales() {
        UUID shopId = activeShopId();
        return ShopClientState.canManage(shopId) && !ShopClientState.isAdminShop(shopId)
                && ClientPlayNetworking.canSend(ShopSalesC2SPacket.TYPE);
    }

    // ---------------------------------------------------------------- content

    private void refreshContent() {
        Theme t = canvas.theme();
        UUID shopId = activeShopId();
        List<ShopListing> all = ShopClientState.getListings(shopId);
        List<ShopListing> listings = applyFilterAndSort(all);
        boolean adminShop = ShopClientState.isAdminShop(shopId);
        boolean canManage = ShopClientState.canManage(shopId);
        String owner = adminShop ? I18n.get("economy_ld.screen.shop.owner.server") : ShopClientState.ownerLabel(shopId);
        boolean ownerKnown = !owner.equals(I18n.get("economy_ld.screen.shop.owner.unknown"));
        titleLabel.text(adminShop ? I18n.get("economy_ld.screen.shop.title.server")
                : ownerKnown ? I18n.get("economy_ld.screen.shop.title", owner)
                : I18n.get("economy_ld.screen.shop.title.unknown"));

        tagLabel.text(I18n.get(adminShop ? "economy_ld.screen.shop.tag.server_shop" : "economy_ld.screen.shop.tag.player_shop"));
        ownerLabel.text(I18n.get("economy_ld.screen.shop.owner_prefix", owner));
        countLabel.text(searchQuery.isBlank() && activeCat == ItemCategory.ALL
                ? I18n.get("economy_ld.screen.shop.listings_count", all.size())
                : I18n.get("economy_ld.screen.shop.listings_count_filtered", listings.size(), all.size()));
        balanceLabel.text(Component.translatable("economy_ld.screen.shop.balance",
                CoinText.amount(ShopClientState.openerBalance(shopId))));

        newListingButton.enabled(canManage);
        if (salesShown != canShowSales()) {
            rebuildSidebar(t);
            LAYOUT.layout(canvas);
        }

        float keepScroll = rowList != null ? rowList.scrollY() : 0;
        contentArea.clear();
        rowList = null;
        if (all.isEmpty()) {
            buildEmpty(t, canManage);
            return;
        }

        long[] adminCoins = ShopClientState.adminCoins(shopId);
        if (adminShop && adminCoins[1] > 0) {
            contentArea.item(TextNode.of(Component.translatable("economy_ld.screen.shop.daily_coins",
                    CoinText.amount(adminCoins[0]), CoinText.amount(adminCoins[1])))
                    .color(adminCoins[0] >= adminCoins[1] ? t.danger() : t.inkMid()).scale(0.8f));
        }

        int priceW = 80, stockW = 90;
        int actionsW = canManage ? (adminShop ? 112 : 232) : 106;
        // Column header gets a right inset matching the scrollbar lane, so it lines up with the rows.
        Flex colH = contentArea.item(Flex.row().gap(8).padding(Insets.of(4, 15, 4, 4)).alignItems(Align.CENTER)
                .backgroundFill(t.surfaceAlt()));
        colH.sizing(Sizing.fill(), Sizing.fixed(COL_H));
        colH.item(hCellE(I18n.get("economy_ld.screen.shop.col.item"), t.inkMid()));
        colH.item(hCellC(I18n.get("economy_ld.screen.shop.col.buy"), priceW, t.inkMid()));
        colH.item(hCellC(I18n.get("economy_ld.screen.shop.col.sell"), priceW, t.inkMid()));
        colH.item(hCellC(I18n.get("economy_ld.screen.shop.col.stock"), stockW, t.inkMid()));
        colH.item(hCellC(I18n.get("economy_ld.screen.shop.col.actions"), actionsW, t.inkMid()));
        // The shop has listings, the category/search just hides them all.
        if (listings.isEmpty()) {
            contentArea.item(TextNode.of(I18n.get("economy_ld.screen.shop.no_matches")).color(t.inkDim()).scale(0.8f));
            return;
        }

        // Each slot is a row plus the gap under it; the row itself is laid out in the top ROW_H.
        rowList = new VirtualList<>(100, 100, ROW_H + ROW_GAP, (listing, index, rowWidth) -> {
            Flex row = buildRow(t, listing, index, canManage, adminShop, actionsW, priceW, stockW);
            row.layoutIn(rowWidth, ROW_H);
            return row;
        });
        rowList.barWidth(10).wheelStep(ROW_H + ROW_GAP);
        rowList.sizing(Sizing.fill(), Sizing.expand());
        contentArea.item(rowList);
        rowList.items(listings);
        rowList.scrollTo(keepScroll);
    }

    private void buildEmpty(Theme t, boolean canManage) {
        Flex empty = contentArea.item(Flex.column().gap(8).justify(Justify.CENTER).alignItems(Align.CENTER));
        empty.sizing(Sizing.fill(), Sizing.expand());
        empty.background(r -> {
            CanvasGroup bg = new CanvasGroup();
            bg.add(Shapes.rect(0, 0, r.width(), r.height()).fill(t.rowB()).stroke(t.hairline(), 1));
            for (float y = 0; y < r.height(); y += 18) {
                bg.add(Shapes.rect(0, y, r.width(), Math.min(9, r.height() - y)).fill(0x18000000));
            }
            return bg;
        });
        Flex plusBox = Flex.column().justify(Justify.CENTER).alignItems(Align.CENTER)
                .backgroundFill(0x00000000, 0xFF40607D, 1);
        plusBox.sizing(Sizing.fixed(78), Sizing.fixed(78));
        plusBox.item(TextNode.of("+").color(0xFF7A95AF).scale(2));
        empty.item(plusBox);
        empty.item(TextNode.of(I18n.get("economy_ld.screen.shop.empty.title")).color(t.ink()));
        if (canManage) { // a visitor can't add listings, so they don't get the hint how to
            empty.item(TextNode.of(I18n.get("economy_ld.screen.shop.empty.line1")).color(t.inkMid()).scale(0.8f));
            empty.item(TextNode.of(I18n.get("economy_ld.screen.shop.empty.line2")).color(t.inkMid()).scale(0.8f));
            Button cta = new Button(254, 36, Component.literal(I18n.get("economy_ld.screen.shop.btn.add_first")),
                    this::openItemPicker);
            cta.style(BTN_PURPLE);
            empty.item(cta);
        }
    }

    private Flex buildRow(Theme t, ShopListing listing, int index, boolean canManage, boolean adminShop,
                          int actionsW, int priceW, int stockW) {
        int zebra = index % 2 == 0 ? t.rowA() : t.rowB();
        Flex row = Flex.row().gap(8).padding(Insets.of(4)).alignItems(Align.CENTER).backgroundFill(zebra);
        row.sizing(Sizing.fill(), Sizing.fixed(ROW_H));

        row.item(itemNameCell(t, listing.itemStack().copyWithCount(1),
                listing.itemStack().getHoverName().getString(), listing.itemStack().getItem().toString()));

        row.item(priceCell(t, listing.priceBuy(), listing.perOp(), buyColor(t), priceW));
        Flex sellCell = row.item(priceCell(t, listing.priceSell(), listing.perOp(), sellColor(t), priceW));
        if (listing.priceSell() != null && listing.dailyLimit() != null && listing.dailyLimit() > 0) {
            long sold = ShopClientState.soldToday(listing.id());
            sellCell.item(TextNode.of(I18n.get("economy_ld.screen.shop.today", String.format(Locale.ROOT, "%,d", sold),
                    String.format(Locale.ROOT, "%,d", listing.dailyLimit())))
                    .color(sold >= listing.dailyLimit() ? t.danger() : t.inkDim()).scale(0.7f));
        }

        String stockText = adminShop || listing.stock() == null ? "∞" : String.format(Locale.ROOT, "%,d", listing.stock());
        row.item(cellC(stockText, stockW, adminShop ? sellColor(t) : t.ink()));

        Flex outerRow = row;
        Flex actions = Flex.row().gap(4).justify(Justify.CENTER).alignItems(Align.CENTER);
        actions.sizing(Sizing.fixed(actionsW), Sizing.content());
        outerRow.item(actions);
        row = actions; // the buttons below land in the fixed-width actions cell
        if (canManage) {
            row.item(Button.of(50, I18n.get("economy_ld.screen.shop.btn.edit"), () -> openEditDialog(listing)).size(50, 20));
            if (!adminShop) {
                row.item(Button.of(60, I18n.get("economy_ld.screen.shop.btn.restock"), () -> openRestockDialog(listing)).size(60, 20));
                // An older server (before 1.0.7) has no TAKE: no button, rather than a click that does nothing.
                if (ClientPlayNetworking.canSend(TakeStockC2SPacket.TYPE)) {
                    Button take = Button.of(52, I18n.get("economy_ld.screen.shop.btn.take"), () -> openTakeDialog(listing));
                    take.size(52, 20).enabled(listing.stock() != null && listing.stock() > 0);
                    take.tooltip(Component.translatable("economy_ld.screen.shop.btn.take_tip"));
                    row.item(take);
                }
            }
            Button remove = Button.of(56, I18n.get("economy_ld.screen.shop.btn.remove"), () -> openRemoveConfirmDialog(listing));
            remove.size(56, 20).style(BTN_DANGER);
            row.item(remove);
        } else {
            boolean any = false;
            if (listing.priceBuy() != null) {
                Button buy = Button.of(50, I18n.get("economy_ld.screen.shop.btn.buy"), () ->
                        ClientPlayNetworking.send(new BuyItemC2SPacket(listing.id(), hasShiftDown() ? 8 : 1)));
                buy.size(50, 20).style(BTN_GREEN);
                buy.tooltip(Component.translatable("economy_ld.screen.shop.bulk_hint"));
                buy.id(PART_BUY + itemKey(listing));
                row.item(buy);
                any = true;
            }
            if (listing.priceSell() != null) {
                Button sell = Button.of(50, I18n.get("economy_ld.screen.shop.btn.sell"), () ->
                        ClientPlayNetworking.send(new SellItemC2SPacket(listing.id(), hasShiftDown() ? 8 : 1)));
                sell.size(50, 20).style(BTN_SELL);
                sell.tooltip(Component.translatable("economy_ld.screen.shop.bulk_hint"));
                sell.id(PART_SELL + itemKey(listing));
                row.item(sell);
                any = true;
            }
            if (!any) row.item(TextNode.of("–").color(t.inkDim()));
        }
        return outerRow;
    }

    private Flex priceCell(Theme t, Long price, int perOp, int activeColor, int width) {
        Flex cell = Flex.column().gap(1).alignItems(Align.CENTER);
        cell.sizing(Sizing.fixed(width), Sizing.content());
        if (price == null) {
            cell.item(TextNode.of("–").color(t.inkDim()).scale(0.95f));
        } else {
            cell.item(TextNode.of(CoinText.amount(price)).color(activeColor).scale(0.95f));
            if (perOp > 1) cell.item(TextNode.of("×" + perOp).color(t.inkDim()).scale(0.7f));
        }
        return cell;
    }

    // ---------------------------------------------------------------- filter / sort (unchanged logic)

    private List<ShopListing> applyFilterAndSort(List<ShopListing> listings) {
        var stream = listings.stream();
        if (activeCat != ItemCategory.ALL) stream = stream.filter(l -> activeCat.matches(l.itemStack()));
        if (!searchQuery.isBlank()) {
            String[] tokens = searchQuery.trim().toLowerCase(Locale.ROOT).split("\\s+");
            stream = stream.filter(l -> {
                for (String token : tokens) {
                    if (token.startsWith("@")) {
                        String ns = token.substring(1);
                        String itemId = l.itemStack().getItem().toString().toLowerCase(Locale.ROOT);
                        String namespace = itemId.contains(":") ? itemId.split(":")[0] : itemId;
                        if (!namespace.contains(ns)) return false;
                    } else if (token.startsWith("#")) {
                        String tagQuery = token.substring(1);
                        boolean tagMatch = l.itemStack().getTags().anyMatch(tag -> {
                            String path = tag.location().getPath().toLowerCase(Locale.ROOT);
                            String full = tag.location().toString().toLowerCase(Locale.ROOT);
                            return path.contains(tagQuery) || full.contains(tagQuery);
                        });
                        if (!tagMatch) return false;
                    } else {
                        String name = l.itemStack().getHoverName().getString().toLowerCase(Locale.ROOT);
                        String id = l.itemStack().getItem().toString().toLowerCase(Locale.ROOT);
                        if (!name.contains(token) && !id.contains(token)) return false;
                    }
                }
                return true;
            });
        }
        stream = switch (sortMode) {
            case NAME -> stream.sorted(Comparator.comparing(l -> l.itemStack().getHoverName().getString()));
            case BUY_PRICE -> stream.sorted(Comparator.comparingLong(l -> l.priceBuy() == null ? Long.MAX_VALUE : l.priceBuy()));
            case SELL_PRICE -> stream.sorted(Comparator.comparingLong(l -> l.priceSell() == null ? Long.MAX_VALUE : l.priceSell()));
            case STOCK -> stream.sorted(Comparator.comparingLong(l -> l.stock() == null ? Long.MAX_VALUE : l.stock()));
        };
        return stream.collect(Collectors.toList());
    }

    // ---------------------------------------------------------------- dialog plumbing

    private Flex dialogPanel(Theme t, float width) {
        Flex panel = Flex.column().gap(10).padding(Insets.of(14));
        panel.sizing(Sizing.fixed(width), Sizing.content());
        panel.background(EcoTheme.panel(t));
        return panel;
    }

    private Flex itemCard(Theme t, ItemStack stack, String line1, String line2) {
        return itemCard(t, stack, line1, Component.literal(line2));
    }

    private Flex itemCard(Theme t, ItemStack stack, String line1, Component line2) {
        Flex card = Flex.row().gap(10).padding(Insets.of(12)).alignItems(Align.CENTER)
                .backgroundFill(t.rowB(), t.hairline(), 1);
        card.sizing(Sizing.fill(), Sizing.content());
        card.item(new BadgedItemNode(stack));
        Flex ct = Flex.column().gap(2);
        ct.item(TextNode.of(line1).color(t.ink()));
        ct.item(TextNode.of(line2).color(t.inkDim()).scale(0.8f));
        card.item(ct);
        return card;
    }

    private enum FieldStyle { ACTIVE, INVALID, DIMMED }

    private record FieldUi(Flex wrap, NumberField input, TextNode suffix) {}

    private FieldUi dialogField(Theme t, Flex row, String title, String hint, long initial, long min, Component suffix,
                                Runnable onChange) {
        Flex field = Flex.column().gap(4);
        field.sizing(Sizing.fixed(215), Sizing.content());
        Flex fh = Flex.row().alignItems(Align.CENTER);
        fh.sizing(Sizing.fill(), Sizing.content());
        fh.item(TextNode.of(title).color(t.inkMid()).scale(0.8f));
        fh.spacer();
        fh.item(TextNode.of(hint).color(t.inkDim()).scale(0.7f));
        field.item(fh);
        Flex wrap = Flex.row().gap(6).padding(Insets.of(3, 6)).alignItems(Align.CENTER);
        wrap.sizing(Sizing.fill(), Sizing.content());
        NumberField input = new NumberField(150, initial, v -> { if (onChange != null) onChange.run(); })
                .range(min, Long.MAX_VALUE);
        // onValue skips text that doesn't parse (blank, out of range); refresh then too, so the preview
        // shows the fallback value() that confirm would send.
        input.onChange(v -> { if (onChange != null && input.invalid()) onChange.run(); });
        input.maxLength(12);
        input.sizing(Sizing.expand(), Sizing.content());
        wrap.item(input);
        TextNode suffixNode = wrap.item(TextNode.of(suffix).color(t.inkDim()).scale(0.8f));
        field.item(wrap);
        row.item(field);
        FieldUi ui = new FieldUi(wrap, input, suffixNode);
        applyFieldStyle(t, ui, FieldStyle.ACTIVE);
        return ui;
    }

    private void applyFieldStyle(Theme t, FieldUi field, FieldStyle style) {
        int stroke = switch (style) {
            case ACTIVE -> 0xFF7E6CE0;
            case INVALID -> 0xFFBB5045;
            case DIMMED -> t.hairline();
        };
        field.wrap().backgroundFill(0x40000000, stroke, 1);
        field.suffix().color(style == FieldStyle.DIMMED ? 0xFF6A7888 : t.inkDim());
    }

    // ---------------------------------------------------------------- restock dialog

    private void openRestockDialog(ShopListing listing) {
        Theme t = canvas.theme();
        var mc = Minecraft.getInstance();
        int inInventory = 0;
        if (mc.player != null) {
            // The 36 main slots only, as the server takes them; worn armor and the off-hand don't count (audit L15).
            for (ItemStack s : mc.player.getInventory().items) {
                if (!s.isEmpty() && ItemStack.isSameItemSameComponents(s, listing.itemStack())) inInventory += s.getCount();
            }
        }
        int maxRestock = inInventory;
        long initialQty = Math.min(64, maxRestock);
        Modal[] modal = new Modal[1];

        Flex panel = dialogPanel(t, 460);
        Flex head = Flex.column().gap(3);
        head.item(TextNode.of(I18n.get("economy_ld.screen.shop.restock.title")).color(t.ink()));
        head.item(TextNode.of(I18n.get("economy_ld.screen.shop.restock.subtitle")).color(t.inkDim()).scale(0.75f));
        panel.item(head);

        String stockLabel = I18n.get("economy_ld.screen.shop.restock.current_stock",
                listing.stock() == null ? "∞" : String.valueOf(listing.stock()));
        Flex card = itemCard(t, listing.itemStack().copyWithCount(1),
                listing.itemStack().getHoverName().getString(), stockLabel);
        // In-inventory count pinned right in the card
        card.spacer();
        Flex inv = Flex.column().gap(2).alignItems(Align.END);
        inv.item(TextNode.of(I18n.get("economy_ld.screen.shop.restock.in_inventory")).color(t.inkDim()).scale(0.7f));
        inv.item(TextNode.of(String.valueOf(maxRestock)).color(t.ink()));
        card.item(inv);
        panel.item(card);

        Flex fh = Flex.row().alignItems(Align.CENTER);
        fh.sizing(Sizing.fill(), Sizing.content());
        fh.item(TextNode.of(I18n.get("economy_ld.screen.shop.restock.add_to_stock")).color(t.inkMid()).scale(0.8f));
        fh.spacer();
        fh.item(TextNode.of(I18n.get("economy_ld.screen.shop.restock.taken_note")).color(t.inkDim()).scale(0.7f));
        panel.item(fh);

        Button addBtn = Button.of(120, I18n.get("economy_ld.screen.shop.restock.add", initialQty), null);
        addBtn.size(120, 24).style(BTN_PURPLE);
        addBtn.enabled(maxRestock > 0);
        Flex inputRow = Flex.row().gap(6).alignItems(Align.CENTER);
        inputRow.sizing(Sizing.fill(), Sizing.content());
        NumberField qtyInput = new NumberField(200, initialQty, null).range(0, maxRestock).step(16);
        qtyInput.maxLength(8);
        // Add mirrors the field. Valid values (typed, chips, scroll/arrows, the snap on focus loss) arrive through
        // onValue; onChange only has to catch edits left invalid, where Add is disabled because the press would
        // blur-snap the field to a different number than the one shown.
        Runnable syncAdd = () -> {
            long q = qtyInput.value();
            addBtn.label(Component.literal(I18n.get("economy_ld.screen.shop.restock.add", q)));
            addBtn.enabled(!qtyInput.invalid() && q > 0);
        };
        qtyInput.onValue(q -> syncAdd.run());
        qtyInput.onChange(s -> { if (qtyInput.invalid()) syncAdd.run(); });
        qtyInput.sizing(Sizing.expand(), Sizing.content());
        inputRow.item(qtyInput);
        panel.item(inputRow);

        Flex chips = Flex.row().gap(6);
        chips.sizing(Sizing.fill(), Sizing.content());
        for (int n : new int[] { 16, 32, 64, 128 }) {
            chips.item(Button.of(52, "+" + n, () -> qtyInput.value(qtyInput.value() + n)).size(52, 22));
        }
        String allLabel = I18n.get("economy_ld.screen.shop.restock.all", maxRestock);
        chips.item(Button.of(Minecraft.getInstance().font.width(allLabel) + 16, allLabel,
                () -> qtyInput.value(maxRestock))
                .size(Minecraft.getInstance().font.width(allLabel) + 16, 22));
        panel.item(chips);

        addBtn.onClick(() -> {
            long qty = qtyInput.value();
            if (qty > 0) ClientPlayNetworking.send(new RestockListingC2SPacket(listing.id(), (int) qty));
            modal[0].close();
        });
        Flex actions = Flex.row().gap(6).justify(Justify.END);
        actions.sizing(Sizing.fill(), Sizing.content());
        actions.item(Button.of(90, I18n.get("economy_ld.screen.shop.btn.cancel"), () -> modal[0].close()).size(90, 24));
        actions.item(addBtn);
        panel.item(actions);

        panel.layoutIn(-1, -1);
        modal[0] = Modal.open(canvas, panel);
        canvas.focus(qtyInput);
    }


    /**
     * TAKE: moves stock back into the owner's inventory — what the shop bought from players, or leftover stock — while
     * the listing, its prices and limits stay. At most what the stock holds and the inventory has room for.
     */
    private void openTakeDialog(ShopListing listing) {
        Theme t = canvas.theme();
        var mc = Minecraft.getInstance();
        long stock = listing.stock() == null ? 0 : listing.stock();
        long space = 0;
        if (mc.player != null) {
            int maxStack = Math.max(1, listing.itemStack().getMaxStackSize());
            for (ItemStack s : mc.player.getInventory().items) {
                if (s.isEmpty()) space += maxStack;
                else if (ItemStack.isSameItemSameComponents(s, listing.itemStack())) space += Math.max(0, maxStack - s.getCount());
            }
        }
        long maxTake = Math.min(stock, space);
        long initialQty = Math.min(64, maxTake);
        Modal[] modal = new Modal[1];

        Flex panel = dialogPanel(t, 460);
        Flex head = Flex.column().gap(3);
        head.item(TextNode.of(I18n.get("economy_ld.screen.shop.take.title")).color(t.ink()));
        head.item(TextNode.of(I18n.get("economy_ld.screen.shop.take.subtitle")).color(t.inkDim()).scale(0.75f));
        panel.item(head);

        Flex card = itemCard(t, listing.itemStack().copyWithCount(1), listing.itemStack().getHoverName().getString(),
                I18n.get("economy_ld.screen.shop.restock.current_stock", String.valueOf(stock)));
        card.spacer();
        Flex room = Flex.column().gap(2).alignItems(Align.END);
        room.item(TextNode.of(I18n.get("economy_ld.screen.shop.take.room")).color(t.inkDim()).scale(0.7f));
        room.item(TextNode.of(String.valueOf(space)).color(space < stock ? t.warning() : t.ink()));
        card.item(room);
        panel.item(card);

        Flex fh = Flex.row().alignItems(Align.CENTER);
        fh.sizing(Sizing.fill(), Sizing.content());
        fh.item(TextNode.of(I18n.get("economy_ld.screen.shop.take.from_stock")).color(t.inkMid()).scale(0.8f));
        fh.spacer();
        fh.item(TextNode.of(I18n.get("economy_ld.screen.shop.take.note")).color(t.inkDim()).scale(0.7f));
        panel.item(fh);

        Button takeBtn = Button.of(120, I18n.get("economy_ld.screen.shop.take.confirm", initialQty), null);
        takeBtn.size(120, 24).style(BTN_PURPLE);
        takeBtn.enabled(maxTake > 0);
        Flex inputRow = Flex.row().gap(6).alignItems(Align.CENTER);
        inputRow.sizing(Sizing.fill(), Sizing.content());
        NumberField qtyInput = new NumberField(200, initialQty, null).range(0, maxTake).step(16);
        qtyInput.maxLength(8);
        // Same contract as the restock dialog: valid values arrive through onValue, invalid edits disable the button.
        Runnable syncTake = () -> {
            long q = qtyInput.value();
            takeBtn.label(Component.literal(I18n.get("economy_ld.screen.shop.take.confirm", q)));
            takeBtn.enabled(!qtyInput.invalid() && q > 0);
        };
        qtyInput.onValue(q -> syncTake.run());
        qtyInput.onChange(v -> { if (qtyInput.invalid()) syncTake.run(); });
        qtyInput.sizing(Sizing.expand(), Sizing.content());
        inputRow.item(qtyInput);
        panel.item(inputRow);

        Flex chips = Flex.row().gap(6);
        chips.sizing(Sizing.fill(), Sizing.content());
        for (int n : new int[] { 16, 32, 64, 128 }) {
            chips.item(Button.of(52, "+" + n, () -> qtyInput.value(qtyInput.value() + n)).size(52, 22));
        }
        String allLabel = I18n.get("economy_ld.screen.shop.restock.all", maxTake);
        chips.item(Button.of(mc.font.width(allLabel) + 16, allLabel, () -> qtyInput.value(maxTake))
                .size(mc.font.width(allLabel) + 16, 22));
        panel.item(chips);

        takeBtn.onClick(() -> {
            long qty = qtyInput.value();
            if (qty > 0) ClientPlayNetworking.send(new TakeStockC2SPacket(listing.id(), (int) Math.min(Integer.MAX_VALUE, qty)));
            modal[0].close();
        });
        Flex actions = Flex.row().gap(6).justify(Justify.END);
        actions.sizing(Sizing.fill(), Sizing.content());
        actions.item(Button.of(90, I18n.get("economy_ld.screen.shop.btn.cancel"), () -> modal[0].close()).size(90, 24));
        actions.item(takeBtn);
        panel.item(actions);

        panel.layoutIn(-1, -1);
        modal[0] = Modal.open(canvas, panel);
        canvas.focus(qtyInput);
    }

    // ---------------------------------------------------------------- edit / new-listing form (shared shape)

    private void openEditDialog(ShopListing listing) {
        openListingForm(canvas.theme(), listing.itemStack().copyWithCount(1),
                I18n.get("economy_ld.screen.shop.edit.title"),
                listing.priceBuy() == null ? 0 : listing.priceBuy(),
                listing.priceSell() == null ? 0 : listing.priceSell(),
                listing.perOp(),
                listing.buyCap() == null ? 0 : listing.buyCap(),
                listing.dailyLimit() == null ? 0 : listing.dailyLimit(),
                I18n.get("economy_ld.screen.shop.edit.in_stock",
                        listing.stock() == null ? "∞" : "x" + listing.stock()),
                null,
                (buy, sell, perOp, buyCap, dailyLimit) -> ClientPlayNetworking.send(new UpdateListingC2SPacket(
                        listing.id(), buy > 0 ? buy : null, sell > 0 ? sell : null,
                        (int) Math.min(Integer.MAX_VALUE, perOp), buyCap > 0 ? buyCap : null,
                        dailyLimit > 0 ? dailyLimit : null)));
    }

    private void openPriceDialog(ItemStack selectedStack) {
        var mc = Minecraft.getInstance();
        openListingForm(canvas.theme(), selectedStack,
                I18n.get("economy_ld.screen.shop.dialog.new_listing"),
                0, 0, 1, 256, ShopClientState.isAdminShop(activeShopId()) ? 64 : 0,
                I18n.get("economy_ld.screen.shop.price.zero_stock"),
                this::openItemPicker,
                (buy, sell, perOp, buyCap, dailyLimit) -> {
                    if (mc.level == null) return;
                    // The picker merges inventory slots, so the count can exceed 99, which the item codec refuses to save.
                    if (!(selectedStack.copyWithCount(1).saveOptional(mc.level.registryAccess()) instanceof CompoundTag itemNbt)) return;
                    ClientPlayNetworking.send(new AddListingC2SPacket(activeShopId(), itemNbt,
                            buy > 0 ? buy : null, sell > 0 ? sell : null,
                            (int) Math.min(Integer.MAX_VALUE, perOp), buyCap > 0 ? buyCap : null,
                            dailyLimit > 0 ? dailyLimit : null));
                });
    }

    private interface ListingSubmit { void submit(long buy, long sell, long perOp, long buyCap, long dailyLimit); }

    private void openListingForm(Theme t, ItemStack stack, String title, long buy0, long sell0,
                                 long perOp0, long buyCap0, long dailyLimit0, String cardLine2,
                                 Runnable onBack, ListingSubmit onConfirm) {
        Modal[] modal = new Modal[1];
        // Admin shops have no stock, so no buy cap: the per-player daily limit is what bounds their buying.
        boolean adminShop = ShopClientState.isAdminShop(activeShopId());

        Flex panel = dialogPanel(t, 480);
        Flex head = Flex.row().gap(6).alignItems(Align.CENTER);
        head.sizing(Sizing.fill(), Sizing.content());
        Flex ht = Flex.column().gap(2);
        ht.item(TextNode.of(title).color(t.ink()));
        ht.item(TextNode.of(stack.getItem().toString().toUpperCase(Locale.ROOT)).color(t.inkDim()).scale(0.75f));
        head.item(ht);
        head.spacer();
        if (onBack != null) {
            head.item(Button.of(70, "◀ " + I18n.get("economy_ld.screen.shop.btn.back"),
                    () -> { modal[0].close(); onBack.run(); }).size(70, 22));
        }
        head.item(Button.icon(24, Icons::close, () -> modal[0].close()).size(24, 22));
        panel.item(head);

        panel.item(itemCard(t, stack, stack.getHoverName().getString(), cardLine2));

        TextNode previewLine1 = TextNode.of("").color(buyColor(t)).scale(0.8f);
        TextNode previewLine2 = TextNode.of("").color(sellColor(t)).scale(0.8f);
        TextNode errorText = TextNode.of("").color(t.danger()).scale(0.8f);
        // 0 buy, 1 sell, 2 per-op, 3 daily limit, 4 buy cap (player shops only).
        FieldUi[] fields = new FieldUi[5];
        java.util.function.ToLongFunction<Integer> value = i -> fields[i] == null ? 0L : fields[i].input().value();
        Runnable refreshPreview = () -> {
            long buy = value.applyAsLong(0), sell = value.applyAsLong(1);
            long perOp = value.applyAsLong(2), dailyLimit = value.applyAsLong(3), buyCap = value.applyAsLong(4);
            boolean valid = buy > 0 || sell > 0;
            applyFieldStyle(t, fields[0], buy > 0 ? FieldStyle.ACTIVE : FieldStyle.INVALID);
            applyFieldStyle(t, fields[1], sell > 0 ? FieldStyle.ACTIVE : FieldStyle.INVALID);
            applyFieldStyle(t, fields[2], FieldStyle.ACTIVE);
            applyFieldStyle(t, fields[3], sell > 0 ? FieldStyle.ACTIVE : FieldStyle.DIMMED);
            if (fields[4] != null) applyFieldStyle(t, fields[4], sell > 0 ? FieldStyle.ACTIVE : FieldStyle.DIMMED);
            previewLine1.text(buy > 0 ? Component.translatable("economy_ld.screen.shop.preview.buy", perOp,
                    CoinText.amount(buy)) : Component.empty());
            Component sellLine = Component.empty();
            if (sell > 0) {
                sellLine = Component.translatable("economy_ld.screen.shop.preview.sell", perOp, CoinText.amount(sell))
                        .append(!adminShop && buyCap > 0
                                ? Component.translatable("economy_ld.screen.shop.preview.up_to", buyCap) : Component.empty())
                        .append(dailyLimit > 0
                                ? Component.translatable("economy_ld.screen.shop.preview.per_day", dailyLimit)
                                : adminShop ? Component.translatable("economy_ld.screen.shop.preview.not_buying")
                                : Component.empty());
            }
            previewLine2.text(sellLine);
            errorText.text(valid ? "" : I18n.get("economy_ld.screen.shop.err.set_price"));
        };

        Flex row1 = Flex.row().gap(12);
        row1.sizing(Sizing.fill(), Sizing.content());
        fields[0] = dialogField(t, row1, I18n.get("economy_ld.screen.shop.field.buy_price"),
                I18n.get("economy_ld.screen.shop.field.buy_price_hint"), buy0, 0, CoinText.icon(), refreshPreview);
        fields[1] = dialogField(t, row1, I18n.get("economy_ld.screen.shop.field.sell_price"),
                I18n.get("economy_ld.screen.shop.field.sell_price_hint"), sell0, 0, CoinText.icon(), refreshPreview);
        panel.item(row1);
        Flex row2 = Flex.row().gap(12);
        row2.sizing(Sizing.fill(), Sizing.content());
        fields[2] = dialogField(t, row2, I18n.get("economy_ld.screen.shop.field.per_op"),
                I18n.get("economy_ld.screen.shop.field.per_op_hint"), perOp0, 1, Component.literal("x"), refreshPreview);
        fields[2].input().range(1, ShopNetworking.MAX_PER_OP); // the server's limit, so the preview never promises more
        fields[3] = dialogField(t, row2, I18n.get("economy_ld.screen.shop.field.daily_limit"),
                I18n.get(adminShop ? "economy_ld.screen.shop.field.daily_limit_hint_admin"
                        : "economy_ld.screen.shop.field.daily_limit_hint"), dailyLimit0, 0,
                Component.translatable("economy_ld.screen.shop.field.suffix_per_day"), refreshPreview);
        panel.item(row2);
        if (!adminShop) {
            Flex row3 = Flex.row().gap(12);
            row3.sizing(Sizing.fill(), Sizing.content());
            fields[4] = dialogField(t, row3, I18n.get("economy_ld.screen.shop.field.buy_cap"),
                    I18n.get("economy_ld.screen.shop.field.buy_cap_hint"), buyCap0, 0,
                    Component.translatable("economy_ld.screen.shop.field.suffix_max"), refreshPreview);
            panel.item(row3);
        }

        Flex summary = Flex.column().gap(4).padding(Insets.of(8)).backgroundFill(t.rowB(), t.hairline(), 1);
        summary.sizing(Sizing.fill(), Sizing.content());
        summary.item(previewLine1);
        summary.item(previewLine2);
        panel.item(summary);
        panel.item(errorText);
        refreshPreview.run();

        Flex actions = Flex.row().gap(6).justify(Justify.END);
        actions.sizing(Sizing.fill(), Sizing.content());
        actions.item(Button.of(90, I18n.get("economy_ld.screen.shop.btn.cancel"), () -> modal[0].close()).size(90, 24));
        Button confirm = Button.of(108, I18n.get("economy_ld.screen.shop.btn.confirm"), () -> {
            long buy = fields[0].input().value(), sell = fields[1].input().value();
            if (buy <= 0 && sell <= 0) {
                errorText.text(I18n.get("economy_ld.screen.shop.err.set_price"));
                return;
            }
            long perOp = value.applyAsLong(2), dailyLimit = value.applyAsLong(3);
            // An admin shop keeps whatever cap it had (unused); a player shop sends its field.
            long buyCap = fields[4] != null ? value.applyAsLong(4) : buyCap0;
            onConfirm.submit(buy, sell, perOp, buyCap, dailyLimit);
            modal[0].close();
        });
        confirm.size(108, 24).style(BTN_PURPLE);
        actions.item(confirm);
        panel.item(actions);

        panel.layoutIn(-1, -1);
        modal[0] = Modal.open(canvas, panel);
    }

    // ---------------------------------------------------------------- item picker

    /** A clickable inventory slot (same shape as AuctionScreen's; purple hover for the shop). */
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
                    .fill(hovered ? 0x449C7AE8 : 0x22000000)
                    .stroke(hovered ? 0xFFA98BE8 : 0xFF3A4150, 1));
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
        Modal[] modal = new Modal[1];

        Flex panel = dialogPanel(t, 420);
        Flex head = Flex.row().alignItems(Align.CENTER);
        head.sizing(Sizing.fill(), Sizing.content());
        Flex ht = Flex.column().gap(2);
        ht.item(TextNode.of(I18n.get("economy_ld.screen.shop.dialog.new_listing")).color(t.ink()));
        ht.item(TextNode.of(I18n.get("economy_ld.screen.shop.picker.subtitle")).color(t.inkDim()).scale(0.75f));
        head.item(ht);
        head.spacer();
        head.item(Button.icon(24, Icons::close, () -> modal[0].close()).size(24, 22));
        panel.item(head);

        Flex body = Flex.column().padding(Insets.of(8)).backgroundFill(t.rowB(), t.hairline(), 1);
        body.sizing(Sizing.fill(), Sizing.content());
        if (slots.isEmpty()) {
            body.item(TextNode.of(I18n.get("economy_ld.screen.shop.picker.empty")).color(t.inkDim()));
        } else {
            Grid grid = new Grid(9).cell(38, 38).gap(2).cellAlign(Align.CENTER);
            for (ItemStack s : slots) {
                grid.item(new ItemButton(s, () -> { modal[0].close(); openPriceDialog(s); }));
            }
            body.item(grid);
        }
        panel.item(body);

        Flex actions = Flex.row().justify(Justify.END);
        actions.sizing(Sizing.fill(), Sizing.content());
        actions.item(Button.of(90, I18n.get("economy_ld.screen.shop.btn.cancel"), () -> modal[0].close()).size(90, 24));
        panel.item(actions);

        panel.layoutIn(-1, -1);
        modal[0] = Modal.open(canvas, panel);
    }

    // ---------------------------------------------------------------- sales history

    private static final float SALE_ROW_H = 28;
    private static final java.time.format.DateTimeFormatter SALE_TIME = java.time.format.DateTimeFormatter
            .ofPattern("dd.MM HH:mm").withZone(java.time.ZoneId.systemDefault());

    /** SALES: what players bought from and sold to this shop. Opens at once; the rows come with the server's answer. */
    private void openSalesDialog() {
        Theme t = canvas.theme();
        Modal[] modal = new Modal[1];
        Flex panel = dialogPanel(t, 560);
        Flex head = Flex.row().alignItems(Align.CENTER);
        head.sizing(Sizing.fill(), Sizing.content());
        Flex ht = Flex.column().gap(3);
        ht.item(TextNode.of(I18n.get("economy_ld.screen.shop.sales.title")).color(t.ink()));
        ht.item(TextNode.of(I18n.get("economy_ld.screen.shop.sales.subtitle")).color(t.inkDim()).scale(0.75f));
        head.item(ht);
        head.spacer();
        head.item(Button.icon(24, Icons::close, () -> modal[0].close()).size(24, 22));
        panel.item(head);

        Flex body = Flex.column().gap(6);
        body.sizing(Sizing.fill(), Sizing.fixed(230));
        body.item(TextNode.of(I18n.get("economy_ld.screen.shop.sales.loading")).color(t.inkDim()).scale(0.8f));
        panel.item(body);

        panel.layoutIn(-1, -1);
        ShopClientState.takeSales(activeShopId()); // drop an answer to an earlier, closed window
        modal[0] = Modal.open(canvas, panel);
        salesBody = body;
        salesPanel = panel;
        modal[0].onClose(() -> {
            if (salesBody == body) {
                salesBody = null;
                salesPanel = null;
            }
        });
        ClientPlayNetworking.send(new ShopSalesC2SPacket());
    }

    private void fillSales(Flex body, ShopSalesS2CPacket sales) {
        Theme t = canvas.theme();
        body.clear();
        Flex totals = Flex.row().gap(14).alignItems(Align.CENTER);
        totals.sizing(Sizing.fill(), Sizing.content());
        totals.item(TextNode.of(I18n.get("economy_ld.screen.shop.sales.last_days", sales.totalDays())).color(t.inkMid()).scale(0.8f));
        totals.item(TextNode.of(Component.translatable("economy_ld.screen.shop.sales.earned", CoinText.amount(sales.earned())))
                .color(buyColor(t)).scale(0.8f));
        totals.item(TextNode.of(Component.translatable("economy_ld.screen.shop.sales.paid", CoinText.amount(sales.paid())))
                .color(sellColor(t)).scale(0.8f));
        body.item(totals);

        if (sales.sales().isEmpty()) {
            body.item(TextNode.of(I18n.get("economy_ld.screen.shop.sales.empty")).color(t.inkDim()).scale(0.8f));
        } else {
            VirtualList<ShopSale> list = new VirtualList<>(100, 100, SALE_ROW_H + 2, (sale, index, rowWidth) -> {
                Flex row = buildSaleRow(t, sale, index);
                row.layoutIn(rowWidth, SALE_ROW_H);
                return row;
            });
            list.barWidth(10).wheelStep(SALE_ROW_H + 2);
            list.sizing(Sizing.fill(), Sizing.expand());
            body.item(list);
            list.items(sales.sales());
        }
        if (sales.keepDays() > 0) {
            body.item(TextNode.of(I18n.get("economy_ld.screen.shop.sales.kept", sales.sales().size(), sales.keepDays()))
                    .color(t.inkDim()).scale(0.7f));
        }
    }

    private Flex buildSaleRow(Theme t, ShopSale sale, int index) {
        Flex row = Flex.row().gap(8).padding(Insets.of(2, 6)).alignItems(Align.CENTER)
                .backgroundFill(index % 2 == 0 ? t.rowA() : t.rowB());
        row.sizing(Sizing.fill(), Sizing.fixed(SALE_ROW_H));
        row.item(cell(SALE_TIME.format(java.time.Instant.ofEpochSecond(sale.timestamp())), 66, t.inkMid()));
        row.item(new BadgedItemNode(sale.item()));
        String item = sale.item().isEmpty() ? I18n.get("economy_ld.screen.shop.sales.unknown_item")
                : sale.item().getHoverName().getString();
        Label what = cell(String.format(Locale.ROOT, "%,d × %s", sale.items(), item), 60, t.ink());
        what.sizing(Sizing.expand(), Sizing.content());
        row.item(what);
        String player = sale.player().isEmpty() ? "?" : sale.player();
        row.item(cell(I18n.get(sale.bought() ? "economy_ld.screen.shop.sales.bought_by"
                : "economy_ld.screen.shop.sales.sold_by", player), 150, t.inkMid()));
        Label coins = Label.of(100, Component.literal(sale.bought() ? "+" : "−").append(CoinText.amount(sale.coins())));
        row.item(coins.color(sale.bought() ? buyColor(t) : sellColor(t)).scale(0.95f).align(TextNode.Align.RIGHT));
        return row;
    }

    // ---------------------------------------------------------------- remove confirm

    private void openRemoveConfirmDialog(ShopListing listing) {
        Theme t = canvas.theme();
        Modal[] modal = new Modal[1];
        Flex panel = dialogPanel(t, 400);

        Flex head = Flex.column().gap(3).padding(Insets.of(10, 12, 8, 16));
        head.sizing(Sizing.fill(), Sizing.content());
        head.background(r -> {
            CanvasGroup bg = new CanvasGroup();
            bg.add(Shapes.rect(0, 0, r.width(), r.height()).fill(0xFF1A1010));
            bg.add(Shapes.rect(0, 0, 3, r.height()).fill(t.danger()));
            return bg;
        });
        head.item(TextNode.of(I18n.get("economy_ld.screen.shop.remove.title")).color(0xFFE85050));
        head.item(TextNode.of(I18n.get("economy_ld.screen.shop.remove.subtitle")).color(0xFF8A6060).scale(0.8f));
        panel.item(head);

        MutableComponent summary = listing.stock() != null
                ? Component.translatable("economy_ld.screen.shop.remove.summary.stock", listing.stock())
                : Component.translatable("economy_ld.screen.shop.remove.summary.stock_inf");
        if (listing.priceBuy() != null) summary.append("  ·  ").append(Component.translatable(
                "economy_ld.screen.shop.remove.summary.buy", CoinText.amount(listing.priceBuy())));
        if (listing.priceSell() != null) summary.append("  ·  ").append(Component.translatable(
                "economy_ld.screen.shop.remove.summary.sell", CoinText.amount(listing.priceSell())));
        panel.item(itemCard(t, listing.itemStack().copyWithCount(1),
                listing.itemStack().getHoverName().getString(), summary));

        Flex actions = Flex.row().gap(8).justify(Justify.END);
        actions.sizing(Sizing.fill(), Sizing.content());
        actions.item(Button.of(90, I18n.get("economy_ld.screen.shop.btn.cancel"), () -> modal[0].close()).size(90, 24));
        Button remove = Button.of(90, I18n.get("economy_ld.screen.shop.btn.remove"), () -> {
            ClientPlayNetworking.send(new RemoveListingC2SPacket(listing.id()));
            modal[0].close();
        });
        remove.size(90, 24).style(BTN_DANGER);
        actions.item(remove);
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

    /** Icon + two ellipsizing lines; expands to absorb a squeezed row. */
    private Flex itemNameCell(Theme t, ItemStack stack, String line1, String line2) {
        Flex cellFlex = Flex.row().gap(6).alignItems(Align.CENTER);
        cellFlex.sizing(Sizing.expand(), Sizing.content());
        cellFlex.item(new BadgedItemNode(stack));
        Flex txt = Flex.column().gap(1);
        txt.sizing(Sizing.expand(), Sizing.content());
        Label name = txt.item(Label.of(40, line1).color(t.ink()));
        name.sizing(Sizing.fill(), Sizing.content());
        Label id = txt.item(Label.of(40, line2).color(t.inkDim()).scale(0.75f));
        id.sizing(Sizing.fill(), Sizing.content());
        cellFlex.item(txt);
        return cellFlex;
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
        LAYOUT.resize(canvas, root);
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        int sv = ShopClientState.getSyncVersion();
        if (sv != lastSyncVersion) {
            lastSyncVersion = sv;
            refreshContent();
        }
        if (salesBody != null && salesPanel != null) {
            ShopSalesS2CPacket sales = ShopClientState.takeSales(activeShopId());
            if (sales != null) {
                fillSales(salesBody, sales);
                salesPanel.layoutIn(-1, -1);
            }
        }
    }
}
