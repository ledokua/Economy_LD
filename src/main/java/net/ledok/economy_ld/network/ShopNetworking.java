package net.ledok.economy_ld.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.network.packet.c2s.AddListingC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.BuyItemC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.RemoveListingC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.RestockListingC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.SellItemC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.ShopSalesC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.TakeStockC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.UpdateListingC2SPacket;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity;
import net.ledok.economy_ld.network.packet.s2c.ShopListingsSyncS2CPacket;
import net.ledok.economy_ld.network.packet.s2c.ShopSalesS2CPacket;
import net.ledok.economy_ld.screen.ShopBrowseScreenHandler;
import net.ledok.economy_ld.shop.ShopListing;
import net.ledok.economy_ld.util.ItemStackSerializationUtil;
import net.ledok.economy_ld.util.ActionLimiter;
import net.ledok.economy_ld.util.InventoryOps;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class ShopNetworking {
    /** Cap on operations per buy/sell packet — bulk buying goes through ops, not raw quantities. */
    private static final int MAX_OPS = 64;
    /** Upper bound on listing prices so fee/total math can never overflow a long. */
    private static final long MAX_PRICE = 1_000_000_000_000L;

    private ShopNetworking() {
    }

    public static void registerPayloadTypes() {
        PayloadTypeRegistry.playS2C().register(ShopListingsSyncS2CPacket.TYPE, ShopListingsSyncS2CPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(BuyItemC2SPacket.TYPE, BuyItemC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SellItemC2SPacket.TYPE, SellItemC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(AddListingC2SPacket.TYPE, AddListingC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(UpdateListingC2SPacket.TYPE, UpdateListingC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RemoveListingC2SPacket.TYPE, RemoveListingC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RestockListingC2SPacket.TYPE, RestockListingC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(TakeStockC2SPacket.TYPE, TakeStockC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(ShopSalesC2SPacket.TYPE, ShopSalesC2SPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(ShopSalesS2CPacket.TYPE, ShopSalesS2CPacket.CODEC);
    }

    // Receiver bodies already run on the server thread; only DB future callbacks hop back with execute().
    /** Most items one buy or sell operation may hold: an inventory and a half of stacks of 64. */
    public static final int MAX_PER_OP = 3456;

    public static void registerServerReceivers() {
        ServerPlayNetworking.registerGlobalReceiver(BuyItemC2SPacket.TYPE, (payload, context) -> {
            if (!ActionLimiter.allow(context.player(), ActionLimiter.Kind.SHOP)
                    || !EconomyManager.getInstance().acceptsActionFrom(context.player())) {
                return;
            }
            ShopBrowseScreenHandler menu = activeMenu(context.player());
            if (menu == null) {
                reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.shop_closed");
                return;
            }
            // The packet's quantity is a count of OPERATIONS; item count and price
            // are derived server-side from the listing so a modified client cannot
            // buy more items than it pays for.
            int ops = Math.max(1, Math.min(MAX_OPS, payload.quantity()));
            EconomyManager.getInstance().getListings(menu.getShopId()).whenComplete((listings, error) ->
                    EconomyManager.onServer(context.server(), () -> {
                        if (error != null) {
                            failed(context.player(), error, "Failed to load listings of shop " + menu.getShopId() + " for a purchase");
                            return;
                        }
                        listings.stream().filter(l -> l.id().equals(payload.listingId())).findFirst().ifPresentOrElse(listing -> {
                            Component item = EcoNotices.item(listing.itemStack());
                            if (listing.priceBuy() == null || listing.priceBuy() > MAX_PRICE
                                    || !menu.shownTerms().current(listing, System.currentTimeMillis())) {
                                staleListing(context.player(), menu, "economy_ld.screen.shop.toast.listing_changed", item);
                                return;
                            }
                            int perOp = Math.max(1, listing.perOp());
                            long items = (long) perOp * ops;
                            long price = listing.priceBuy() * ops;
                            if (!menu.isAdminShop() && listing.stock() != null && listing.stock() < items) {
                                reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.out_of_stock",
                                        item, EcoNotices.count(listing.stock()));
                                return;
                            }
                            EconomyManager.getInstance().buyItem(listing.id(), context.player().getUUID(), context.player().getName().getString(), ops, perOp, listing.priceBuy())
                                    .whenComplete((success, err2) -> EconomyManager.onServer(context.server(), () -> {
                                        if (err2 != null) {
                                            failed(context.player(), err2, "Shop purchase failed on listing " + listing.id());
                                            return;
                                        }
                                        if (Boolean.TRUE.equals(success)) {
                                            // What doesn't fit is mailed, never dropped: 64 ops can be hundreds of stacks (audit L12).
                                            long mailed = InventoryOps.giveOrMailOverflow(context.server(), context.player().getUUID(), listing.itemStack(), items);
                                            playSuccess(context.player());
                                            net.ledok.economy_ld.api.EconomyEvents.firePurchase(context.player(),
                                                    menu.getShopId(), menu.isAdminShop(), listing.itemStack(), items, price);
                                            EcoNotices.toast(context.player(), Severity.SUCCESS, "economy_ld.screen.shop.toast.bought",
                                                    EcoNotices.count(items), item, EcoNotices.money(price));
                                            mailedItems(context.server(), context.player(), listing.itemStack(), mailed);
                                            syncShop(context.player(), menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
                                            return;
                                        }
                                        explainBuyFailure(context.player(), menu, listing, perOp, items, price);
                                    }));
                        }, () -> staleListing(context.player(), menu, "economy_ld.screen.shop.toast.listing_gone"));
                    }));
        });

        ServerPlayNetworking.registerGlobalReceiver(SellItemC2SPacket.TYPE, (payload, context) -> {
            if (!ActionLimiter.allow(context.player(), ActionLimiter.Kind.SHOP)
                    || !EconomyManager.getInstance().acceptsActionFrom(context.player())) {
                return;
            }
            ShopBrowseScreenHandler menu = activeMenu(context.player());
            if (menu == null) {
                reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.shop_closed");
                return;
            }
            int ops = Math.max(1, Math.min(MAX_OPS, payload.quantity()));
            EconomyManager.getInstance().getListings(menu.getShopId()).whenComplete((listings, error) ->
                    EconomyManager.onServer(context.server(), () -> {
                        if (error != null) {
                            failed(context.player(), error, "Failed to load listings of shop " + menu.getShopId() + " for a sale");
                            return;
                        }
                        listings.stream().filter(l -> l.id().equals(payload.listingId())).findFirst().ifPresentOrElse(listing -> {
                            Component item = EcoNotices.item(listing.itemStack());
                            if (listing.priceSell() == null || listing.priceSell() > MAX_PRICE
                                    || !menu.shownTerms().current(listing, System.currentTimeMillis())) {
                                staleListing(context.player(), menu, "economy_ld.screen.shop.toast.listing_changed", item);
                                return;
                            }
                            int perOp = Math.max(1, listing.perOp());
                            long itemsWanted = (long) perOp * ops;
                            if (itemsWanted > Integer.MAX_VALUE) {
                                return;
                            }
                            int items = (int) itemsWanted;
                            long price = listing.priceSell() * ops;

                            // Take the items BEFORE crediting money. Removal happens
                            // synchronously on the main thread, so a second sell packet
                            // for the same items finds an empty inventory instead of
                            // getting paid twice.
                            if (!stillTrading(context.player(), menu)) {
                                return;
                            }
                            int removed = InventoryOps.removeMatchingItems(context.player(), listing.itemStack(), items);
                            if (removed < items) {
                                long dropped = removed > 0
                                        ? InventoryOps.giveOrDrop(context.player(), listing.itemStack(), removed)
                                        : 0L;
                                context.player().inventoryMenu.sendAllDataToRemote();
                                reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.not_enough",
                                        EcoNotices.count(items), item);
                                EcoNotices.droppedItems(context.player(), dropped);
                                return;
                            }
                            context.player().inventoryMenu.sendAllDataToRemote();

                            EconomyManager.getInstance().sellItem(listing.id(), context.player().getUUID(), context.player().getName().getString(), ops, perOp, listing.priceSell())
                                    .whenComplete((success, err2) -> EconomyManager.onServer(context.server(), () -> {
                                        if (err2 != null || !Boolean.TRUE.equals(success)) {
                                            // Sale failed — give the items back.
                                            long mailed = InventoryOps.giveOrMailOverflow(context.server(), context.player().getUUID(), listing.itemStack(), items);
                                            if (err2 != null) {
                                                failed(context.player(), err2, "Shop sale failed on listing " + listing.id());
                                                mailedItems(context.server(), context.player(), listing.itemStack(), mailed);
                                                return;
                                            }
                                            explainSellFailure(context.player(), menu, listing, perOp, items, mailed);
                                            return;
                                        }
                                        playSuccess(context.player());
                                        EcoNotices.toast(context.player(), Severity.SUCCESS, "economy_ld.screen.shop.toast.sold",
                                                EcoNotices.count(items), item, EcoNotices.money(price));
                                        syncShop(context.player(), menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
                                    }));
                        }, () -> staleListing(context.player(), menu, "economy_ld.screen.shop.toast.listing_gone"));
                    }));
        });

        ServerPlayNetworking.registerGlobalReceiver(AddListingC2SPacket.TYPE, (payload, context) -> {
            if (!ActionLimiter.allow(context.player(), ActionLimiter.Kind.SHOP)
                    || !EconomyManager.getInstance().acceptsActionFrom(context.player())) {
                return;
            }
            ShopBrowseScreenHandler menu = activeMenu(context.player());
            if (!canManage(context.player(), menu)) {
                return;
            }
            ItemStack item = ItemStack.parseOptional(context.player().registryAccess(), payload.itemNbt());
            if (item.isEmpty()) {
                reject(context.player(), Severity.ERROR, "economy_ld.screen.toast.invalid_item");
                return;
            }
            Long buy = normalizePrice(payload.priceBuy());
            Long sell = normalizePrice(payload.priceSell());
            if (buy == null && sell == null) {
                reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.no_price");
                return;
            }
            // Bounds on what one shop sends its visitors in one packet (audit M5).
            var shopConfig = EconomyManager.getInstance().getConfig().shop;
            if (ItemStackSerializationUtil.savedSize(item, context.player().registryAccess()) > shopConfig.maxListingItemBytes) {
                reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.item_too_large", EcoNotices.item(item));
                return;
            }
            EconomyManager.getInstance().getListings(menu.getShopId())
                    .thenCompose(existing -> {
                        if (existing.size() >= shopConfig.maxListingsPerShop) {
                            return CompletableFuture.failedFuture(new TooManyListings(existing.size()));
                        }
                        return EconomyManager.getInstance().addListing(menu.getShopId(), item, buy, sell,
                                normalizePerOp(payload.perOp()), normalizeCap(payload.buyCap()), normalizeCap(payload.dailyLimit()));
                    })
                    .whenComplete((ignored, error) -> EconomyManager.onServer(context.server(), () -> {
                        if (error != null && unwrap(error) instanceof TooManyListings) {
                            reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.too_many_listings",
                                    EcoNotices.count(shopConfig.maxListingsPerShop));
                            return;
                        }
                        if (error != null) {
                            failed(context.player(), error, "Failed to add a listing to shop " + menu.getShopId());
                            return;
                        }
                        playSuccess(context.player());
                        EcoNotices.toast(context.player(), Severity.SUCCESS, "economy_ld.screen.shop.toast.listing_added",
                                EcoNotices.item(item));
                        syncShop(context.player(), menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
                    }));
        });

        ServerPlayNetworking.registerGlobalReceiver(UpdateListingC2SPacket.TYPE, (payload, context) -> {
            if (!ActionLimiter.allow(context.player(), ActionLimiter.Kind.SHOP)
                    || !EconomyManager.getInstance().acceptsActionFrom(context.player())) {
                return;
            }
            ShopBrowseScreenHandler menu = activeMenu(context.player());
            if (!canManage(context.player(), menu)) {
                return;
            }
            Long buy = normalizePrice(payload.priceBuy());
            Long sell = normalizePrice(payload.priceSell());
            if (buy == null && sell == null) {
                reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.no_price");
                return;
            }
            EconomyManager.getInstance().getListings(menu.getShopId()).whenComplete((listings, error) ->
                    EconomyManager.onServer(context.server(), () -> {
                        if (error != null) {
                            failed(context.player(), error, "Failed to load listings of shop " + menu.getShopId() + " for an update");
                            return;
                        }
                        listings.stream().filter(l -> l.id().equals(payload.listingId())).findFirst().ifPresentOrElse(listing ->
                                EconomyManager.getInstance().updateListing(listing.id(), buy, sell, normalizePerOp(payload.perOp()),
                                        normalizeCap(payload.buyCap()), normalizeCap(payload.dailyLimit()))
                                        .whenComplete((ignored, err2) -> EconomyManager.onServer(context.server(), () -> {
                                            if (err2 != null) {
                                                failed(context.player(), err2, "Failed to update shop listing " + listing.id());
                                                return;
                                            }
                                            playSuccess(context.player());
                                            EcoNotices.toast(context.player(), Severity.SUCCESS, "economy_ld.screen.shop.toast.listing_updated",
                                                    EcoNotices.item(listing.itemStack()));
                                            syncShop(context.player(), menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
                                            syncOtherVisitors(context.player(), menu.getShopId());
                                        })),
                                () -> staleListing(context.player(), menu, "economy_ld.screen.shop.toast.listing_gone"));
                    }));
        });

        ServerPlayNetworking.registerGlobalReceiver(RemoveListingC2SPacket.TYPE, (payload, context) -> {
            if (!ActionLimiter.allow(context.player(), ActionLimiter.Kind.SHOP)
                    || !EconomyManager.getInstance().acceptsActionFrom(context.player())) {
                return;
            }
            ShopBrowseScreenHandler menu = activeMenu(context.player());
            if (!canManage(context.player(), menu)) {
                return;
            }
            ServerPlayer player = context.player();
            // One transaction reads the stock and deletes the row, so a double click or a sale racing
            // the removal can never hand the same stock out twice.
            EconomyManager.getInstance().removeListingReturningStock(menu.getShopId(), payload.listingId())
                    .whenComplete((removed, error) -> EconomyManager.onServer(context.server(), () -> {
                        if (error != null) {
                            failed(player, error, "Failed to remove shop listing " + payload.listingId());
                            return;
                        }
                        if (removed.isEmpty()) {
                            staleListing(player, menu, "economy_ld.screen.shop.toast.listing_gone");
                            return;
                        }
                        ShopListing listing = removed.get();
                        long stock = listing.stock() == null ? 0L : Math.max(0L, listing.stock());
                        long mailed = InventoryOps.giveOrMailOverflow(context.server(), player.getUUID(), listing.itemStack(), stock);
                        Component item = EcoNotices.item(listing.itemStack());
                        Component body = stock > 0L
                                ? Component.translatable("economy_ld.screen.shop.toast.listing_removed.body_returned", item, EcoNotices.count(stock))
                                : Component.translatable("economy_ld.screen.shop.toast.listing_removed.body", item);
                        playSuccess(player);
                        EcoNotices.toast(player, Severity.SUCCESS,
                                Component.translatable("economy_ld.screen.shop.toast.listing_removed.title"), body);
                        mailedItems(context.server(), player, listing.itemStack(), mailed);
                        syncShop(player, menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
                    }));
        });

        // TAKE: the owner moves stock (often what the shop bought from players) back into their inventory, keeping the
        // listing, its prices and limits. Only what fits is taken; the stock moves first, in one statement.
        ServerPlayNetworking.registerGlobalReceiver(TakeStockC2SPacket.TYPE, (payload, context) -> {
            if (!ActionLimiter.allow(context.player(), ActionLimiter.Kind.SHOP)
                    || !EconomyManager.getInstance().acceptsActionFrom(context.player())) {
                return;
            }
            ShopBrowseScreenHandler menu = activeMenu(context.player());
            if (!canManage(context.player(), menu) || refuseAdminStock(context.player(), menu)) {
                return;
            }
            ServerPlayer player = context.player();
            EconomyManager.getInstance().getListings(menu.getShopId()).whenComplete((listings, error) ->
                    EconomyManager.onServer(context.server(), () -> {
                        if (error != null) {
                            failed(player, error, "Failed to load listings of shop " + menu.getShopId() + " to take stock");
                            return;
                        }
                        ShopListing listing = findListing(listings, payload.listingId());
                        if (listing == null || listing.stock() == null) {
                            staleListing(player, menu, "economy_ld.screen.shop.toast.listing_gone");
                            return;
                        }
                        Component item = EcoNotices.item(listing.itemStack());
                        long quantity = Math.min(Math.max(0, payload.quantity()), listing.stock());
                        quantity = Math.min(quantity, InventoryOps.freeSpaceFor(player, listing.itemStack()));
                        if (quantity <= 0) {
                            reject(player, Severity.WARNING, listing.stock() <= 0
                                    ? "economy_ld.screen.shop.toast.take_empty" : "economy_ld.screen.shop.toast.take_no_space", item);
                            return;
                        }
                        long taken = quantity;
                        EconomyManager.getInstance().takeStock(menu.getShopId(), listing.id(), taken)
                                .whenComplete((ok, err2) -> EconomyManager.onServer(context.server(), () -> {
                                    if (err2 != null || !Boolean.TRUE.equals(ok)) {
                                        if (err2 != null) {
                                            EconomyLdMod.LOGGER.warn("Failed to take stock from shop listing {}", listing.id(), err2);
                                        }
                                        reject(player, Severity.ERROR, "economy_ld.screen.shop.toast.take_failed");
                                        syncShop(player, menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
                                        return;
                                    }
                                    long mailed = InventoryOps.giveOrMailOverflow(context.server(), player.getUUID(), listing.itemStack(), taken);
                                    playSuccess(player);
                                    EcoNotices.toast(player, Severity.SUCCESS, "economy_ld.screen.shop.toast.taken",
                                            EcoNotices.count(taken), item);
                                    mailedItems(context.server(), player, listing.itemStack(), mailed);
                                    syncShop(player, menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
                                }));
                    }));
        });

        // SALES: what the shop sold and bought, for whoever may manage it. Read only; the shop comes from the open menu.
        ServerPlayNetworking.registerGlobalReceiver(ShopSalesC2SPacket.TYPE, (payload, context) -> {
            if (!ActionLimiter.allow(context.player(), ActionLimiter.Kind.SHOP)
                    || !EconomyManager.getInstance().acceptsActionFrom(context.player())) {
                return;
            }
            ServerPlayer player = context.player();
            ShopBrowseScreenHandler menu = activeMenu(player);
            if (!canManage(player, menu) || menu.isAdminShop()) {
                return;
            }
            UUID shopId = menu.getShopId();
            EconomyManager.getInstance().getShopSales(shopId).whenComplete((sales, error) ->
                    EconomyManager.onServer(context.server(), () -> {
                        if (error != null) {
                            failed(player, error, "Failed to load the sales of shop " + shopId);
                            return;
                        }
                        if (activeMenu(player) == menu) {
                            ServerPlayNetworking.send(player, new ShopSalesS2CPacket(shopId, EconomyManager.SHOP_SALES_TOTAL_DAYS,
                                    sales.earned(), sales.paid(), EconomyManager.getInstance().getConfig().history.keepDays, sales.sales()));
                        }
                    }));
        });

        ServerPlayNetworking.registerGlobalReceiver(RestockListingC2SPacket.TYPE, (payload, context) -> {
            if (!ActionLimiter.allow(context.player(), ActionLimiter.Kind.SHOP)
                    || !EconomyManager.getInstance().acceptsActionFrom(context.player())) {
                return;
            }
            ShopBrowseScreenHandler menu = activeMenu(context.player());
            // Admin shops have unlimited stock: restocked items would make it finite and could never come back (audit L2).
            if (!canManage(context.player(), menu) || refuseAdminStock(context.player(), menu)) {
                return;
            }
            EconomyManager.getInstance().getListings(menu.getShopId()).whenComplete((listings, error) ->
                    // Inventory access must happen on the server main thread, not the DB executor.
                    EconomyManager.onServer(context.server(), () -> {
                        if (error != null) {
                            failed(context.player(), error, "Failed to load listings of shop " + menu.getShopId() + " for a restock");
                            return;
                        }
                        listings.stream().filter(l -> l.id().equals(payload.listingId())).findFirst().ifPresentOrElse(listing -> {
                            Component item = EcoNotices.item(listing.itemStack());
                            int quantity = Math.max(1, payload.quantity());
                            if (!stillTrading(context.player(), menu)) {
                                return;
                            }
                            int removed = InventoryOps.removeMatchingItems(context.player(), listing.itemStack(), quantity);
                            if (removed < quantity) {
                                long dropped = removed > 0
                                        ? InventoryOps.giveOrDrop(context.player(), listing.itemStack(), removed)
                                        : 0L;
                                context.player().inventoryMenu.sendAllDataToRemote();
                                reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.not_enough",
                                        EcoNotices.count(quantity), item);
                                EcoNotices.droppedItems(context.player(), dropped);
                                return;
                            }
                            context.player().inventoryMenu.sendAllDataToRemote();
                            EconomyManager.getInstance().restockListing(listing.id(), removed)
                                    .whenComplete((success, err2) -> EconomyManager.onServer(context.server(), () -> {
                                        if (err2 != null || !Boolean.TRUE.equals(success)) {
                                            long mailed = InventoryOps.giveOrMailOverflow(context.server(), context.player().getUUID(), listing.itemStack(), removed);
                                            if (err2 != null) {
                                                EconomyLdMod.LOGGER.warn("Failed to restock shop listing {}", listing.id(), err2);
                                            }
                                            reject(context.player(), Severity.ERROR, "economy_ld.screen.shop.toast.restock_failed");
                                            mailedItems(context.server(), context.player(), listing.itemStack(), mailed);
                                            return;
                                        }
                                        playSuccess(context.player());
                                        EcoNotices.toast(context.player(), Severity.SUCCESS, "economy_ld.screen.shop.toast.restocked",
                                                EcoNotices.count(removed), item);
                                        syncShop(context.player(), menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
                                    }));
                        }, () -> staleListing(context.player(), menu, "economy_ld.screen.shop.toast.listing_gone"));
                    }));
        });
    }

    public static void sendListingsSync(ServerPlayer player, ShopListingsSyncS2CPacket payload) {
        ServerPlayNetworking.send(player, payload);
    }

    public static void syncShop(ServerPlayer player, UUID shopId, boolean adminShop, boolean ownerOrOperator) {
        EconomyManager manager = EconomyManager.getInstance();
        CompletableFuture<String> ownerLabelFuture;
        if (adminShop) {
            ownerLabelFuture = CompletableFuture.completedFuture("Server");
        } else {
            // An unknown owner is sent as "" so the client shows it in its own language.
            ownerLabelFuture = manager.getShop(shopId).thenCompose(shop -> {
                if (shop.isEmpty() || shop.get().ownerUuid() == null) {
                    return CompletableFuture.completedFuture("");
                }
                return manager.getUsernameByUuid(shop.get().ownerUuid()).thenApply(name -> name.orElse(""));
            });
        }

        CompletableFuture<List<net.ledok.economy_ld.shop.ShopListing>> listingsFuture = manager.getListings(shopId);
        CompletableFuture<Long> balanceFuture = manager.getBalance(player.getUUID(), player.getName().getString());
        var salesFuture = manager.getDailySales(player.getUUID())
                .exceptionally(e -> net.ledok.economy_ld.db.EconomyDatabase.DailySales.NONE);
        long coinCap = adminShop ? manager.adminDailyCoinCap(player.getUUID()) : 0L;
        ownerLabelFuture.thenCombine(listingsFuture, OwnerAndListings::new)
                .thenCombine(balanceFuture, (pair, balance) -> new OwnerListingsBalance(pair, balance))
                .thenCombine(salesFuture, (olb, sales) -> {
                    java.util.Map<UUID, Long> sold = new java.util.HashMap<>();
                    for (ShopListing l : olb.pair().listings()) {
                        long n = sales.items(l.id());
                        if (n > 0) {
                            sold.put(l.id(), n);
                        }
                    }
                    return new ShopListingsSyncS2CPacket(shopId, adminShop, ownerOrOperator, olb.pair().ownerLabel(),
                            olb.balance(), olb.pair().listings(), sold, adminShop ? sales.adminCoins() : 0L, coinCap);
                })
                .whenComplete((payload, error) -> EconomyManager.onServer(player.server, () -> {
                    if (error != null) {
                        return;
                    }
                    sendListingsSync(player, payload);
                    if (player.containerMenu instanceof ShopBrowseScreenHandler menu && shopId.equals(menu.getShopId())) {
                        menu.shownTerms().shown(payload.listings(), System.currentTimeMillis());
                    }
                }));
    }

    /** After the terms of a shop changed: everyone else who has it open sees them too. */
    private static void syncOtherVisitors(ServerPlayer actor, UUID shopId) {
        for (ServerPlayer other : actor.server.getPlayerList().getPlayers()) {
            if (other != actor && other.containerMenu instanceof ShopBrowseScreenHandler menu && shopId.equals(menu.getShopId())) {
                syncShop(other, shopId, menu.isAdminShop(), menu.isOwnerOrOperator());
            }
        }
    }

    private record OwnerAndListings(String ownerLabel, List<net.ledok.economy_ld.shop.ShopListing> listings) {
    }

    private record OwnerListingsBalance(OwnerAndListings pair, long balance) {
    }

    private record ListingsAndBalance(List<ShopListing> listings, long balance) {
    }

    private record ListingsAndSales(List<ShopListing> listings, net.ledok.economy_ld.db.EconomyDatabase.DailySales sales) {
    }

    /**
     * Explains a {@code buyItem} that returned false from a fresh read of the listing and
     * the buyer's balance. Mirrors the checks in {@code AbstractJdbcEconomyDatabase.buyItem}.
     */
    private static void explainBuyFailure(ServerPlayer player, ShopBrowseScreenHandler menu, ShopListing listing, int perOp, long items, long price) {
        EconomyManager manager = EconomyManager.getInstance();
        manager.getListings(menu.getShopId())
                .thenCombine(manager.getBalance(player.getUUID(), player.getName().getString()),
                        (listings, balance) -> new ListingsAndBalance(listings, balance == null ? 0L : balance))
                .whenComplete((snapshot, error) -> EconomyManager.onServer(player.server, () -> {
                    if (error != null) {
                        failed(player, error, "Failed to explain a failed purchase on listing " + listing.id());
                        return;
                    }
                    Component item = EcoNotices.item(listing.itemStack());
                    ShopListing fresh = findListing(snapshot.listings(), listing.id());
                    if (fresh == null) {
                        reject(player, Severity.WARNING, "economy_ld.screen.shop.toast.listing_gone");
                    } else if (fresh.priceBuy() == null || Math.max(1, fresh.perOp()) != perOp || !fresh.priceBuy().equals(listing.priceBuy())) {
                        reject(player, Severity.WARNING, "economy_ld.screen.shop.toast.listing_changed", item);
                    } else if (!menu.isAdminShop() && fresh.stock() != null && fresh.stock() < items) {
                        reject(player, Severity.ERROR, "economy_ld.screen.shop.toast.out_of_stock",
                                item, EcoNotices.count(fresh.stock()));
                    } else if (snapshot.balance() < price) {
                        reject(player, Severity.ERROR, "economy_ld.screen.shop.toast.insufficient",
                                EcoNotices.money(price), EcoNotices.money(snapshot.balance()));
                    } else {
                        playFail(player);
                        EcoNotices.failed(player);
                    }
                    syncShop(player, menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
                }));
    }

    /**
     * Explains a {@code sellItem} that returned false, after the items were already given back.
     * Mirrors the checks in {@code AbstractJdbcEconomyDatabase.sellItem}; the owner's balance is
     * never read or revealed, so a player shop that fails every other check "can't pay".
     */
    private static void explainSellFailure(ServerPlayer player, ShopBrowseScreenHandler menu, ShopListing listing, int perOp, long items, long mailed) {
        EconomyManager manager = EconomyManager.getInstance();
        long coinCap = manager.adminDailyCoinCap(player.getUUID());
        manager.getListings(menu.getShopId())
                .thenCombine(manager.getDailySales(player.getUUID()), ListingsAndSales::new)
                .whenComplete((snapshot, error) -> EconomyManager.onServer(player.server, () -> {
            if (error != null) {
                failed(player, error, "Failed to explain a failed sale on listing " + listing.id());
                mailedItems(player.server, player, listing.itemStack(), mailed);
                return;
            }
            Component item = EcoNotices.item(listing.itemStack());
            ShopListing fresh = findListing(snapshot.listings(), listing.id());
            long sold = fresh == null ? 0L : snapshot.sales().items(fresh.id());
            long total = fresh == null || fresh.priceSell() == null ? 0L : fresh.priceSell() * (items / Math.max(1, perOp));
            if (fresh == null) {
                reject(player, Severity.WARNING, "economy_ld.screen.shop.toast.listing_gone");
            } else if (fresh.priceSell() == null || Math.max(1, fresh.perOp()) != perOp || !fresh.priceSell().equals(listing.priceSell())) {
                reject(player, Severity.WARNING, "economy_ld.screen.shop.toast.listing_changed", item);
            } else if (menu.isAdminShop() && (fresh.dailyLimit() == null || fresh.dailyLimit() <= 0)) {
                reject(player, Severity.ERROR, "economy_ld.screen.shop.toast.not_buying", item);
            } else if (!menu.isAdminShop() && fresh.stock() != null && fresh.buyCap() != null
                    && fresh.stock() + items > fresh.buyCap()) {
                reject(player, Severity.ERROR, "economy_ld.screen.shop.toast.shop_full", item);
            } else if (fresh.dailyLimit() != null && fresh.dailyLimit() > 0 && sold + items > fresh.dailyLimit()) {
                reject(player, Severity.WARNING, "economy_ld.screen.shop.toast.daily_limit",
                        EcoNotices.count(Math.max(0L, fresh.dailyLimit() - sold)), item);
            } else if (menu.isAdminShop() && coinCap > 0 && snapshot.sales().adminCoins() + total > coinCap) {
                reject(player, Severity.WARNING, "economy_ld.screen.shop.toast.daily_coins",
                        EcoNotices.money(Math.max(0L, coinCap - snapshot.sales().adminCoins())));
            } else if (!menu.isAdminShop()) {
                reject(player, Severity.ERROR, "economy_ld.screen.shop.toast.shop_no_funds");
            } else {
                playFail(player);
                EcoNotices.failed(player);
            }
            mailedItems(player.server, player, listing.itemStack(), mailed);
            syncShop(player, menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
        }));
    }

    /**
     * Whether items may still be taken from this player after an async step: the packet's player must still be the
     * live, online and alive one, with this shop menu open. Otherwise they logged out (their inventory is already
     * saved), respawned (a new player object), or closed the shop, and taking items from the captured object would
     * keep them in the saved inventory while the sale is paid or the stock added.
     */
    private static boolean stillTrading(ServerPlayer player, ShopBrowseScreenHandler menu) {
        return player.server.getPlayerList().getPlayer(player.getUUID()) == player
                && !player.hasDisconnected()
                && player.isAlive()
                && player.containerMenu == menu;
    }

    /** A shop already holds {@code maxListingsPerShop} listings. */
    private static final class TooManyListings extends RuntimeException {
        TooManyListings(int count) {
            super("Shop already has " + count + " listings", null, false, false);
        }
    }

    private static Throwable unwrap(Throwable error) {
        return error instanceof java.util.concurrent.CompletionException && error.getCause() != null ? error.getCause() : error;
    }

    /**
     * Owner-only actions: a closed menu and a non-owner get different explanations. {@code isOwnerOrOperator()} is
     * checked live on the server (owner, or the staff node plus admin mode, see {@code ShopBlock.canManage}), so staff
     * who leave admin mode or lose the node can't keep managing through a menu opened earlier (audit L1).
     */
    private static boolean canManage(ServerPlayer player, ShopBrowseScreenHandler menu) {
        if (menu == null) {
            reject(player, Severity.ERROR, "economy_ld.screen.shop.toast.shop_closed");
            return false;
        }
        if (!menu.isOwnerOrOperator()) {
            reject(player, Severity.ERROR, "economy_ld.screen.shop.toast.not_owner");
            // The screen may still show the manage buttons from when it opened.
            syncShop(player, menu.getShopId(), menu.isAdminShop(), false);
            return false;
        }
        return true;
    }

    /** Admin shops keep no stock, so RESTOCK and TAKE are refused there (the screen hides both). */
    private static boolean refuseAdminStock(ServerPlayer player, ShopBrowseScreenHandler menu) {
        if (!menu.isAdminShop()) {
            return false;
        }
        reject(player, Severity.WARNING, "economy_ld.screen.shop.toast.admin_no_stock");
        return true;
    }

    /** Tells the player how many items didn't fit and went to their mailbox; nothing for 0 or an offline player. */
    private static void mailedItems(net.minecraft.server.MinecraftServer server, ServerPlayer player, ItemStack stack, long mailed) {
        if (mailed <= 0) {
            return;
        }
        ServerPlayer live = server.getPlayerList().getPlayer(player.getUUID());
        if (live != null) {
            EcoNotices.toast(live, Severity.WARNING, "economy_ld.screen.shop.toast.mailed",
                    EcoNotices.count(mailed), EcoNotices.item(stack));
        }
    }

    private static ShopListing findListing(List<ShopListing> listings, UUID listingId) {
        return listings.stream().filter(l -> l.id().equals(listingId)).findFirst().orElse(null);
    }

    /** Fail sound plus a keyed toast. */
    private static void reject(ServerPlayer player, Severity severity, String key, Object... bodyArgs) {
        playFail(player);
        EcoNotices.toast(player, severity, key, bodyArgs);
    }

    /** The client acted on a stale listing: explain, then resync so the screen shows the current terms. */
    private static void staleListing(ServerPlayer player, ShopBrowseScreenHandler menu, String key, Object... bodyArgs) {
        reject(player, Severity.WARNING, key, bodyArgs);
        syncShop(player, menu.getShopId(), menu.isAdminShop(), menu.isOwnerOrOperator());
    }

    /** An unexpected error: log it with the cause, then show the generic failure toast. */
    private static void failed(ServerPlayer player, Throwable error, String message) {
        EconomyLdMod.LOGGER.warn(message, error);
        playFail(player);
        EcoNotices.failed(player);
    }

    private static Long normalizePrice(Long raw) {
        if (raw == null || raw <= 0) {
            return null;
        }
        return Math.min(raw, MAX_PRICE);
    }

    private static int normalizePerOp(int raw) {
        return Math.max(1, Math.min(MAX_PER_OP, raw));
    }

    private static Long normalizeCap(Long raw) {
        if (raw == null || raw <= 0) {
            return null;
        }
        return raw;
    }

    private static void playSuccess(ServerPlayer player) {
        player.playNotifySound(SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.5f, 1.4f);
    }

    private static void playFail(ServerPlayer player) {
        player.playNotifySound(SoundEvents.VILLAGER_NO, SoundSource.PLAYERS, 0.6f, 1.0f);
    }

    private static ShopBrowseScreenHandler activeMenu(ServerPlayer player) {
        return player.containerMenu instanceof ShopBrowseScreenHandler handler ? handler : null;
    }

}
