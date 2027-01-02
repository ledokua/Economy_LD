package net.ledok.economy_ld.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.auction.AuctionBidResult;
import net.ledok.economy_ld.auction.AuctionBuyoutResult;
import net.ledok.economy_ld.auction.AuctionRecord;
import net.ledok.economy_ld.auction.MarketSize;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.auction.AuctionViewers;
import net.ledok.economy_ld.network.packet.c2s.AuctionClosedC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.BuyoutAuctionC2SPacket;
import net.ledok.economy_ld.util.ActionLimiter;
import net.ledok.economy_ld.network.packet.c2s.CancelAuctionC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.PlaceAuctionC2SPacket;
import net.ledok.economy_ld.network.packet.c2s.PlaceBidC2SPacket;
import net.ledok.economy_ld.network.packet.s2c.AuctionListSyncS2CPacket;
import net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity;
import net.ledok.economy_ld.network.packet.s2c.OpenAuctionScreenS2CPacket;
import net.ledok.economy_ld.util.BusyCompat;
import net.ledok.economy_ld.util.CurrencyFormatter;
import net.ledok.economy_ld.util.InventoryOps;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

public final class AuctionNetworking {
    /** Upper bound on prices/bids so fee and tax math can never overflow a long. */
    public static final long MAX_PRICE = 1_000_000_000_000L;
    /** Longest auction a packet may ask for: the screen offers 48 hours; this leaves room without letting one run forever. */
    private static final long MAX_DURATION_SECONDS = 7L * 24 * 3600;

    private AuctionNetworking() {
    }

