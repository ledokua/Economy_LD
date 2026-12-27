package net.ledok.economy_ld.db;

import net.ledok.economy_ld.auction.AuctionBidResult;
import net.ledok.economy_ld.auction.AuctionBuyoutResult;
import net.ledok.economy_ld.auction.AuctionRecord;
import net.ledok.economy_ld.shop.ShopRecord;
import net.ledok.economy_ld.shop.ShopListing;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.UUID;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public interface EconomyDatabase {
    /**
     * The largest balance a wallet can hold (10^15). Every credit is clamped to it in SQL, and single
     * amounts above it are refused, so {@code balance + amount} never overflows a 64-bit integer
     * (SQLite would silently turn it into a floating-point value).
     */
    long MAX_BALANCE = 1_000_000_000_000_000L;

    CompletableFuture<Void> initialize();

    CompletableFuture<Void> shutdown();

    CompletableFuture<Long> getBalance(UUID uuid, String username);

    CompletableFuture<OptionalLong> getBalanceByUsername(String username);

    CompletableFuture<Optional<UUID>> getUuidByUsername(String username);

    CompletableFuture<Optional<String>> getUsernameByUuid(UUID uuid);

    CompletableFuture<List<String>> getAllUsernames();

    CompletableFuture<Void> setBalance(UUID uuid, String username, long balance);

    CompletableFuture<Void> addBalance(UUID uuid, String username, long delta);

    /**
     * Adds {@code delta} only when the balance stays within {@link #MAX_BALANCE}; false (nothing changed) when it
     * wouldn't — for admin gives, which refuse instead of clamping (audit L8).
     */
    CompletableFuture<Boolean> addBalanceWithinCap(UUID uuid, String username, long delta);

    /** Atomically takes {@code amount} if the balance covers it; returns false otherwise. */
    CompletableFuture<Boolean> takeBalance(UUID uuid, String username, long amount);

    /** A wallet's balance without creating or touching the wallet row (0 when there is none): a read-only query. */
    CompletableFuture<Long> peekBalance(UUID uuid);

    /**
     * {@link #addBalance} plus its {@code transactions} row (from: none, to: the player), in one transaction. The row
     * records the amount actually credited: less than {@code delta} when the wallet hit {@link #MAX_BALANCE}.
     */
    CompletableFuture<Void> addBalanceLogged(UUID uuid, String username, long delta, String type, String note);

    /**
     * {@link #takeBalance} plus its {@code transactions} row (from: the player, to: none), in one transaction;
     * nothing is written when the funds are short (false).
     */
    CompletableFuture<Boolean> takeBalanceLogged(UUID uuid, String username, long amount, String type, String note);

    /**
     * {@link #addBalanceLogged} applied once per {@code paymentId} (1.0.16): balance, transactions row and id in one
     * transaction; a recorded id changes nothing (ALREADY_APPLIED, or CONFLICT when it was for something else).
     */
    CompletableFuture<net.ledok.economy_ld.api.PaymentResult> addBalanceOnce(UUID uuid, String username, long amount,
                                                                             String type, String note, String paymentId);

    /** {@link #takeBalanceLogged} applied once per {@code paymentId}; short funds record nothing (1.0.16). */
    CompletableFuture<net.ledok.economy_ld.api.PaymentResult> takeBalanceOnce(UUID uuid, String username, long amount,
                                                                              String type, String note, String paymentId);

    /** A recorded payment id, or empty (1.0.16). */
    CompletableFuture<Optional<net.ledok.economy_ld.api.PaymentRecord>> findPayment(String paymentId);

    CompletableFuture<List<TopBalance>> getTopBalances(int limit);

    CompletableFuture<List<TransactionEntry>> getTransactionHistory(UUID uuid, int limit);

    CompletableFuture<Void> logTransaction(String type, UUID fromUuid, UUID toUuid, long amount, String note);

    record TopBalance(String username, long balance) {
    }

    record TransactionEntry(String type, String fromName, String toName, long amount, String note, long timestamp) {
    }

    CompletableFuture<Boolean> transfer(
            UUID fromUuid,
            String fromUsername,
            UUID toUuid,
            String toUsername,
            long amount
    );

    CompletableFuture<Void> upsertShop(
            UUID shopId,
            UUID ownerUuid,
            boolean isAdmin,
            ResourceLocation dimension,
            BlockPos pos
    );

    CompletableFuture<Optional<ShopRecord>> getShop(UUID shopId);

    /** Deletes a shop and its listings in one transaction; returns the listings as they were, stock included. */
    CompletableFuture<List<ShopListing>> deleteShop(UUID shopId);

    CompletableFuture<Void> addListing(UUID shopId, ItemStack item, Long priceBuy, Long priceSell, int perOp, Long buyCap,
                                       Long dailyLimit);

    CompletableFuture<List<ShopListing>> getListings(UUID shopId);

    CompletableFuture<Void> removeListing(UUID listingId);

    /**
     * Takes {@code quantity} items out of a player shop listing's stock, in one statement: false (nothing changed)
     * when the listing is gone, belongs to another shop, has infinite stock, or holds fewer.
     */
    CompletableFuture<Boolean> takeStock(UUID shopId, UUID listingId, long quantity);

    /**
     * Deletes one listing of a shop and returns it as it was, stock included, in one transaction;
     * empty when the shop has no such listing (already removed).
     */
    CompletableFuture<Optional<ShopListing>> removeListingReturningStock(UUID shopId, UUID listingId);

    CompletableFuture<Void> updateListing(UUID listingId, Long priceBuy, Long priceSell, int perOp, Long buyCap,
                                          Long dailyLimit);

    CompletableFuture<Boolean> restockListing(UUID listingId, int quantity);

    /**
     * Buys {@code ops} operations of a listing (each operation moves {@code per_op} items and
     * costs {@code price_buy}). Aborts if the listing's per_op or price no longer match what the
     * buyer saw, so a concurrent owner edit can't silently change the deal.
     */
    CompletableFuture<Boolean> buyItem(UUID listingId, UUID buyerUuid, String buyerUsername, int ops, int expectedPerOp, long expectedPriceBuy);

    /** Sells {@code ops} operations into a listing; same expected-value guard as {@link #buyItem}. */
    /**
     * Sells to a listing in one transaction. {@code day} is the shop day ({@code ShopDay}); the listing's per-player
     * daily limit and, for admin shops, {@code adminDailyCoinCap} (0 = none) are checked and counted against it.
     */
    CompletableFuture<Boolean> sellItem(UUID listingId, UUID sellerUuid, String sellerUsername, int ops, int expectedPerOp,
                                        long expectedPriceSell, String day, long adminDailyCoinCap);

    /** What a player has sold to shops on a shop day: items per listing, and coins earned from admin shops. */
    record DailySales(java.util.Map<UUID, Long> itemsByListing, long adminCoins) {
        public static final DailySales NONE = new DailySales(java.util.Map.of(), 0L);

        public long items(UUID listingId) {
            return itemsByListing.getOrDefault(listingId, 0L);
        }
    }

    CompletableFuture<DailySales> getDailySales(UUID player, String day);

    /** Deletes daily sales of shop days before {@code beforeDay}; returns how many rows went. */
    CompletableFuture<Integer> pruneDailySales(String beforeDay);

    CompletableFuture<Boolean> placeAuction(
            UUID sellerUuid,
            String sellerName,
            ItemStack item,
            int quantity,
            long startPrice,
            Long buyoutPrice,
            long expiresAt,
            int listingFeePercent,
            int maxListings,
            RegistryAccess registryAccess
    );

    /**
     * Places a bid, escrowing the amount and refunding the previous bidder. If fewer than
     * {@code antiSnipeWindowSeconds} remain, the auction is extended to {@code antiSnipeExtensionSeconds}
     * from now so last-second bids can be answered. With {@code settleAtBuyout}, a bid at or above a buy-now price
     * that is still available changes nothing and returns {@code REACHES_BUYOUT}: the caller runs {@link #buyout}.
     * The previous bidder and the refund are read in the same transaction (audit L11).
     */
    CompletableFuture<AuctionBidResult> placeBid(
            UUID auctionId, UUID bidderUuid, String bidderName, long bidAmount,
            long antiSnipeWindowSeconds, long antiSnipeExtensionSeconds, boolean settleAtBuyout);

    /** Buys the auction at its buyout price; the seller, payout and refunded bidder come from the same transaction. */
    CompletableFuture<AuctionBuyoutResult> buyout(
            UUID auctionId, UUID buyerUuid, String buyerName, int serverTaxPercent);

    CompletableFuture<Boolean> cancelAuction(UUID auctionId, UUID requesterUuid);

    CompletableFuture<List<AuctionRecord>> getActiveAuctions(RegistryAccess registryAccess);

    CompletableFuture<List<AuctionRecord>> getPlayerAuctions(UUID sellerUuid, RegistryAccess registryAccess);

    CompletableFuture<List<AuctionRecord>> getPlayerBids(UUID bidderUuid, RegistryAccess registryAccess);

    CompletableFuture<List<UUID>> processExpiredAuctions(int serverTaxPercent, RegistryAccess registryAccess);

    // ---------------------------------------------------------------- mail (see MailSql)

    /** Stores a mail for its recipients; the new id, or -1 when it reaches nobody. */
    CompletableFuture<Long> sendMail(net.ledok.economy_ld.mail.MailDraft draft);

    /** {@link #sendMail} once per {@code paymentId}: a recorded id returns its mail, nothing sent (1.0.16). */
    CompletableFuture<net.ledok.economy_ld.api.MailSendResult> sendMailOnce(net.ledok.economy_ld.mail.MailDraft draft,
                                                                            String paymentId);

    /** A player's mail, newest first (expired, deleted and other players' mail left out). */
    CompletableFuture<List<net.ledok.economy_ld.mail.Mail>> listMail(UUID player);

    CompletableFuture<Integer> countUnreadMail(UUID player);

    CompletableFuture<Void> markMailRead(UUID player, long mailId);

    /**
     * Marks a mail's items and coins taken and credits the coins, in one transaction; empty when
     * the mail is gone, already claimed, or carries nothing. The caller hands the items over.
     */
    CompletableFuture<Optional<net.ledok.economy_ld.mail.Mail>> claimMail(UUID player, long mailId);

    /** Hides a mail for the player; false while it still holds items or coins. */
    CompletableFuture<Boolean> deleteMail(UUID player, long mailId);

    /** Hides every read mail that holds nothing any more; how many. */
    CompletableFuture<Integer> deleteReadMail(UUID player);

    /** Removes a mail from everyone. */
    CompletableFuture<Boolean> recallMail(long mailId);

    /** Staff mail for the log, newest first: one sender's, or everyone's ({@code sender} null). */
    CompletableFuture<List<net.ledok.economy_ld.mail.SentMail>> listSentMail(@org.jetbrains.annotations.Nullable UUID sender, int limit);

    CompletableFuture<Void> cleanExpiredMail();

    /** A player shop's newest trades and what it earned and paid since {@code totalsSince} (epoch seconds). */
    CompletableFuture<ShopSales> getShopSales(UUID shopId, int limit, long totalsSince);

    record ShopSales(List<net.ledok.economy_ld.shop.ShopSale> sales, long earned, long paid) {
    }

    /**
     * Deletes up to {@code limit} rows each of {@code transactions} and {@code shop_sales} written before
     * {@code beforeSeconds} (epoch seconds), oldest first; how many went from each. Nothing else is touched.
     */
    CompletableFuture<PrunedHistory> pruneHistory(long beforeSeconds, int limit);

    record PrunedHistory(int transactions, int shopSales) {
    }

    /** Items of a player's mail that expired unclaimed (kept since 1.0.14, audit M1), newest first. */
    CompletableFuture<List<MailSql.ExpiredItem>> listExpiredMailItems(UUID player, boolean includeRestored, int limit);

    /** Mails every kept, not yet restored item back to the player; how many item stacks were sent. */
    CompletableFuture<Integer> restoreExpiredMailItems(UUID player);

    CompletableFuture<Integer> getEffectiveListingLimit(UUID playerUuid, int defaultLimit);

    CompletableFuture<Integer> getAuctionBonusLimit(UUID playerUuid);

    CompletableFuture<Void> setAuctionBonusLimit(UUID playerUuid, int bonus);

    CompletableFuture<Integer> adjustAuctionBonusLimit(UUID playerUuid, int delta);
}
