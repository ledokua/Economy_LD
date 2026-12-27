package net.ledok.economy_ld.manager;

import net.ledok.economy_ld.config.ConfigLoader;
import net.ledok.economy_ld.config.EconomyConfig;
import net.ledok.economy_ld.auction.AuctionBidResult;
import net.ledok.economy_ld.auction.AuctionBuyoutResult;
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
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class EconomyManager {
    private static EconomyManager instance;

    private final Logger logger;
    private final Set<UUID> adminModeActive = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private volatile EconomyConfig config;
    private volatile ThreadPoolExecutor dbExecutor;
    private volatile EconomyDatabase database;
    /** Set when the server starts stopping: no new economy actions, only the follow-ups of earlier ones. */
    private volatile boolean stopping;

    private EconomyManager(Logger logger) {
        this.logger = logger;
        // At mod init nothing is opened yet: a broken file gives defaults here, and start() refuses it.
        this.config = ConfigLoader.loadOrDefaults(logger);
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

    /** Opens the database in the game directory (no server known). Does nothing while one is already open. */
    public synchronized void start() {
        start(null);
    }

    /**
     * Opens the database for the server that is starting (in single player inside its world folder, audit L14).
     * Does nothing while one is already open.
     */
    public synchronized void start(@Nullable net.minecraft.server.MinecraftServer server) {
        if (database != null) {
            return;
        }
        // A broken config throws here (ConfigLoader.ConfigException, naming the file and the JSON error), so
        // the server fails to start instead of opening the default database file with default fees.
        if (server != null && !server.isDedicatedServer()) {
            // In single player a crash here would take the whole game down; each world has its own database
            // (audit L14), so run on defaults with a loud warning instead.
            try {
                this.config = ConfigLoader.load(logger);
            } catch (ConfigLoader.ConfigException e) {
                logger.error("Economy config is broken; this single-player world runs on defaults: {}", e.getMessage());
                this.config = ConfigLoader.loadOrDefaults(logger);
            }
        } else {
            this.config = ConfigLoader.load(logger);
        }
        stoppingFollowUps.clear();
        // Nothing from a previous world may be flushed into this one's database.
        net.ledok.economy_ld.mail.MailBatcher.failPending("the previous server stopped before the mail was sent");
        // A plain single-thread pool, so the shutdown drain can see when every queued task has finished.
        this.dbExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread thread = new Thread(r, "economy-ld-db");
            thread.setDaemon(true);
            return thread;
        });
        this.stopping = false;
        EconomyDatabase opened = DatabaseFactory.create(config, dbExecutor, server);
        opened.initialize().join();
        net.ledok.economy_ld.db.MailSql.setSystemExpiryDays(config.mail.systemExpiryDays);
        this.database = opened;
        logger.info("Economy database opened ({})", DatabaseFactory.sqlitePath(config, server));
        // Daily sell counts only matter for today; a week back is plenty for questions afterwards.
        opened.pruneDailySales(net.ledok.economy_ld.shop.ShopDay.key(config.shop, 7)).exceptionally(e -> {
            logger.warn("Failed to prune old daily shop sales", e);
            return 0;
        });
        pruneOldHistory();
    }

    /**
     * Deletes transactions and shop sales older than {@code history.keepDays} (0: keeps everything), in batches on the
     * database thread. Runs at server start and once a day.
     */
    public CompletableFuture<Void> pruneOldHistory() {
        EconomyDatabase db = database;
        int days = config.history.keepDays;
        if (db == null || days <= 0) {
            return CompletableFuture.completedFuture(null);
        }
        long before = System.currentTimeMillis() / 1000L - days * 86_400L;
        return net.ledok.economy_ld.db.HistoryPruner.run(db, before, () -> stopping).handle((deleted, e) -> {
            if (e != null) {
                logger.warn("Deleting transactions older than {} days failed; the next pass tries again", days, e);
            } else if (deleted.transactions() > 0 || deleted.shopSales() > 0) {
                logger.info("Deleted {} transactions and {} shop sales older than {} days (history.keepDays)",
                        deleted.transactions(), deleted.shopSales(), days);
            }
            return null;
        });
    }

    /** Whether a server is running and the database is open. */
    public boolean isRunning() {
        return database != null;
    }

    /**
     * Whether new economy actions (a buy, a sale, a bid, a withdraw, a mail claim, a payment) may start: the
     * database is open and the server isn't stopping. From SERVER_STOPPING on this is false, so the shutdown
     * drain ({@link #drainForShutdown}) only has to finish what was already started. Cheap; any thread.
     * Follow-ups of earlier actions (refunds, item hand-outs, mail) don't check it and still run.
     */
    public boolean isAcceptingActions() {
        return database != null && !stopping;
    }

    /**
     * {@link #isAcceptingActions()} for a player's action: when refused, tells them with a toast
     * ({@code economy_ld.toast.stopping}). Server thread.
     */
    public boolean acceptsActionFrom(net.minecraft.server.level.ServerPlayer player) {
        if (isAcceptingActions()) {
            return true;
        }
        net.ledok.economy_ld.network.EcoNotices.toast(player,
                net.ledok.economy_ld.network.packet.s2c.EcoNoticeS2CPacket.Severity.WARNING, "economy_ld.toast.stopping");
        return false;
    }

    /** Follow-ups posted from other threads while the server is stopping; run on the server thread by the drain. */
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> stoppingFollowUps =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    /**
     * Runs {@code task} on the server thread: use this instead of {@code server.execute} for every hop back
     * from a database future. Once {@code MinecraftServer.runServer} has set {@code stopped} (before
     * SERVER_STOPPING fires), {@code server.execute} no longer queues but runs the task inline on the calling
     * thread — the database thread. While stopping, tasks from other threads are therefore queued here and run
     * on the server thread by {@link #drainForShutdown} and {@link #shutdown}.
     */
    public static void onServer(net.minecraft.server.MinecraftServer server, Runnable task) {
        EconomyManager manager = instance;
        if (manager != null && manager.stopping && !server.isSameThread()) {
            manager.stoppingFollowUps.add(task);
            return;
        }
        server.execute(task);
    }

    /** Runs the queued stopping follow-ups. Server thread only. */
    private void runStoppingFollowUps() {
        Runnable task;
        while ((task = stoppingFollowUps.poll()) != null) {
            try {
                task.run();
            } catch (Throwable t) {
                logger.error("Economy follow-up failed during shutdown", t);
            }
        }
    }

    /**
     * At SERVER_STOPPING, on the server thread, while players are still online: refuses new actions, then
     * waits until every queued database task has finished and the follow-ups they posted with
     * {@link #onServer} (item hand-outs, refunds, mail claims) have run on this thread, sending the mail they
     * batch, until nothing is left or {@code timeoutMillis} passes.
     */
    public void drainForShutdown(net.minecraft.server.MinecraftServer server, long timeoutMillis) {
        stopping = true;
        if (database == null) {
            return;
        }
        if (!server.isSameThread()) {
            logger.warn("Economy shutdown drain called off the server thread; follow-ups may be lost");
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        boolean[] timedOut = {false};
        // managedBlock runs the server's pending tasks (ignoring the tick budget) until the condition holds.
        server.managedBlock(() -> {
            runStoppingFollowUps();
            if (database != null) {
                net.ledok.economy_ld.mail.MailBatcher.flush();
            }
            // Idle first, then the queue: a task that finishes after the poll above has already queued its
            // follow-up by the time it counts as completed.
            boolean idle = databaseIdle();
            if (idle && stoppingFollowUps.isEmpty() && !net.ledok.economy_ld.mail.MailBatcher.hasPending()) {
                return true;
            }
            if (System.nanoTime() - deadline > 0) {
                timedOut[0] = true;
                return true;
            }
            return false;
        });
        if (timedOut[0]) {
            ThreadPoolExecutor executor = dbExecutor;
            logger.error("Economy shutdown: work still pending after {} ms ({} database tasks, {} follow-ups); "
                            + "anything still running may not reach its player",
                    timeoutMillis, executor == null ? 0 : executor.getTaskCount() - executor.getCompletedTaskCount(),
                    stoppingFollowUps.size());
        } else {
            logger.info("Economy shutdown: pending economy work finished");
        }
    }

    /** Whether the database thread has finished every task queued so far. */
    private boolean databaseIdle() {
        ThreadPoolExecutor executor = dbExecutor;
        return executor == null || executor.getCompletedTaskCount() == executor.getTaskCount();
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

    /** Newest trades a shop's sales window shows. */
    public static final int SHOP_SALES_SHOWN = 100;
    /** Days behind the earned / paid totals of a shop's sales window. */
    public static final int SHOP_SALES_TOTAL_DAYS = 7;

    /** A player shop's newest trades and its totals of the last {@link #SHOP_SALES_TOTAL_DAYS} days (1.0.18). */
    public CompletableFuture<EconomyDatabase.ShopSales> getShopSales(UUID shopId) {
        return requireDatabase().getShopSales(shopId, SHOP_SALES_SHOWN,
                System.currentTimeMillis() / 1000L - SHOP_SALES_TOTAL_DAYS * 86_400L);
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

    /**
     * As {@link #give(UUID, String, long)}, but refuses instead of clamping at {@link EconomyDatabase#MAX_BALANCE}:
     * false, and nothing changes, when the new balance would be over it (admin {@code /eco give}, audit L8).
     */
    public CompletableFuture<Boolean> giveWithinCap(UUID uuid, String username, long amount) {
        if (amount <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be greater than 0"));
        }
        if (amount > EconomyDatabase.MAX_BALANCE) {
            return CompletableFuture.completedFuture(false);
        }
        return requireDatabase().addBalanceWithinCap(uuid, username, amount);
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

    /**
     * {@link #give(UUID, String, long, String, String)} applied at most once per {@code paymentId} (1.0.16), for callers
     * that retry when they can't tell whether a payment went through. The credit, its {@code transactions} row and the id
     * are written in one database transaction. Calling again with the same id changes nothing and returns
     * {@link net.ledok.economy_ld.api.PaymentResult#ALREADY_APPLIED}, or {@code CONFLICT} when the id was recorded for
     * another player, amount, kind or type. {@code paymentId}: 1–128 characters, namespaced by the caller
     * ({@code "mymod:reward:<id>"}); one id space for give, take and {@code EconomyMail.send(draft, id)}, kept forever.
     */
    public CompletableFuture<net.ledok.economy_ld.api.PaymentResult> give(UUID uuid, String username, long amount,
                                                                          String type, @Nullable String note,
                                                                          String paymentId) {
        if (amount <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be greater than 0"));
        }
        if (amount > EconomyDatabase.MAX_BALANCE) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be at most " + EconomyDatabase.MAX_BALANCE));
        }
        IllegalArgumentException bad = checkPaymentId(paymentId);
        if (bad != null) {
            return CompletableFuture.failedFuture(bad);
        }
        return requireDatabase().addBalanceOnce(uuid, username, amount, logType(type), logNote(note), paymentId);
    }

    /**
     * {@link #take(UUID, String, long, String, String)} applied at most once per {@code paymentId} (1.0.16); rules as in
     * {@link #give(UUID, String, long, String, String, String)}. Too little money returns {@code INSUFFICIENT_FUNDS} and
     * records nothing, so a later call with the same id is judged fresh.
     */
    public CompletableFuture<net.ledok.economy_ld.api.PaymentResult> take(UUID uuid, String username, long amount,
                                                                          String type, @Nullable String note,
                                                                          String paymentId) {
        if (amount <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Amount must be greater than 0"));
        }
        IllegalArgumentException bad = checkPaymentId(paymentId);
        if (bad != null) {
            return CompletableFuture.failedFuture(bad);
        }
        return requireDatabase().takeBalanceOnce(uuid, username, amount, logType(type), logNote(note), paymentId);
    }

    /** A recorded payment id (give, take or mail), or empty when it was never applied (1.0.16). */
    public CompletableFuture<java.util.Optional<net.ledok.economy_ld.api.PaymentRecord>> findPayment(String paymentId) {
        IllegalArgumentException bad = checkPaymentId(paymentId);
        if (bad != null) {
            return CompletableFuture.failedFuture(bad);
        }
        return requireDatabase().findPayment(paymentId);
    }

    /** Whether a payment id was applied (give, take or mail), for a restart or a failed future (1.0.16). */
    public CompletableFuture<Boolean> isPaymentApplied(String paymentId) {
        return findPayment(paymentId).thenApply(java.util.Optional::isPresent);
    }

    /** Null when {@code paymentId} is usable: 1 to 128 characters, not blank. */
    public static @Nullable IllegalArgumentException checkPaymentId(@Nullable String paymentId) {
        if (paymentId == null || paymentId.isBlank()) {
            return new IllegalArgumentException("Payment id must not be blank");
        }
        if (paymentId.length() > 128) {
            return new IllegalArgumentException("Payment id must be at most 128 characters");
        }
        return null;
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

    /** A bid at or above an available buy-now price comes back as {@code REACHES_BUYOUT} while buyout is enabled. */
    public CompletableFuture<AuctionBidResult> placeBid(
            UUID auctionId, UUID bidderUuid, String bidderName, long bidAmount) {
        return requireDatabase().placeBid(auctionId, bidderUuid, bidderName, bidAmount,
                config.auction.antiSnipeWindowSeconds, config.auction.antiSnipeExtensionSeconds,
                config.auction.buyoutEnabled);
    }

    public CompletableFuture<AuctionBuyoutResult> buyout(
            UUID auctionId, UUID buyerUuid, String buyerName, int serverTaxPercent) {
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
     * <p>
     * The future completes (off the server thread) once that mail is stored, at the end of the tick, and fails
     * when it couldn't be stored or no database is open, so a caller can fall back (pay directly, drop, log).
     */
    public CompletableFuture<Void> deliverCurrency(UUID playerUuid, long amount, String reason) {
        if (database == null) {
            return undeliverable(playerUuid, reason, amount + " coins");
        }
        return net.ledok.economy_ld.mail.MailBatcher.add(playerUuid, reason, null, 0, Math.min(amount, EconomyDatabase.MAX_BALANCE));
    }

    /**
     * Mails items to a player; see {@link #deliverCurrency} for how one moment's deliveries are grouped and
     * when the future completes.
     */
    public CompletableFuture<Void> deliverItem(UUID playerUuid, ItemStack stack, int quantity, String reason) {
        if (database == null) {
            return undeliverable(playerUuid, reason, quantity + " x " + stack);
        }
        return net.ledok.economy_ld.mail.MailBatcher.add(playerUuid, reason, stack, quantity, 0L);
    }

    private CompletableFuture<Void> undeliverable(UUID playerUuid, String reason, String what) {
        logger.error("Can't mail {} to {} ({}): the economy database is not open", what, playerUuid, reason);
        return CompletableFuture.failedFuture(new IllegalStateException("Economy database is not available"));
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

    /**
     * Rereads the config file. When it can't be read or parsed the current config stays in use and the future
     * fails with a {@link ConfigLoader.ConfigException} whose message names the file and the error. The database
     * file and type are only read when a server starts.
     */
    public CompletableFuture<Void> reloadConfig() {
        return CompletableFuture.runAsync(() -> {
            EconomyConfig reloaded;
            try {
                reloaded = ConfigLoader.load(logger);
            } catch (ConfigLoader.ConfigException e) {
                logger.error("Config reload failed, keeping the current config: {}", e.getMessage(), e);
                throw e;
            }
            this.config = reloaded;
            net.ledok.economy_ld.db.MailSql.setSystemExpiryDays(config.mail.systemExpiryDays);
            logger.info("Economy config reloaded");
        });
    }

    /**
     * Closes the database when the server stops (SERVER_STOPPED, after {@link #drainForShutdown}); {@link #start()}
     * reopens it for the next one.
     *
     * @return true when the database thread finished every queued task; false when it was still busy after the
     *         wait, so the caller keeps what those tasks need (the registry access) instead of pulling it away
     */
    public synchronized boolean shutdown() {
        stopping = true;
        // Anything left from a drain that timed out: run its follow-ups and send their mail while the
        // database can still take it (SERVER_STOPPED runs on the server thread).
        runStoppingFollowUps();
        if (database != null) {
            net.ledok.economy_ld.mail.MailBatcher.flush();
        }
        EconomyDatabase closing = database;
        boolean terminated = true;
        // Let queued writes finish, so the next world's database thread never overlaps this one's.
        ThreadPoolExecutor executor = dbExecutor;
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                    terminated = false;
                    logger.error("Economy database thread still busy after 30 seconds ({} tasks left); "
                            + "their results may be lost", executor.getTaskCount() - executor.getCompletedTaskCount());
                }
            } catch (InterruptedException e) {
                terminated = false;
                Thread.currentThread().interrupt();
            }
            dbExecutor = null;
        }
        // Follow-ups of the last tasks can still hand out items; mail they add can't be sent any more, so it
        // fails and its callers fall back (logged as a lost mail).
        runStoppingFollowUps();
        database = null;
        net.ledok.economy_ld.mail.MailBatcher.failPending("the server stopped before the mail was sent");
        if (closing != null) {
            try {
                closing.shutdown().join();
            } catch (Exception e) {
                logger.error("Failed to shutdown economy database cleanly", e);
            }
        }
        adminModeActive.clear();
        return terminated;
    }
}