    public static void registerPayloadTypes() {
        PayloadTypeRegistry.playC2S().register(PlaceAuctionC2SPacket.TYPE, PlaceAuctionC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(PlaceBidC2SPacket.TYPE, PlaceBidC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(BuyoutAuctionC2SPacket.TYPE, BuyoutAuctionC2SPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(CancelAuctionC2SPacket.TYPE, CancelAuctionC2SPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(AuctionListSyncS2CPacket.TYPE, AuctionListSyncS2CPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenAuctionScreenS2CPacket.TYPE, OpenAuctionScreenS2CPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(AuctionClosedC2SPacket.TYPE, AuctionClosedC2SPacket.CODEC);
    }

    /**
     * Whether this auction action may run: the player has the auction house open where {@code accessMode} allows it
     * (audit M4), and isn't sending actions faster than {@link ActionLimiter} allows (audit M2).
     */
    private static boolean mayAct(ServerPlayer player) {
        if (!ActionLimiter.allow(player, ActionLimiter.Kind.AUCTION)) {
            return false;
        }
        if (!AuctionViewers.canAct(player)) {
            // The screen is still up on the client (they walked away from the block, say): don't leave them guessing.
            playFail(player);
            EcoNotices.toast(player, Severity.WARNING,
                    Component.translatableWithFallback("economy_ld.screen.auction.toast.closed.title", "AUCTION HOUSE CLOSED"),
                    Component.translatableWithFallback("economy_ld.screen.auction.toast.closed.body",
                            "Close this window and open the auction house again."));
            return false;
        }
        return EconomyManager.getInstance().acceptsActionFrom(player);
    }

    /** Item sizes of the running auctions; an auction's item never changes. */
    private static final java.util.Map<java.util.UUID, Integer> ITEM_BYTES = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile int lastLeftOut;

    /** The auctions one packet can carry: normally all of them (see {@link MarketSize}). Any thread. */
    private static List<AuctionRecord> sendable(List<AuctionRecord> auctions, net.minecraft.core.RegistryAccess registries) {
        ITEM_BYTES.keySet().retainAll(auctions.stream().map(AuctionRecord::id).collect(java.util.stream.Collectors.toSet()));
        List<AuctionRecord> fitting = MarketSize.fitting(auctions, a -> ITEM_BYTES.computeIfAbsent(a.id(),
                id -> MarketSize.ROW_BYTES + Math.min(1 << 30, net.ledok.economy_ld.util.ItemStackSerializationUtil
                        .savedSize(a.itemStack(), registries))), MarketSize.MAX_BYTES);
        int leftOut = auctions.size() - fitting.size();
        if (leftOut != lastLeftOut) {
            lastLeftOut = leftOut;
            EconomyLdMod.LOGGER.warn("Auction house: {} of {} auctions are not shown, their items' data is too big for one "
                    + "packet; they still end as usual", leftOut, auctions.size());
        }
        return fitting;
    }

    public static void registerServerReceivers() {
        ServerPlayNetworking.registerGlobalReceiver(PlaceAuctionC2SPacket.TYPE, (payload, context) ->
                EconomyManager.onServer(context.server(), () -> {
                    if (mayAct(context.player())) handlePlaceAuction(payload, context.player());
                }));

        ServerPlayNetworking.registerGlobalReceiver(PlaceBidC2SPacket.TYPE, (payload, context) ->
                EconomyManager.onServer(context.server(), () -> {
                    if (mayAct(context.player())) handlePlaceBid(payload, context.player());
                }));

        ServerPlayNetworking.registerGlobalReceiver(BuyoutAuctionC2SPacket.TYPE, (payload, context) ->
                EconomyManager.onServer(context.server(), () -> {
                    if (mayAct(context.player())) handleBuyout(payload, context.player());
                }));

        ServerPlayNetworking.registerGlobalReceiver(CancelAuctionC2SPacket.TYPE, (payload, context) ->
                EconomyManager.onServer(context.server(), () -> {
                    if (mayAct(context.player())) handleCancel(payload, context.player());
                }));

        ServerPlayNetworking.registerGlobalReceiver(AuctionClosedC2SPacket.TYPE, (payload, context) ->
                AuctionViewers.closed(context.player().getUUID()));
    }

    public static void syncAuctionsToPlayer(ServerPlayer player) {
        EconomyManager manager = EconomyManager.getInstance();
        manager.getActiveAuctions(player.server.registryAccess())
                .thenAccept(auctions -> manager.getBalance(player.getUUID(), player.getName().getString())
                        .thenAccept(balance -> EconomyManager.onServer(player.server, () ->
                                ServerPlayNetworking.send(player, new AuctionListSyncS2CPacket(
                                        sendable(auctions, player.server.registryAccess()),
                                        balance,
                                        manager.getAuctionConfig_listingFeePercent()
                                )))));
    }

    /**
     * Sends the market to the players who have the auction house open ({@link AuctionViewers}), not to everyone
     * online (audit M3). The viewer list is read on the server thread, and each balance with a read-only query.
     */
    public static void syncAuctionsToAll(MinecraftServer server) {
        EconomyManager manager = EconomyManager.getInstance();
        manager.getActiveAuctions(server.registryAccess()).thenApply(all -> sendable(all, server.registryAccess()))
                .thenAccept(auctions -> EconomyManager.onServer(server, () -> {
            for (java.util.UUID viewer : List.copyOf(AuctionViewers.viewers())) {
                ServerPlayer player = server.getPlayerList().getPlayer(viewer);
                if (player == null) {
                    AuctionViewers.closed(viewer);
                    continue;
                }
                manager.peekBalance(viewer).thenAccept(balance -> EconomyManager.onServer(server, () -> {
                    ServerPlayer live = server.getPlayerList().getPlayer(viewer);
                    if (live != null) {
                        ServerPlayNetworking.send(live, new AuctionListSyncS2CPacket(
                                auctions, balance, manager.getAuctionConfig_listingFeePercent()));
                    }
                }));
            }
        })).exceptionally(e -> {
            EconomyLdMod.LOGGER.warn("Auction market sync failed", e);
            return null;
        });
    }

    private static boolean isBlockedByBusyState(ServerPlayer player, String toastKey) {
        if (!BusyCompat.inCombatActivity(player.getUUID())) {
            return false;
        }
        playFail(player);
        EcoNotices.toast(player, Severity.WARNING, toastKey);
        return true;
    }

    private static void handlePlaceAuction(PlaceAuctionC2SPacket payload, ServerPlayer player) {
        if (isBlockedByBusyState(player, "economy_ld.screen.auction.toast.busy")) {
            return;
        }
        EconomyManager manager = EconomyManager.getInstance();
        ItemStack item = ItemStack.parseOptional(player.registryAccess(), payload.itemNbt());
        if (item.isEmpty()) {
            playFail(player);
            EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.toast.invalid_item");
            return;
        }

        int quantity = Math.max(1, Math.min(2304, payload.quantity()));
        Component itemName = EcoNotices.item(item);
        if (net.ledok.economy_ld.util.ItemStackSerializationUtil.savedSize(item, player.registryAccess())
                > manager.getConfig().auction.maxListingItemBytes) {
            playFail(player);
            EcoNotices.toast(player, Severity.ERROR,
                    Component.translatable("economy_ld.screen.shop.toast.item_too_large.title"),
                    Component.translatableWithFallback("economy_ld.screen.auction.toast.item_too_large.body",
                            "%s carries too much data to be auctioned.", itemName));
            return;
        }

        // Take the items BEFORE creating the auction. Removal is synchronous on the
        // main thread, so a second place packet for the same items fails its removal
        // instead of listing the same items twice. On any later failure they are refunded.
        int removed = InventoryOps.removeMatchingItems(player, item, quantity);
        if (removed < quantity) {
            long dropped = removed > 0 ? InventoryOps.giveOrDrop(player, item, removed) : 0L;
            player.inventoryMenu.sendAllDataToRemote();
            playFail(player);
            EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.not_enough",
                    EcoNotices.count(quantity), itemName);
            EcoNotices.droppedItems(player, dropped);
            return;
        }
        player.inventoryMenu.sendAllDataToRemote();

        long startPrice = Math.min(MAX_PRICE, Math.max(1L, payload.startPrice()));
        long durationSeconds = Math.max(60L, Math.min(MAX_DURATION_SECONDS, payload.durationSeconds()));
        long expiresAt = (System.currentTimeMillis() / 1000L) + durationSeconds;
        Long buyoutPrice = normalizeBuyout(payload.buyoutPrice(), startPrice, manager.getAuctionConfig_buyoutEnabled());
        // On the higher of start and buyout: a start of 1 with a market-value buyout no longer lists for free (audit L11).
        long feeBase = buyoutPrice != null ? Math.max(startPrice, buyoutPrice) : startPrice;
        long listingFee = (feeBase * manager.getAuctionConfig_listingFeePercent()) / 100L;

        manager.getEffectiveListingLimit(player.getUUID(), manager.baseListingLimit(player.getUUID()))
                .thenCompose(limit -> manager.placeAuction(
                        player.getUUID(),
                        player.getName().getString(),
                        item.copyWithCount(1),
                        quantity,
                        startPrice,
                        buyoutPrice,
                        expiresAt,
                        manager.getAuctionConfig_listingFeePercent(),
                        limit,
                        player.registryAccess()
                ).thenCompose(success -> {
                    if (Boolean.TRUE.equals(success)) {
                        return java.util.concurrent.CompletableFuture.completedFuture(new PlaceAuctionResult(true, false, limit));
                    }
                    return manager.getPlayerAuctions(player.getUUID(), player.server.registryAccess())
                            .thenApply(ownAuctions -> new PlaceAuctionResult(false, ownAuctions.size() >= limit, limit));
                }))
                .whenComplete((result, error) -> EconomyManager.onServer(player.server, () -> {
                    if (error != null || result == null || !result.success()) {
                        // Listing didn't happen — give the items back.
                        long dropped = InventoryOps.giveOrMail(player.server, player.getUUID(), item, quantity);
                        playFail(player);
                        if (error != null || result == null) {
                            EconomyLdMod.LOGGER.warn("Failed to place auction for {}", player.getName().getString(), error);
                            EcoNotices.toast(player, Severity.ERROR,
                                    Component.translatable("economy_ld.screen.toast.failed.title"),
                                    Component.translatable("economy_ld.screen.auction.toast.failed_refunded.body"));
                        } else if (result.limitReached()) {
                            EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.limit",
                                    EcoNotices.count(result.limit()));
                        } else {
                            EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.insufficient",
                                    EcoNotices.money(listingFee));
                        }
                        EcoNotices.droppedItems(player, dropped);
                        return;
                    }

                    playSuccess(player);
                    if (listingFee > 0L) {
                        EcoNotices.toast(player, Severity.SUCCESS, "economy_ld.screen.auction.toast.listed",
                                EcoNotices.count(quantity), itemName, EcoNotices.money(listingFee));
                    } else {
                        EcoNotices.toast(player, Severity.SUCCESS,
                                Component.translatable("economy_ld.screen.auction.toast.listed.title"),
                                Component.translatable("economy_ld.screen.auction.toast.listed.body_free",
                                        EcoNotices.count(quantity), itemName));
                    }
                    syncAuctionsToAll(player.server);
                }));
    }

    private static void handlePlaceBid(PlaceBidC2SPacket payload, ServerPlayer player) {
        EconomyManager manager = EconomyManager.getInstance();
        long bidAmount = Math.min(MAX_PRICE, Math.max(1L, payload.bidAmount()));

        // The snapshot only names the item; who was outbid and what they got back come from the bid's own transaction.
        manager.getActiveAuctions(player.server.registryAccess())
                .thenCompose(auctions -> {
                    AuctionRecord current = find(auctions, payload.auctionId());
                    return manager.placeBid(payload.auctionId(), player.getUUID(), player.getName().getString(), bidAmount)
                            .thenApply(result -> new BidResult(current, result));
                })
                .whenComplete((result, error) -> EconomyManager.onServer(player.server, () -> {
                    if (error != null || result == null || result.result() == null) {
                        EconomyLdMod.LOGGER.warn("Failed to place bid {}", payload.auctionId(), error);
                        playFail(player);
                        EcoNotices.failed(player);
                        return;
                    }

                    AuctionBidResult bid = result.result();
                    if (bid.outcome() == AuctionBidResult.Outcome.REACHES_BUYOUT) {
                        // Audit L11: a bid at or above the buy-now price buys the auction at that price.
                        runBuyout(payload.auctionId(), player, true);
                        return;
                    }

                    if (!bid.placed()) {
                        // Mirrors the order of the checks in placeBid.
                        explainAuctionFailure(player, payload.auctionId(), (fresh, balance) -> {
                            if (fresh == null || fresh.expiresAt() <= System.currentTimeMillis() / 1000L) {
                                EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.ended");
                            } else if (player.getUUID().equals(fresh.sellerUuid())) {
                                EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.own_auction");
                            } else if (player.getUUID().equals(fresh.bidderUuid())) {
                                // A double-click: the first bid already won, so nobody "bid first".
                                EcoNotices.toast(player, Severity.INFO, "economy_ld.screen.auction.toast.already_highest",
                                        EcoNotices.money(fresh.currentBid()));
                            } else if (bidAmount <= fresh.currentBid()) {
                                EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.bid_too_low",
                                        EcoNotices.money(fresh.currentBid()));
                            } else if (balance < bidAmount) {
                                EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.insufficient",
                                        EcoNotices.money(bidAmount));
                            } else {
                                EcoNotices.failed(player);
                            }
                        });
                        return;
                    }

                    Component itemName = itemName(result.current());
                    playSuccess(player);
                    EcoNotices.toast(player, Severity.INFO, "economy_ld.screen.auction.toast.bid_placed",
                            EcoNotices.money(bidAmount), itemName);

                    UUID previousBidder = bid.previousBidder();
                    if (previousBidder != null && !previousBidder.equals(player.getUUID())) {
                        ServerPlayer outbid = player.server.getPlayerList().getPlayer(previousBidder);
                        if (outbid != null) {
                            // The outbid player got their previous bid back, not the new one.
                            EcoNotices.toastAndChat(outbid, Severity.WARNING, "economy_ld.screen.auction.toast.outbid",
                                    itemName, EcoNotices.money(bid.refunded()));
                        }
                    }

                    syncAuctionsToAll(player.server);
                }));
    }

