package net.ledok.economy_ld.manager;

import net.ledok.economy_ld.config.ConfigLoader;
import net.ledok.economy_ld.config.EconomyConfig;
import net.ledok.economy_ld.auction.AuctionRecord;
import net.ledok.economy_ld.db.DatabaseFactory;
import net.ledok.economy_ld.db.EconomyDatabase;
import net.ledok.economy_ld.shop.ShopListing;
import net.ledok.economy_ld.shop.ShopRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;

import java.util.UUID;
import org.jetbrains.annotations.Nullable;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.List;
import java.util.Set;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class EconomyManager {
    private static EconomyManager instance;

    private final Logger logger;
    private final Set<UUID> adminModeActive = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private volatile EconomyConfig config;
    private ExecutorService dbExecutor;
    private volatile EconomyDatabase database;

    private EconomyManager(Logger logger) {
        this.logger = logger;
        this.config = ConfigLoader.load(logger);
    }

    /**
     * Creates the manager and loads the config. The database is not opened here: {@link #start()} opens it
     * when a server starts and {@link #shutdown()} closes it when that server stops, so single player can
     * load world after world, and a client that only joins remote servers never creates a database.
     */
    public static synchronized EconomyManager initialize(Logger logger) {
        if (instance == null) {
            instance = new EconomyManager(logger);
        }
        return instance;
    }

    public static EconomyManager getInstance() {
        if (instance == null) {
            throw new IllegalStateException("EconomyManager is not initialized");
        }
        return instance;
    }

    /** Opens the database for the server that is starting. Does nothing while one is already open. */
    public synchronized void start() {
        if (database != null) {
            return;
        }
        this.config = ConfigLoader.load(logger);
        this.dbExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "economy-ld-db");
            thread.setDaemon(true);
            return thread;
        });
        EconomyDatabase opened = DatabaseFactory.create(config, dbExecutor);
        opened.initialize().join();
        net.ledok.economy_ld.db.MailSql.setSystemExpiryDays(config.mail.systemExpiryDays);
        this.database = opened;
        logger.info("Economy database opened ({})", config.sqlite.file);
        // Daily sell counts only matter for today; a week back is plenty for questions afterwards.
        opened.pruneDailySales(net.ledok.economy_ld.shop.ShopDay.key(config.shop, 7)).exceptionally(e -> {
            logger.warn("Failed to prune old daily shop sales", e);
            return 0;
        });
    }

    /** Whether a server is running and the database is open. */
    public boolean isRunning() {
        return database != null;
    }

    public EconomyConfig getConfig() {
        return config;
    }

    public EconomyDatabase requireDatabase() {
        if (database == null) {
            throw new IllegalStateException("Economy database is not available");
        }
        return database;
    }

    /** A balance read that writes nothing (0 for a player without a wallet), for frequent refreshes. */
    public CompletableFuture<Long> peekBalance(UUID uuid) {
        return requireDatabase().peekBalance(uuid);
    }

    public CompletableFuture<Long> getBalance(UUID uuid, String username) {
        return requireDatabase().getBalance(uuid, username);
    }

    public CompletableFuture<OptionalLong> getBalanceByUsername(String username) {
        return requireDatabase().getBalanceByUsername(username);
    }

    public CompletableFuture<Optional<UUID>> getUuidByUsername(String username) {
        return requireDatabase().getUuidByUsername(username);
    }

    public CompletableFuture<Optional<String>> getUsernameByUuid(UUID uuid) {
        return requireDatabase().getUsernameByUuid(uuid);
    }

    public CompletableFuture<List<String>> getAllUsernames() {
        return requireDatabase().getAllUsernames();
    }

    public boolean toggleAdminMode(UUID uuid) {
        if (adminModeActive.contains(uuid)) {
            adminModeActive.remove(uuid);
            return false;
        } else {
            adminModeActive.add(uuid);
            return true;
        }
    }

    public boolean isAdminModeActive(UUID uuid) {
        return adminModeActive.contains(uuid);
    }

    public void clearAdminMode(UUID uuid) {
        adminModeActive.remove(uuid);
    }

    public int getAuctionConfig_listingFeePercent() {
        return this.config.auction.listingFeePercent;
    }

    public int getAuctionConfig_serverTaxPercent() {
        return this.config.auction.serverTaxPercent;
    }

    public int getAuctionConfig_defaultMaxListings() {
        return this.config.auction.defaultMaxListingsPerPlayer;
    }

    /** LuckPerms meta that replaces {@code defaultMaxListingsPerPlayer} for a player or group. */
    public static final String META_MAX_LISTINGS = "economy_ld.auction_max_listings";

    /**
     * A player's listing limit before {@code /ah bonus_listing_limit} grants: the LuckPerms meta
     * {@link #META_MAX_LISTINGS} (like OPAC's claim limits), else the config's default. The meta is
     * only readable while LuckPerms has the player loaded, so offline players get the default.
     */
    public int baseListingLimit(UUID playerUuid) {
        Integer meta = net.ledok.economy_ld.util.PermissionHelper.metaInt(playerUuid, META_MAX_LISTINGS);
        return meta != null ? Math.max(1, meta) : getAuctionConfig_defaultMaxListings();
    }

    public boolean getAuctionConfig_buyoutEnabled() {
        return this.config.auction.buyoutEnabled;
    }

    public String getAuctionConfig_accessMode() {
        return this.config.auction.accessMode;
    }

    public CompletableFuture<Void> give(UUID uuid, String username, long amount) {
        if (amount <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be greater than 0"));
        }
        if (amount > EconomyDatabase.MAX_BALANCE) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be at most " + EconomyDatabase.MAX_BALANCE));
        }
        return requireDatabase().addBalance(uuid, username, amount);
    }

    /**
     * Credits a wallet and logs it in {@code transactions}, in one database transaction — for payments from other mods
     * (dungeon and raid rewards, dailies, refunds), so they show up in {@code /eco history}. {@code type} is a short code
     * such as {@code RAID_REWARD} (upper-cased, at most 16 characters); {@code note} says what paid (at most 255
     * characters, may be null). The row has no sender ({@code from_uuid} null: the server). Same limits as
     * {@link #give(UUID, String, long)}.
     */
    public CompletableFuture<Void> give(UUID uuid, String username, long amount, String type, @Nullable String note) {
        if (amount <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be greater than 0"));
        }
        if (amount > EconomyDatabase.MAX_BALANCE) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be at most " + EconomyDatabase.MAX_BALANCE));
        }
        return requireDatabase().addBalanceLogged(uuid, username, amount, logType(type), logNote(note));
    }

    /**
     * Debits a wallet and logs it ({@code from_uuid} the player, no receiver), in one database transaction; false
     * (and no row) when the funds are short. {@code type} and {@code note} as in {@link #give(UUID, String, long, String, String)}.
     */
    public CompletableFuture<Boolean> take(UUID uuid, String username, long amount, String type, @Nullable String note) {
        if (amount <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be greater than 0"));
        }
        return requireDatabase().takeBalanceLogged(uuid, username, amount, logType(type), logNote(note));
    }

    /** A transaction type as stored: trimmed, upper case, at most 16 characters; "EXTERNAL" when blank. */
    static String logType(@Nullable String type) {
        String t = type == null ? "" : type.trim().toUpperCase(java.util.Locale.ROOT);
        if (t.isEmpty()) {
            return "EXTERNAL";
        }
        return t.length() > 16 ? t.substring(0, 16) : t;
    }

    /** A transaction note as stored: at most 255 characters; null stays null. */
    static String logNote(@Nullable String note) {
        if (note == null) {
            return null;
        }
        return note.length() > 255 ? note.substring(0, 255) : note;
    }

    public CompletableFuture<Boolean> take(UUID uuid, String username, long amount) {
        if (amount <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be greater than 0"));
        }
        return requireDatabase().takeBalance(uuid, username, amount);
    }

    public CompletableFuture<List<EconomyDatabase.TopBalance>> getTopBalances(int limit) {
        return requireDatabase().getTopBalances(limit);
    }

    public CompletableFuture<List<EconomyDatabase.TransactionEntry>> getTransactionHistory(UUID uuid, int limit) {
        return requireDatabase().getTransactionHistory(uuid, limit);
    }

    public CompletableFuture<Void> logTransaction(String type, UUID fromUuid, UUID toUuid, long amount, String note) {
        return requireDatabase().logTransaction(type, fromUuid, toUuid, amount, note);
    }

    public CompletableFuture<Void> set(UUID uuid, String username, long balance) {
        if (balance < 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Balance cannot be negative"));
        }
        if (balance > EconomyDatabase.MAX_BALANCE) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Balance must be at most " + EconomyDatabase.MAX_BALANCE));
        }
        return requireDatabase().setBalance(uuid, username, balance);
    }

    public CompletableFuture<Boolean> transfer(UUID fromUuid, String fromUsername, UUID toUuid, String toUsername, long amount) {
        if (amount <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be greater than 0"));
        }
        if (fromUuid.equals(toUuid)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Cannot transfer to self"));
        }
        return requireDatabase().transfer(fromUuid, fromUsername, toUuid, toUsername, amount);
    }

    public CompletableFuture<Void> upsertShop(
            UUID shopId,
            UUID ownerUuid,
            boolean isAdmin,
            ResourceLocation dimension,
            BlockPos pos
    ) {
        return requireDatabase().upsertShop(shopId, ownerUuid, isAdmin, dimension, pos);
    }

    public CompletableFuture<Optional<ShopRecord>> getShop(UUID shopId) {
        return requireDatabase().getShop(shopId);
    }

    public CompletableFuture<List<ShopListing>> deleteShop(UUID shopId) {
        return requireDatabase().deleteShop(shopId);
    }

    public CompletableFuture<Void> addListing(UUID shopId, ItemStack item, Long priceBuy, Long priceSell, int perOp, Long buyCap,
                                              Long dailyLimit) {
        return requireDatabase().addListing(shopId, item, priceBuy, priceSell, perOp, buyCap, dailyLimit);
    }

    public CompletableFuture<List<ShopListing>> getListings(UUID shopId) {
        return requireDatabase().getListings(shopId);
    }

    public CompletableFuture<Optional<ShopListing>> removeListingReturningStock(UUID shopId, UUID listingId) {
        return requireDatabase().removeListingReturningStock(shopId, listingId);
    }

    public CompletableFuture<Boolean> takeStock(UUID shopId, UUID listingId, long quantity) {
        if (quantity <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Quantity must be greater than 0"));
        }
        return requireDatabase().takeStock(shopId, listingId, quantity);
    }

    public CompletableFuture<Void> removeListing(UUID listingId) {
        return requireDatabase().removeListing(listingId);
    }

    public CompletableFuture<Void> updateListing(UUID listingId, Long priceBuy, Long priceSell, int perOp, Long buyCap,
                                                 Long dailyLimit) {
        return requireDatabase().updateListing(listingId, priceBuy, priceSell, perOp, buyCap, dailyLimit);
    }

    public CompletableFuture<Boolean> restockListing(UUID listingId, int quantity) {
        if (quantity <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Quantity must be greater than 0"));
        }
        return requireDatabase().restockListing(listingId, quantity);
    }

    public CompletableFuture<Boolean> buyItem(UUID listingId, UUID buyerUuid, String buyerUsername, int ops, int expectedPerOp, long expectedPriceBuy) {
        if (ops <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Operation count must be greater than 0"));
        }
        return requireDatabase().buyItem(listingId, buyerUuid, buyerUsername, ops, expectedPerOp, expectedPriceBuy);
    }

    /** Sells to a listing on today's shop day, against the seller's daily limits ({@link #adminDailyCoinCap}). */
    public CompletableFuture<Boolean> sellItem(UUID listingId, UUID sellerUuid, String sellerUsername, int ops, int expectedPerOp, long expectedPriceSell) {
        if (ops <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Operation count must be greater than 0"));
        }
        return requireDatabase().sellItem(listingId, sellerUuid, sellerUsername, ops, expectedPerOp, expectedPriceSell,
                shopDay(), adminDailyCoinCap(sellerUuid));
    }

    /** The shop day running now, the key daily sell limits count against. */
    public String shopDay() {
        return net.ledok.economy_ld.shop.ShopDay.today(config.shop);
    }

    /**
     * The most coins this player may earn per shop day from admin shops: the LuckPerms meta
     * {@code economy_ld.shop_daily_sell_coins} when set, else {@code shop.adminSellDailyCoins}; 0 = no cap.
     */
    public long adminDailyCoinCap(UUID player) {
        Integer meta = net.ledok.economy_ld.util.PermissionHelper.metaInt(player, "economy_ld.shop_daily_sell_coins");
        return meta != null ? Math.max(0, meta) : config.shop.adminSellDailyCoins;
    }

    /** What the player has sold to shops today (items per listing, coins from admin shops). */
    public CompletableFuture<EconomyDatabase.DailySales> getDailySales(UUID player) {
        return requireDatabase().getDailySales(player, shopDay());
    }

    public CompletableFuture<Boolean> placeAuction(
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
    ) {
        return requireDatabase().placeAuction(
                sellerUuid,
                sellerName,
                item,
                quantity,
                startPrice,
                buyoutPrice,
                expiresAt,
                listingFeePercent,
                maxListings,
                registryAccess
        );
    }

    public CompletableFuture<Boolean> placeBid(UUID auctionId, UUID bidderUuid, String bidderName, long bidAmount) {
        return requireDatabase().placeBid(auctionId, bidderUuid, bidderName, bidAmount,
                config.auction.antiSnipeWindowSeconds, config.auction.antiSnipeExtensionSeconds);
    }

    public CompletableFuture<Boolean> buyout(UUID auctionId, UUID buyerUuid, String buyerName, int serverTaxPercent) {
        return requireDatabase().buyout(auctionId, buyerUuid, buyerName, serverTaxPercent);
    }

    public CompletableFuture<Boolean> cancelAuction(UUID auctionId, UUID requesterUuid) {
        return requireDatabase().cancelAuction(auctionId, requesterUuid);
    }

    public CompletableFuture<List<AuctionRecord>> getActiveAuctions(RegistryAccess registryAccess) {
        return requireDatabase().getActiveAuctions(registryAccess);
    }

    public CompletableFuture<List<AuctionRecord>> getPlayerAuctions(UUID sellerUuid, RegistryAccess registryAccess) {
        return requireDatabase().getPlayerAuctions(sellerUuid, registryAccess);
    }

    public CompletableFuture<List<AuctionRecord>> getPlayerBids(UUID bidderUuid, RegistryAccess registryAccess) {
        return requireDatabase().getPlayerBids(bidderUuid, registryAccess);
    }

    public CompletableFuture<List<UUID>> processExpiredAuctions(int serverTaxPercent, RegistryAccess registryAccess) {
        return requireDatabase().processExpiredAuctions(serverTaxPercent, registryAccess);
    }

    /**
     * Mails coins to a player (other mods' rewards, offline payments). Deliveries a player gets in the
     * same tick for the same topic — a dungeon's coins and its loot — arrive as one mail.
     */
    public CompletableFuture<Void> deliverCurrency(UUID playerUuid, long amount, String reason) {
        net.ledok.economy_ld.mail.MailBatcher.add(playerUuid, reason, null, 0, Math.min(amount, EconomyDatabase.MAX_BALANCE));
        return CompletableFuture.completedFuture(null);
    }

    /** Mails items to a player; see {@link #deliverCurrency} for how one moment's deliveries are grouped. */
    public CompletableFuture<Void> deliverItem(UUID playerUuid, ItemStack stack, int quantity, String reason) {
        net.ledok.economy_ld.mail.MailBatcher.add(playerUuid, reason, stack, quantity, 0L);
        return CompletableFuture.completedFuture(null);
    }

    /** The mail database, for {@link net.ledok.economy_ld.mail.EconomyMail}. */
    public EconomyDatabase mailDatabase() {
        return requireDatabase();
    }

    public CompletableFuture<Integer> getEffectiveListingLimit(UUID playerUuid, int defaultLimit) {
        return requireDatabase().getEffectiveListingLimit(playerUuid, defaultLimit);
    }

    public CompletableFuture<Integer> getAuctionBonusLimit(UUID playerUuid) {
        return requireDatabase().getAuctionBonusLimit(playerUuid);
    }

    public CompletableFuture<Void> setAuctionBonusLimit(UUID playerUuid, int bonus) {
        return requireDatabase().setAuctionBonusLimit(playerUuid, bonus);
    }

    public CompletableFuture<Integer> adjustAuctionBonusLimit(UUID playerUuid, int delta) {
        return requireDatabase().adjustAuctionBonusLimit(playerUuid, delta);
    }

    public CompletableFuture<Void> reloadConfig() {
        return CompletableFuture.runAsync(() -> {
            this.config = ConfigLoader.load(logger);
            net.ledok.economy_ld.db.MailSql.setSystemExpiryDays(config.mail.systemExpiryDays);
            logger.info("Economy config reloaded");
        });
    }

    /** Closes the database when the server stops; {@link #start()} reopens it for the next one. */
    public synchronized void shutdown() {
        EconomyDatabase closing = database;
        database = null;
        // Let queued writes finish, so the next world's database thread never overlaps this one's.
        if (dbExecutor != null) {
            dbExecutor.shutdown();
            try {
                if (!dbExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                    logger.warn("Economy database thread did not finish within 10 seconds");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            dbExecutor = null;
        }
        if (closing != null) {
            try {
                closing.shutdown().join();
            } catch (Exception e) {
                logger.error("Failed to shutdown economy database cleanly", e);
            }
        }
        adminModeActive.clear();
    }
}