    private static void handleBuyout(BuyoutAuctionC2SPacket payload, ServerPlayer player) {
        runBuyout(payload.auctionId(), player, false);
    }

    /**
     * Buys the auction at its buyout price. {@code fromBid}: the player sent a bid at or above the buyout price,
     * which is settled here instead (audit L11); the toast says so.
     */
    private static void runBuyout(UUID auctionId, ServerPlayer player, boolean fromBid) {
        EconomyManager manager = EconomyManager.getInstance();
        int taxPercent = manager.getAuctionConfig_serverTaxPercent();
        // The snapshot only names the item; the seller, the price and the refunded bidder come from the
        // buyout's own transaction.
        manager.getActiveAuctions(player.server.registryAccess())
                .thenCompose(auctions -> {
                    AuctionRecord current = find(auctions, auctionId);
                    return manager.buyout(auctionId, player.getUUID(), player.getName().getString(), taxPercent)
                            .thenApply(result -> new BuyoutResult(current, result));
                })
                .whenComplete((result, error) -> EconomyManager.onServer(player.server, () -> {
                    if (error != null || result == null || result.result() == null) {
                        EconomyLdMod.LOGGER.warn("Failed to buyout auction {}", auctionId, error);
                        playFail(player);
                        EcoNotices.failed(player);
                        return;
                    }
                    AuctionBuyoutResult bought = result.result();
                    if (bought.outcome() == AuctionBuyoutResult.Outcome.OWN_AUCTION) {
                        playFail(player);
                        EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.own_auction");
                        return;
                    }

                    if (!bought.bought()) {
                        // Mirrors the order of the checks in buyout.
                        explainAuctionFailure(player, auctionId, (fresh, balance) -> {
                            if (fresh == null || !fresh.buyoutAvailable()
                                    || fresh.expiresAt() <= System.currentTimeMillis() / 1000L) {
                                EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.ended");
                            } else if (balance < fresh.buyoutPrice()) {
                                EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.insufficient",
                                        EcoNotices.money(fresh.buyoutPrice()));
                            } else {
                                EcoNotices.failed(player);
                            }
                        });
                        return;
                    }

                    AuctionRecord current = result.current();
                    Component itemName = itemName(current);
                    int quantity = current == null ? 1 : current.quantity();
                    long buyoutPrice = bought.price();

                    playSuccess(player);
                    if (fromBid) {
                        EcoNotices.toast(player, Severity.SUCCESS,
                                Component.translatable("economy_ld.screen.auction.toast.bought.title"),
                                Component.translatable("economy_ld.screen.auction.toast.bought.body_from_bid",
                                        EcoNotices.count(quantity), itemName, EcoNotices.money(buyoutPrice)));
                    } else {
                        EcoNotices.toast(player, Severity.SUCCESS, "economy_ld.screen.auction.toast.bought",
                                EcoNotices.count(quantity), itemName, EcoNotices.money(buyoutPrice));
                    }
                    syncAuctionsToAll(player.server);

                    if (bought.sellerUuid() != null && !bought.sellerUuid().equals(player.getUUID())) {
                        ServerPlayer sellerOnline = player.server.getPlayerList().getPlayer(bought.sellerUuid());
                        if (sellerOnline != null) {
                            // The payout goes straight to the wallet, not to mail.
                            EcoNotices.toastAndChat(sellerOnline, Severity.SUCCESS, "economy_ld.screen.auction.toast.sold",
                                    EcoNotices.count(quantity), itemName, EcoNotices.money(buyoutPrice),
                                    EcoNotices.money(bought.sellerPayout()));
                        }
                    }

                    UUID prevBidder = bought.previousBidder();
                    if (prevBidder != null && !prevBidder.equals(player.getUUID())) {
                        ServerPlayer prevBidderOnline = player.server.getPlayerList().getPlayer(prevBidder);
                        if (prevBidderOnline != null) {
                            EcoNotices.toastAndChat(prevBidderOnline, Severity.WARNING,
                                    Component.translatable("economy_ld.screen.auction.toast.outbid_buyout.title"),
                                    Component.translatable("economy_ld.screen.auction.toast.outbid_buyout.body",
                                            itemName, EcoNotices.money(bought.refunded())),
                                    Component.translatable("economy_ld.auction.outbid.buyout",
                                            itemName, CurrencyFormatter.format(bought.refunded())));
                        }
                    }
                }));
    }

    private static void handleCancel(CancelAuctionC2SPacket payload, ServerPlayer player) {
        EconomyManager manager = EconomyManager.getInstance();
        // Checked on the server thread, not on the database thread (audit L10).
        boolean admin = net.ledok.economy_ld.util.PermissionHelper.check(player, "economy_ld.admin.auction_cancel", 2);
        manager.getActiveAuctions(player.server.registryAccess())
                .thenCompose(auctions -> {
                    AuctionRecord current = find(auctions, payload.auctionId());

                    if (current == null) {
                        return java.util.concurrent.CompletableFuture.completedFuture(new CancelResult(null, false, false));
                    }
                    boolean allowed = admin || current.sellerUuid().equals(player.getUUID());
                    if (!allowed) {
                        return java.util.concurrent.CompletableFuture.completedFuture(new CancelResult(current, false, true));
                    }
                    return manager.cancelAuction(payload.auctionId(), player.getUUID())
                            .thenApply(success -> new CancelResult(current, Boolean.TRUE.equals(success), false));
                })
                .whenComplete((result, error) -> EconomyManager.onServer(player.server, () -> {
                    if (error != null || result == null) {
                        EconomyLdMod.LOGGER.warn("Failed to cancel auction {}", payload.auctionId(), error);
                        playFail(player);
                        EcoNotices.failed(player);
                        return;
                    }
                    if (result.forbidden()) {
                        playFail(player);
                        EcoNotices.toast(player, Severity.ERROR,
                                Component.translatable("economy_ld.screen.auction.toast.cannot_cancel.title"),
                                Component.translatable("economy_ld.screen.auction.toast.cancel_forbidden.body"));
                        return;
                    }
                    if (!result.success()) {
                        // One text covers both DB causes (already has bids, no longer active).
                        playFail(player);
                        EcoNotices.toast(player, Severity.ERROR, "economy_ld.screen.auction.toast.cannot_cancel");
                        return;
                    }

                    Component itemName = itemName(result.current());
                    UUID sellerUuid = result.current().sellerUuid();
                    playSuccess(player);
                    syncAuctionsToAll(player.server);
                    if (player.getUUID().equals(sellerUuid)) {
                        EcoNotices.toast(player, Severity.NEUTRAL, "economy_ld.screen.auction.toast.cancelled", itemName);
                        return;
                    }

                    // An admin cancelled someone else's auction: the item was mailed to the seller.
                    EcoNotices.toast(player, Severity.NEUTRAL,
                            Component.translatable("economy_ld.screen.auction.toast.cancelled.title"),
                            Component.translatable("economy_ld.screen.auction.toast.cancelled.body_other", itemName));
                    ServerPlayer sellerOnline = player.server.getPlayerList().getPlayer(sellerUuid);
                    if (sellerOnline != null) {
                        Component body = Component.translatable("economy_ld.screen.auction.toast.cancelled_by_admin.body", itemName);
                        EcoNotices.toastAndChat(sellerOnline, Severity.WARNING,
                                Component.translatable("economy_ld.screen.auction.toast.cancelled.title"), body, body);
                    }
                }));
    }

    /**
     * Re-reads the auction and the player's balance after a DB {@code false} and hands them to
     * {@code classify} on the server thread (the auction is null when it is no longer active).
     * Plays the fail sound first; a failed re-read falls back to the generic failure toast.
     */
    private static void explainAuctionFailure(ServerPlayer player, UUID auctionId,
                                              BiConsumer<AuctionRecord, Long> classify) {
        EconomyManager manager = EconomyManager.getInstance();
        manager.getActiveAuctions(player.server.registryAccess())
                .thenCombine(manager.getBalance(player.getUUID(), player.getName().getString()),
                        (auctions, balance) -> new FailureContext(auctions.stream()
                                .filter(auction -> auction.id().equals(auctionId))
                                .findFirst()
                                .orElse(null), balance == null ? 0L : balance))
                .whenComplete((context, error) -> EconomyManager.onServer(player.server, () -> {
                    playFail(player);
                    if (error != null || context == null) {
                        EconomyLdMod.LOGGER.warn("Failed to look up why auction action on {} failed", auctionId, error);
                        EcoNotices.failed(player);
                        return;
                    }
                    classify.accept(context.fresh(), context.balance());
                }));
    }

    private static @Nullable AuctionRecord find(List<AuctionRecord> auctions, UUID auctionId) {
        return auctions.stream().filter(auction -> auction.id().equals(auctionId)).findFirst().orElse(null);
    }

    private static Component itemName(@Nullable AuctionRecord auction) {
        return auction == null ? Component.literal("?") : EcoNotices.item(auction.itemStack());
    }

    private static Long normalizeBuyout(Long rawBuyout, long startPrice, boolean buyoutEnabled) {
        if (!buyoutEnabled || rawBuyout == null || rawBuyout <= 0L) {
            return null;
        }
        return Math.min(MAX_PRICE, Math.max(startPrice, rawBuyout));
    }

    private static void playSuccess(ServerPlayer player) {
        player.playNotifySound(SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 0.5f, 1.4f);
    }

    private static void playFail(ServerPlayer player) {
        player.playNotifySound(SoundEvents.VILLAGER_NO, SoundSource.PLAYERS, 0.6f, 1.0f);
    }

    private record PlaceAuctionResult(boolean success, boolean limitReached, int limit) {
    }

    private record BidResult(@Nullable AuctionRecord current, AuctionBidResult result) {
    }

    private record BuyoutResult(@Nullable AuctionRecord current, AuctionBuyoutResult result) {
    }

    private record CancelResult(AuctionRecord current, boolean success, boolean forbidden) {
    }

    private record FailureContext(@Nullable AuctionRecord fresh, long balance) {
    }

}
