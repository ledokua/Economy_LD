package net.ledok.economy_ld.db;

import net.ledok.economy_ld.api.MailSendResult;
import net.ledok.economy_ld.api.PaymentKind;
import net.ledok.economy_ld.api.PaymentRecord;
import net.ledok.economy_ld.api.PaymentResult;
import net.ledok.economy_ld.auction.AuctionBidResult;
import net.ledok.economy_ld.auction.AuctionBuyoutResult;
import net.ledok.economy_ld.auction.AuctionRecord;
import net.ledok.economy_ld.shop.ShopRecord;
import net.ledok.economy_ld.shop.ShopListing;
import net.ledok.economy_ld.util.ItemStackSerializationUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

public abstract class AbstractJdbcEconomyDatabase implements EconomyDatabase {
    protected final ExecutorService executor;

    protected AbstractJdbcEconomyDatabase(ExecutorService executor) {
        this.executor = executor;
    }

    protected abstract Connection connection() throws SQLException;

    protected abstract String transactionsSchema();

    protected abstract String upsertShopSql();

    @Override
    public CompletableFuture<Void> initialize() {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection();
                 Statement statement = conn.createStatement()) {
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS wallets (
                            uuid        VARCHAR(36) PRIMARY KEY,
                            username    VARCHAR(16) NOT NULL,
                            balance     BIGINT NOT NULL DEFAULT 0
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS shops (
                            id          VARCHAR(36) PRIMARY KEY,
                            owner_uuid  VARCHAR(36),
                            is_admin    TINYINT(1) NOT NULL,
                            world       VARCHAR(64) NOT NULL,
                            x INT, y INT, z INT,
                            created_at  BIGINT NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS shop_listings (
                            id          VARCHAR(36) PRIMARY KEY,
                            shop_id     VARCHAR(36) NOT NULL,
                            item_nbt    TEXT NOT NULL,
                            price_buy   BIGINT,
                            price_sell  BIGINT,
                            per_op      INT NOT NULL DEFAULT 1,
                            buy_cap     BIGINT,
                            stock       BIGINT,
                            FOREIGN KEY (shop_id) REFERENCES shops(id) ON DELETE CASCADE
                        )
                        """);
                ensureColumnExists(conn, "shop_listings", "per_op", "INT NOT NULL DEFAULT 1");
                ensureColumnExists(conn, "shop_listings", "buy_cap", "BIGINT");
                if (!columnExists(conn, "shop_listings", "daily_limit")) {
                    ensureColumnExists(conn, "shop_listings", "daily_limit", "BIGINT");
                    // Admin shops used to spend a one-off buy cap down; what is left of it becomes each
                    // player's daily limit (once, when the column arrives). Player shops keep their cap.
                    int migrated = statement.executeUpdate("""
                            UPDATE shop_listings SET daily_limit = buy_cap
                            WHERE buy_cap IS NOT NULL AND buy_cap > 0
                              AND shop_id IN (SELECT id FROM shops WHERE is_admin = 1)
                            """);
                    if (migrated > 0) {
                        net.ledok.economy_ld.EconomyLdMod.LOGGER.info(
                                "Admin shop buy caps became per-player daily sell limits on {} listings", migrated);
                    }
                }
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS shop_daily_sales (
                            player_uuid VARCHAR(36) NOT NULL,
                            listing_id  VARCHAR(36) NOT NULL,
                            day         VARCHAR(10) NOT NULL,
                            admin       TINYINT(1) NOT NULL,
                            items       BIGINT NOT NULL,
                            coins       BIGINT NOT NULL,
                            PRIMARY KEY (player_uuid, listing_id, day)
                        )
                        """);
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS shop_daily_sales_day ON shop_daily_sales (day)");
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS auctions (
                            id            VARCHAR(36) PRIMARY KEY,
                            seller_uuid   VARCHAR(36) NOT NULL,
                            item_nbt      TEXT NOT NULL,
                            quantity      INT NOT NULL DEFAULT 1,
                            start_price   BIGINT NOT NULL,
                            buyout_price  BIGINT,
                            current_bid   BIGINT NOT NULL,
                            bidder_uuid   VARCHAR(36),
                            expires_at    BIGINT NOT NULL,
                            status        VARCHAR(16) NOT NULL
                        )
                        """);
                ensureColumnExists(conn, "auctions", "quantity", "INT NOT NULL DEFAULT 1");
                ensureColumnExists(conn, "auctions", "buyout_price", "BIGINT");
                MailSql.createTables(statement);
                MailSql.resetUnreadable();
                // 1.0.8: other mods' attachments (Eden_LD's wardrobe unlocks); mail already stored has none.
                ensureColumnExists(conn, "mail", "extras", "TEXT NOT NULL DEFAULT ''");
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS player_auction_limits (
                            uuid         VARCHAR(36) PRIMARY KEY,
                            bonus        INT NOT NULL DEFAULT 0
                        )
                        """);
                statement.executeUpdate(transactionsSchema());
                // 1.0.16: payment ids, so another mod's retried give / take / mail is applied once. Kept forever.
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS payment_ids (
                            payment_id  VARCHAR(128) PRIMARY KEY,
                            kind        VARCHAR(8) NOT NULL,
                            player_uuid VARCHAR(36),
                            amount      BIGINT NOT NULL,
                            applied     BIGINT NOT NULL,
                            type        VARCHAR(16) NOT NULL,
                            mail_id     BIGINT NOT NULL DEFAULT -1,
                            applied_at  BIGINT NOT NULL
                        )
                        """);
                // 1.0.18: each trade at a player shop, for the owner's sales history. Pruned with the transactions.
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS shop_sales (
                            id          INTEGER PRIMARY KEY AUTOINCREMENT,
                            shop_id     VARCHAR(36) NOT NULL,
                            bought      TINYINT(1) NOT NULL,
                            player_uuid VARCHAR(36) NOT NULL,
                            item_nbt    TEXT NOT NULL,
                            items       BIGINT NOT NULL,
                            coins       BIGINT NOT NULL,
                            timestamp   BIGINT NOT NULL
                        )
                        """);
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS shop_sales_shop ON shop_sales (shop_id)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS shop_sales_time ON shop_sales (timestamp)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS transactions_time ON transactions (timestamp)");
                // Lookups that run on every shop open, every expiry pass (each second) and every
                // history query; without them each one scans a table that only grows.
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS shop_listings_shop ON shop_listings (shop_id)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS auctions_status_expires ON auctions (status, expires_at)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS transactions_from ON transactions (from_uuid)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS transactions_to ON transactions (to_uuid)");
                // Offline /pay and /eco by name (audit L6): served by "username = ? COLLATE NOCASE".
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS wallets_username ON wallets (username COLLATE NOCASE)");
            } catch (SQLException e) {
                throw new RuntimeException("Failed to initialize schema", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Long> getBalance(UUID uuid, String username) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                upsertWallet(conn, uuid, username);
                try (PreparedStatement ps = conn.prepareStatement("SELECT balance FROM wallets WHERE uuid = ?")) {
                    ps.setString(1, uuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return rs.getLong("balance");
                        }
                    }
                }
                return 0L;
            } catch (SQLException e) {
                throw new RuntimeException("Failed to get balance for uuid=" + uuid, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Long> peekBalance(UUID uuid) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("SELECT balance FROM wallets WHERE uuid = ?")) {
                ps.setString(1, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong("balance") : 0L;
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to read balance for uuid=" + uuid, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<OptionalLong> getBalanceByUsername(String username) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("SELECT balance FROM wallets WHERE username = ? COLLATE NOCASE ORDER BY rowid DESC LIMIT 1")) {
                ps.setString(1, username);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return OptionalLong.of(rs.getLong("balance"));
                    }
                }
                return OptionalLong.empty();
            } catch (SQLException e) {
                throw new RuntimeException("Failed to get balance for username=" + username, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Optional<UUID>> getUuidByUsername(String username) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("SELECT uuid FROM wallets WHERE username = ? COLLATE NOCASE ORDER BY rowid DESC LIMIT 1")) {
                ps.setString(1, username);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return Optional.of(UUID.fromString(rs.getString("uuid")));
                    }
                }
                return Optional.empty();
            } catch (SQLException e) {
                throw new RuntimeException("Failed to get uuid for username=" + username, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Optional<String>> getUsernameByUuid(UUID uuid) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("SELECT username FROM wallets WHERE uuid = ?")) {
                ps.setString(1, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return Optional.ofNullable(rs.getString("username"));
                    }
                }
                return Optional.empty();
            } catch (SQLException e) {
                throw new RuntimeException("Failed to get username for uuid=" + uuid, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<List<String>> getAllUsernames() {
        return CompletableFuture.supplyAsync(() -> {
            // Placeholder names (a UUID's first 16 characters: wallets without a known name) aren't suggested.
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("SELECT username FROM wallets WHERE username <> SUBSTR(uuid, 1, 16) ORDER BY username ASC");
                 ResultSet rs = ps.executeQuery()) {
                List<String> usernames = new ArrayList<>();
                while (rs.next()) {
                    String username = rs.getString("username");
                    if (username != null && !username.isBlank()) {
                        usernames.add(username);
                    }
                }
                return usernames;
            } catch (SQLException e) {
                throw new RuntimeException("Failed to load known usernames", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> setBalance(UUID uuid, String username, long balance) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection()) {
                upsertWallet(conn, uuid, username);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE wallets SET username = ?, balance = ? WHERE uuid = ?")) {
                    ps.setString(1, username);
                    ps.setLong(2, balance);
                    ps.setString(3, uuid.toString());
                    ps.executeUpdate();
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to set balance for uuid=" + uuid, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> addBalance(UUID uuid, String username, long delta) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection()) {
                upsertWallet(conn, uuid, username);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE wallets SET username = ?, balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                    ps.setString(1, username);
                    ps.setLong(2, delta);
                    ps.setString(3, uuid.toString());
                    ps.executeUpdate();
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to add balance for uuid=" + uuid, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Boolean> takeBalance(UUID uuid, String username, long amount) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                upsertWallet(conn, uuid, username);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE wallets SET balance = balance - ? WHERE uuid = ? AND balance >= ?")) {
                    ps.setLong(1, amount);
                    ps.setString(2, uuid.toString());
                    ps.setLong(3, amount);
                    return ps.executeUpdate() > 0;
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to take balance for uuid=" + uuid, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> addBalanceLogged(UUID uuid, String username, long delta, String type, String note) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    upsertWallet(conn, uuid, username);
                    long before = walletBalance(conn, uuid);
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE wallets SET username = ?, balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                        ps.setString(1, username);
                        ps.setLong(2, delta);
                        ps.setString(3, uuid.toString());
                        ps.executeUpdate();
                    }
                    // The amount the cap let through, not the one asked for (audit L8).
                    insertTransaction(conn, type, null, uuid, walletBalance(conn, uuid) - before, note);
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to add balance for uuid=" + uuid, e);
            }
        }, executor);
    }

    // ---------------------------------------------------------------- payment ids (1.0.16)

    private static @Nullable PaymentRecord readPayment(Connection conn, String paymentId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT kind, player_uuid, amount, applied, type, mail_id, "
                + "applied_at FROM payment_ids WHERE payment_id = ?")) {
            ps.setString(1, paymentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String player = rs.getString(2);
                return new PaymentRecord(paymentId, PaymentKind.valueOf(rs.getString(1)),
                        player == null ? null : UUID.fromString(player), rs.getLong(3), rs.getLong(4), rs.getString(5),
                        rs.getLong(6), rs.getLong(7));
            }
        }
    }

    private static void insertPayment(Connection conn, PaymentRecord record) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO payment_ids (payment_id, kind, player_uuid, amount, "
                + "applied, type, mail_id, applied_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, record.paymentId());
            ps.setString(2, record.kind().name());
            ps.setString(3, record.player() == null ? null : record.player().toString());
            ps.setLong(4, record.amount());
            ps.setLong(5, record.applied());
            ps.setString(6, record.type());
            ps.setLong(7, record.mailId());
            ps.setLong(8, record.appliedAt());
            ps.executeUpdate();
        }
    }

    /** ALREADY_APPLIED when the recorded id is this same give/take, else CONFLICT. */
    private static PaymentResult repeat(PaymentRecord recorded, PaymentKind kind, UUID uuid, long amount, String type) {
        boolean same = recorded.kind() == kind && uuid.equals(recorded.player()) && recorded.amount() == amount
                && recorded.type().equals(type);
        return same ? PaymentResult.ALREADY_APPLIED : PaymentResult.CONFLICT;
    }

    @Override
    public CompletableFuture<PaymentResult> addBalanceOnce(UUID uuid, String username, long amount, String type,
                                                           @Nullable String note, String paymentId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    PaymentRecord recorded = readPayment(conn, paymentId);
                    if (recorded != null) {
                        conn.commit();
                        return repeat(recorded, PaymentKind.GIVE, uuid, amount, type);
                    }
                    upsertWallet(conn, uuid, username);
                    long before = walletBalance(conn, uuid);
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE wallets SET username = ?, balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                        ps.setString(1, username);
                        ps.setLong(2, amount);
                        ps.setString(3, uuid.toString());
                        ps.executeUpdate();
                    }
                    long applied = walletBalance(conn, uuid) - before;
                    insertTransaction(conn, type, null, uuid, applied, note);
                    insertPayment(conn, new PaymentRecord(paymentId, PaymentKind.GIVE, uuid, amount, applied, type, -1L,
                            System.currentTimeMillis() / 1000L));
                    conn.commit();
                    return PaymentResult.APPLIED;
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to add balance for uuid=" + uuid + " (payment " + paymentId + ")", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<PaymentResult> takeBalanceOnce(UUID uuid, String username, long amount, String type,
                                                            @Nullable String note, String paymentId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    PaymentRecord recorded = readPayment(conn, paymentId);
                    if (recorded != null) {
                        conn.commit();
                        return repeat(recorded, PaymentKind.TAKE, uuid, amount, type);
                    }
                    upsertWallet(conn, uuid, username);
                    boolean taken;
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE wallets SET balance = balance - ? WHERE uuid = ? AND balance >= ?")) {
                        ps.setLong(1, amount);
                        ps.setString(2, uuid.toString());
                        ps.setLong(3, amount);
                        taken = ps.executeUpdate() > 0;
                    }
                    if (!taken) {
                        conn.commit(); // the wallet row only; the id stays free for a later retry
                        return PaymentResult.INSUFFICIENT_FUNDS;
                    }
                    insertTransaction(conn, type, uuid, null, amount, note);
                    insertPayment(conn, new PaymentRecord(paymentId, PaymentKind.TAKE, uuid, amount, amount, type, -1L,
                            System.currentTimeMillis() / 1000L));
                    conn.commit();
                    return PaymentResult.APPLIED;
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to take balance for uuid=" + uuid + " (payment " + paymentId + ")", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Optional<PaymentRecord>> findPayment(String paymentId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                return Optional.ofNullable(readPayment(conn, paymentId));
            } catch (SQLException e) {
                throw new RuntimeException("Failed to look up payment " + paymentId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<MailSendResult> sendMailOnce(net.ledok.economy_ld.mail.MailDraft draft, String paymentId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    PaymentRecord recorded = readPayment(conn, paymentId);
                    if (recorded != null) {
                        conn.commit();
                        if (recorded.kind() != PaymentKind.MAIL) {
                            throw new IllegalStateException("Payment id " + paymentId + " is already used for a "
                                    + recorded.kind());
                        }
                        return new MailSendResult(recorded.mailId(), true);
                    }
                    long id = MailSql.insert(conn, draft);
                    if (id > 0) {
                        UUID first = draft.toAll() || draft.recipients().isEmpty() ? null : draft.recipients().get(0);
                        insertPayment(conn, new PaymentRecord(paymentId, PaymentKind.MAIL, first, draft.coins(),
                                draft.coins(), draft.kind().name(), id, System.currentTimeMillis() / 1000L));
                    }
                    conn.commit();
                    return new MailSendResult(id, false);
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to send mail (payment " + paymentId + ")", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Boolean> addBalanceWithinCap(UUID uuid, String username, long delta) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    upsertWallet(conn, uuid, username);
                    boolean added;
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE wallets SET username = ?, balance = balance + ? WHERE uuid = ? AND balance <= ? - ?")) {
                        ps.setString(1, username);
                        ps.setLong(2, delta);
                        ps.setString(3, uuid.toString());
                        ps.setLong(4, MAX_BALANCE);
                        ps.setLong(5, delta);
                        added = ps.executeUpdate() > 0;
                    }
                    conn.commit();
                    return added;
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to add balance for uuid=" + uuid, e);
            }
        }, executor);
    }

    /** A wallet's balance on this connection; 0 when it has none. */
    private static long walletBalance(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT balance FROM wallets WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    @Override
    public CompletableFuture<Boolean> takeBalanceLogged(UUID uuid, String username, long amount, String type, String note) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    upsertWallet(conn, uuid, username);
                    boolean taken;
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE wallets SET balance = balance - ? WHERE uuid = ? AND balance >= ?")) {
                        ps.setLong(1, amount);
                        ps.setString(2, uuid.toString());
                        ps.setLong(3, amount);
                        taken = ps.executeUpdate() > 0;
                    }
                    if (taken) {
                        insertTransaction(conn, type, uuid, null, amount, note);
                    }
                    conn.commit();
                    return taken;
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to take balance for uuid=" + uuid, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<List<TopBalance>> getTopBalances(int limit) {
        return CompletableFuture.supplyAsync(() -> {
            int normalizedLimit = Math.max(1, Math.min(100, limit));
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement(
                         "SELECT username, balance FROM wallets ORDER BY balance DESC LIMIT ?")) {
                ps.setInt(1, normalizedLimit);
                try (ResultSet rs = ps.executeQuery()) {
                    List<TopBalance> top = new ArrayList<>();
                    while (rs.next()) {
                        top.add(new TopBalance(rs.getString("username"), rs.getLong("balance")));
                    }
                    return top;
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to load top balances", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<List<TransactionEntry>> getTransactionHistory(UUID uuid, int limit) {
        return CompletableFuture.supplyAsync(() -> {
            int normalizedLimit = Math.max(1, Math.min(100, limit));
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("""
                         SELECT t.type, t.amount, t.note, t.timestamp,
                                fw.username AS from_name, tw.username AS to_name
                         FROM transactions t
                         LEFT JOIN wallets fw ON fw.uuid = t.from_uuid
                         LEFT JOIN wallets tw ON tw.uuid = t.to_uuid
                         WHERE t.from_uuid = ? OR t.to_uuid = ?
                         ORDER BY t.id DESC LIMIT ?
                         """)) {
                ps.setString(1, uuid.toString());
                ps.setString(2, uuid.toString());
                ps.setInt(3, normalizedLimit);
                try (ResultSet rs = ps.executeQuery()) {
                    List<TransactionEntry> entries = new ArrayList<>();
                    while (rs.next()) {
                        entries.add(new TransactionEntry(
                                rs.getString("type"),
                                rs.getString("from_name"),
                                rs.getString("to_name"),
                                rs.getLong("amount"),
                                rs.getString("note"),
                                rs.getLong("timestamp")
                        ));
                    }
                    return entries;
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to load transaction history for uuid=" + uuid, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> logTransaction(String type, UUID fromUuid, UUID toUuid, long amount, String note) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection()) {
                insertTransaction(conn, type, fromUuid, toUuid, amount, note);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to log transaction " + type, e);
            }
        }, executor);
    }

    protected void insertTransaction(Connection conn, String type, UUID fromUuid, UUID toUuid, long amount, String note) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO transactions (type, from_uuid, to_uuid, amount, note, timestamp)
                VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            ps.setString(1, type);
            if (fromUuid == null) {
                ps.setNull(2, java.sql.Types.VARCHAR);
            } else {
                ps.setString(2, fromUuid.toString());
            }
            if (toUuid == null) {
                ps.setNull(3, java.sql.Types.VARCHAR);
            } else {
                ps.setString(3, toUuid.toString());
            }
            ps.setLong(4, amount);
            if (note == null) {
                ps.setNull(5, java.sql.Types.VARCHAR);
            } else {
                ps.setString(5, note);
            }
            ps.setLong(6, System.currentTimeMillis() / 1000L);
            ps.executeUpdate();
        }
    }

    @Override
    public CompletableFuture<Boolean> transfer(UUID fromUuid, String fromUsername, UUID toUuid, String toUsername, long amount) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    upsertWallet(conn, fromUuid, fromUsername);
                    upsertWallet(conn, toUuid, toUsername);

                    long fromBalance;
                    try (PreparedStatement ps = conn.prepareStatement("SELECT balance FROM wallets WHERE uuid = ?")) {
                        ps.setString(1, fromUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            fromBalance = rs.next() ? rs.getLong("balance") : 0L;
                        }
                    }
                    if (fromBalance < amount) {
                        conn.rollback();
                        return false;
                    }

                    try (PreparedStatement debit = conn.prepareStatement("UPDATE wallets SET balance = balance - ? WHERE uuid = ?");
                         PreparedStatement credit = conn.prepareStatement("UPDATE wallets SET balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                        debit.setLong(1, amount);
                        debit.setString(2, fromUuid.toString());
                        debit.executeUpdate();

                        credit.setLong(1, amount);
                        credit.setString(2, toUuid.toString());
                        credit.executeUpdate();
                    }
                    insertTransaction(conn, "PAY", fromUuid, toUuid, amount, null);
                    conn.commit();
                    return true;
                } catch (Exception e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (Exception e) {
                throw new RuntimeException("Failed to transfer funds", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> upsertShop(UUID shopId, UUID ownerUuid, boolean isAdmin, ResourceLocation dimension, BlockPos pos) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement(upsertShopSql())) {
                ps.setString(1, shopId.toString());
                if (ownerUuid == null) {
                    ps.setNull(2, java.sql.Types.VARCHAR);
                } else {
                    ps.setString(2, ownerUuid.toString());
                }
                ps.setBoolean(3, isAdmin);
                ps.setString(4, dimension.toString());
                ps.setInt(5, pos.getX());
                ps.setInt(6, pos.getY());
                ps.setInt(7, pos.getZ());
                ps.setLong(8, System.currentTimeMillis() / 1000L);
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException("Failed to upsert shop " + shopId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Optional<ShopRecord>> getShop(UUID shopId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("SELECT * FROM shops WHERE id = ?")) {
                ps.setString(1, shopId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }

                    String ownerRaw = rs.getString("owner_uuid");
                    UUID ownerUuid = ownerRaw == null ? null : UUID.fromString(ownerRaw);
                    boolean isAdmin = rs.getBoolean("is_admin");
                    ResourceLocation dimension = ResourceLocation.parse(rs.getString("world"));
                    BlockPos pos = new BlockPos(rs.getInt("x"), rs.getInt("y"), rs.getInt("z"));
                    long createdAt = rs.getLong("created_at");
                    return Optional.of(new ShopRecord(shopId, ownerUuid, isAdmin, dimension, pos, createdAt));
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to load shop " + shopId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<List<ShopListing>> deleteShop(UUID shopId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    List<ShopListing> listings = readListings(conn, shopId);
                    keepUnreadableStock(conn, shopId, null);
                    try (PreparedStatement ps = conn.prepareStatement("DELETE FROM shop_listings WHERE shop_id = ?")) {
                        ps.setString(1, shopId.toString());
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = conn.prepareStatement("DELETE FROM shops WHERE id = ?")) {
                        ps.setString(1, shopId.toString());
                        ps.executeUpdate();
                    }
                    conn.commit();
                    return listings;
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to delete shop " + shopId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> addListing(UUID shopId, ItemStack item, Long priceBuy, Long priceSell, int perOp, Long buyCap,
                                              Long dailyLimit) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("""
                         INSERT INTO shop_listings (id, shop_id, item_nbt, price_buy, price_sell, per_op, buy_cap, stock, daily_limit)
                         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                         """)) {
                // A listing must belong to a shop row: an orphan listing has no owner to pay its sales.
                if (!shopExists(conn, shopId)) {
                    throw new IllegalStateException("Shop " + shopId + " does not exist");
                }
                boolean adminShop = isAdminShop(conn, shopId);
                ps.setString(1, UUID.randomUUID().toString());
                ps.setString(2, shopId.toString());
                ps.setString(3, ItemStackSerializationUtil.toBase64(item));
                if (priceBuy == null) {
                    ps.setNull(4, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(4, priceBuy);
                }
                if (priceSell == null) {
                    ps.setNull(5, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(5, priceSell);
                }
                ps.setInt(6, Math.max(1, perOp));
                if (buyCap == null) {
                    ps.setNull(7, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(7, buyCap);
                }
                if (adminShop) {
                    ps.setNull(8, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(8, 0L);
                }
                if (dailyLimit == null) {
                    ps.setNull(9, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(9, dailyLimit);
                }
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException("Failed to add listing to shop " + shopId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<List<ShopListing>> getListings(UUID shopId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                return readListings(conn, shopId);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to load listings for shop " + shopId, e);
            }
        }, executor);
    }

    private static List<ShopListing> readListings(Connection conn, UUID shopId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM shop_listings WHERE shop_id = ?")) {
            ps.setString(1, shopId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                List<ShopListing> listings = new ArrayList<>();
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString("id"));
                    // An item that can't be read (its mod is gone, the row is corrupt) shows as an empty slot its owner can
                    // remove; it must not lock the whole shop.
                    ItemStack stack = readableItem(rs.getString("item_nbt"), id);
                    if (stack == null) {
                        stack = ItemStack.EMPTY;
                    }
                    Long priceBuy = rs.getObject("price_buy") == null ? null : rs.getLong("price_buy");
                    Long priceSell = rs.getObject("price_sell") == null ? null : rs.getLong("price_sell");
                    int perOp = rs.getInt("per_op");
                    Long buyCap = rs.getObject("buy_cap") == null ? null : rs.getLong("buy_cap");
                    Long stock = rs.getObject("stock") == null ? null : rs.getLong("stock");
                    Long dailyLimit = rs.getObject("daily_limit") == null ? null : rs.getLong("daily_limit");
                    listings.add(new ShopListing(id, shopId, stack, priceBuy, priceSell, perOp, buyCap, stock, dailyLimit));
                }
                return listings;
            }
        }
    }

    /** A listing's item; null when it can't be read (logged once). */
    private static @Nullable ItemStack readableItem(String itemNbt, UUID listingId) {
        return MailSql.decodeStored(itemNbt, net.ledok.economy_ld.util.ServerRegistryAccess.require(),
                "shop listing " + listingId);
    }

    /**
     * Before listings are deleted: the stock of those whose item can't be read goes to {@code expired_mail_items}, where
     * {@code /eco expired <player> restore} mails it back once the item's mod is there again. Nobody can be handed it now.
     */
    private static void keepUnreadableStock(Connection conn, UUID shopId, @Nullable UUID listingId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT sl.id, sl.item_nbt, sl.stock, s.owner_uuid "
                + "FROM shop_listings sl JOIN shops s ON s.id = sl.shop_id WHERE sl.shop_id = ? AND sl.stock > 0 "
                + "AND s.owner_uuid IS NOT NULL" + (listingId == null ? "" : " AND sl.id = ?"))) {
            ps.setString(1, shopId.toString());
            if (listingId != null) {
                ps.setString(2, listingId.toString());
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString("id"));
                    if (readableItem(rs.getString("item_nbt"), id) == null) {
                        MailSql.keepShopStock(conn, UUID.fromString(rs.getString("owner_uuid")), rs.getString("item_nbt"),
                                rs.getLong("stock"));
                    }
                }
            }
        }
    }

    @Override
    public CompletableFuture<Optional<ShopListing>> removeListingReturningStock(UUID shopId, UUID listingId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    Optional<ShopListing> listing = readListings(conn, shopId).stream()
                            .filter(l -> l.id().equals(listingId)).findFirst();
                    if (listing.isEmpty()) {
                        conn.rollback();
                        return Optional.<ShopListing>empty();
                    }
                    keepUnreadableStock(conn, shopId, listingId);
                    try (PreparedStatement ps = conn.prepareStatement("DELETE FROM shop_listings WHERE id = ? AND shop_id = ?")) {
                        ps.setString(1, listingId.toString());
                        ps.setString(2, shopId.toString());
                        if (ps.executeUpdate() != 1) {
                            conn.rollback();
                            return Optional.<ShopListing>empty();
                        }
                    }
                    conn.commit();
                    return listing;
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to remove listing " + listingId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Boolean> takeStock(UUID shopId, UUID listingId, long quantity) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement item = conn.prepareStatement("SELECT item_nbt FROM shop_listings WHERE id = ?");
                 PreparedStatement ps = conn.prepareStatement("""
                         UPDATE shop_listings SET stock = stock - ?
                         WHERE id = ? AND shop_id = ? AND stock IS NOT NULL AND stock >= ?
                         """)) {
                item.setString(1, listingId.toString());
                try (ResultSet rs = item.executeQuery()) {
                    if (!rs.next() || readableItem(rs.getString(1), listingId) == null) {
                        return false; // nothing could be handed out for it
                    }
                }
                ps.setLong(1, quantity);
                ps.setString(2, listingId.toString());
                ps.setString(3, shopId.toString());
                ps.setLong(4, quantity);
                return ps.executeUpdate() == 1;
            } catch (SQLException e) {
                throw new RuntimeException("Failed to take stock from listing " + listingId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> removeListing(UUID listingId) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("DELETE FROM shop_listings WHERE id = ?")) {
                ps.setString(1, listingId.toString());
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException("Failed to remove listing " + listingId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> updateListing(UUID listingId, Long priceBuy, Long priceSell, int perOp, Long buyCap,
                                                 Long dailyLimit) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("""
                         UPDATE shop_listings
                         SET price_buy = ?, price_sell = ?, per_op = ?, buy_cap = ?, daily_limit = ?
                         WHERE id = ?
                         """)) {
                if (priceBuy == null) {
                    ps.setNull(1, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(1, priceBuy);
                }
                if (priceSell == null) {
                    ps.setNull(2, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(2, priceSell);
                }
                ps.setInt(3, Math.max(1, perOp));
                if (buyCap == null) {
                    ps.setNull(4, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(4, buyCap);
                }
                if (dailyLimit == null) {
                    ps.setNull(5, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(5, dailyLimit);
                }
                ps.setString(6, listingId.toString());
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException("Failed to update listing " + listingId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Boolean> restockListing(UUID listingId, int quantity) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("""
                         UPDATE shop_listings
                         SET stock = COALESCE(stock, 0) + ?
                         WHERE id = ? AND shop_id IN (SELECT id FROM shops)
                         """)) {
                ps.setInt(1, Math.max(1, quantity));
                ps.setString(2, listingId.toString());
                return ps.executeUpdate() > 0;
            } catch (SQLException e) {
                throw new RuntimeException("Failed to restock listing " + listingId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Boolean> buyItem(UUID listingId, UUID buyerUuid, String buyerUsername, int ops, int expectedPerOp, long expectedPriceBuy) {
        return CompletableFuture.supplyAsync(() -> {
            int normalizedOps = Math.max(1, ops);
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    upsertWallet(conn, buyerUuid, buyerUsername);

                    long priceBuy;
                    int perOp;
                    Long stock;
                    boolean adminShop = false;
                    try (PreparedStatement q = conn.prepareStatement("""
                            SELECT sl.price_buy, sl.per_op, sl.stock, s.is_admin, sl.item_nbt
                            FROM shop_listings sl
                            JOIN shops s ON s.id = sl.shop_id
                            WHERE sl.id = ?
                            """)) {
                        q.setString(1, listingId.toString());
                        try (ResultSet rs = q.executeQuery()) {
                            if (!rs.next()) {
                                conn.rollback();
                                return false;
                            }
                            if (rs.getObject("price_buy") == null) {
                                conn.rollback();
                                return false;
                            }
                            priceBuy = rs.getLong("price_buy");
                            perOp = Math.max(1, rs.getInt("per_op"));
                            stock = rs.getObject("stock") == null ? null : rs.getLong("stock");
                            adminShop = rs.getBoolean("is_admin");
                            if (readableItem(rs.getString("item_nbt"), listingId) == null) {
                                conn.rollback(); // the buyer would pay for nothing
                                return false;
                            }
                        }
                    }
                    // Abort if the deal changed since the caller read it; what the buyer saw is checked by ShownTerms.
                    if (perOp != expectedPerOp || priceBuy != expectedPriceBuy) {
                        conn.rollback();
                        return false;
                    }

                    long items = (long) perOp * normalizedOps;
                    long total = priceBuy * normalizedOps;
                    long balance;
                    try (PreparedStatement q = conn.prepareStatement("SELECT balance FROM wallets WHERE uuid = ?")) {
                        q.setString(1, buyerUuid.toString());
                        try (ResultSet rs = q.executeQuery()) {
                            balance = rs.next() ? rs.getLong("balance") : 0L;
                        }
                    }
                    if (balance < total) {
                        conn.rollback();
                        return false;
                    }
                    // A player shop without a stock number (no current path writes one) has nothing to sell.
                    if (!adminShop && (stock == null || stock < items)) {
                        conn.rollback();
                        return false;
                    }

                    try (PreparedStatement debit = conn.prepareStatement("UPDATE wallets SET balance = balance - ? WHERE uuid = ?")) {
                        debit.setLong(1, total);
                        debit.setString(2, buyerUuid.toString());
                        debit.executeUpdate();
                    }
                    UUID ownerUuid = findShopOwnerUuidForListing(conn, listingId);
                    if (ownerUuid != null) {
                        ensureWalletExists(conn, ownerUuid);
                        try (PreparedStatement creditOwner = conn.prepareStatement("UPDATE wallets SET balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                            creditOwner.setLong(1, total);
                            creditOwner.setString(2, ownerUuid.toString());
                            creditOwner.executeUpdate();
                        }
                    }
                    if (!adminShop && stock != null) {
                        try (PreparedStatement dec = conn.prepareStatement("UPDATE shop_listings SET stock = stock - ? WHERE id = ?")) {
                            dec.setLong(1, items);
                            dec.setString(2, listingId.toString());
                            dec.executeUpdate();
                        }
                    }
                    insertTransaction(conn, "SHOP_BUY", buyerUuid, ownerUuid, total, items + " items");
                    if (!adminShop) {
                        insertShopSale(conn, listingId, true, buyerUuid, items, total);
                    }

                    conn.commit();
                    return true;
                } catch (Exception e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (Exception e) {
                throw new RuntimeException("Failed to buy from listing " + listingId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Boolean> sellItem(UUID listingId, UUID sellerUuid, String sellerUsername, int ops, int expectedPerOp,
                                               long expectedPriceSell, String day, long adminDailyCoinCap) {
        return CompletableFuture.supplyAsync(() -> {
            int normalizedOps = Math.max(1, ops);
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    upsertWallet(conn, sellerUuid, sellerUsername);

                    long priceSell;
                    int perOp;
                    Long stock;
                    Long buyCap;
                    Long dailyLimit;
                    try (PreparedStatement q = conn.prepareStatement("SELECT price_sell, per_op, stock, buy_cap, daily_limit FROM shop_listings WHERE id = ?")) {
                        q.setString(1, listingId.toString());
                        try (ResultSet rs = q.executeQuery()) {
                            if (!rs.next()) {
                                conn.rollback();
                                return false;
                            }
                            if (rs.getObject("price_sell") == null) {
                                conn.rollback();
                                return false;
                            }
                            priceSell = rs.getLong("price_sell");
                            perOp = Math.max(1, rs.getInt("per_op"));
                            stock = rs.getObject("stock") == null ? null : rs.getLong("stock");
                            buyCap = rs.getObject("buy_cap") == null ? null : rs.getLong("buy_cap");
                            dailyLimit = rs.getObject("daily_limit") == null ? null : rs.getLong("daily_limit");
                        }
                    }
                    // Abort if the owner edited the deal between the seller's sync and this sale
                    if (perOp != expectedPerOp || priceSell != expectedPriceSell) {
                        conn.rollback();
                        return false;
                    }

                    long items = (long) perOp * normalizedOps;
                    long total = priceSell * normalizedOps;
                    boolean adminShop = isAdminShopForListing(conn, listingId);
                    if (adminShop) {
                        // An admin shop buys only up to each player's daily limit; without one it buys nothing.
                        if (dailyLimit == null || dailyLimit <= 0) {
                            conn.rollback();
                            return false;
                        }
                    } else if (stock != null && buyCap != null && stock + items > buyCap) {
                        conn.rollback();
                        return false;
                    }
                    if (dailyLimit != null && dailyLimit > 0
                            && soldToday(conn, sellerUuid, listingId, day) + items > dailyLimit) {
                        conn.rollback();
                        return false;
                    }
                    if (adminShop && adminDailyCoinCap > 0
                            && adminCoinsToday(conn, sellerUuid, day) + total > adminDailyCoinCap) {
                        conn.rollback();
                        return false;
                    }

                    // A listing whose shop row is gone, or a player shop without an owner, has nobody to pay
                    // the seller: refuse rather than credit money that is debited from no one.
                    if (!shopExistsForListing(conn, listingId)) {
                        conn.rollback();
                        return false;
                    }
                    UUID ownerUuid = findShopOwnerUuidForListing(conn, listingId);
                    if (!adminShop && ownerUuid == null) {
                        conn.rollback();
                        return false;
                    }
                    if (!adminShop) {
                        ensureWalletExists(conn, ownerUuid);
                        long ownerBalance;
                        try (PreparedStatement q = conn.prepareStatement("SELECT balance FROM wallets WHERE uuid = ?")) {
                            q.setString(1, ownerUuid.toString());
                            try (ResultSet rs = q.executeQuery()) {
                                ownerBalance = rs.next() ? rs.getLong("balance") : 0L;
                            }
                        }
                        if (ownerBalance < total) {
                            conn.rollback();
                            return false;
                        }
                        try (PreparedStatement debitOwner = conn.prepareStatement("UPDATE wallets SET balance = balance - ? WHERE uuid = ?")) {
                            debitOwner.setLong(1, total);
                            debitOwner.setString(2, ownerUuid.toString());
                            debitOwner.executeUpdate();
                        }
                    }
                    try (PreparedStatement credit = conn.prepareStatement("UPDATE wallets SET balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                        credit.setLong(1, total);
                        credit.setString(2, sellerUuid.toString());
                        credit.executeUpdate();
                    }
                    recordDailySale(conn, sellerUuid, listingId, day, adminShop, items, total);
                    if (!adminShop && stock != null) {
                        try (PreparedStatement inc = conn.prepareStatement("UPDATE shop_listings SET stock = stock + ? WHERE id = ?")) {
                            inc.setLong(1, items);
                            inc.setString(2, listingId.toString());
                            inc.executeUpdate();
                        }
                    }
                    insertTransaction(conn, "SHOP_SELL", ownerUuid, sellerUuid, total, items + " items");
                    if (!adminShop) {
                        insertShopSale(conn, listingId, false, sellerUuid, items, total);
                    }

                    conn.commit();
                    return true;
                } catch (Exception e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (Exception e) {
                throw new RuntimeException("Failed to sell to listing " + listingId, e);
            }
        }, executor);
    }

    @Override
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
        return CompletableFuture.supplyAsync(() -> {
            int normalizedQuantity = Math.max(1, quantity);
            long normalizedStartPrice = Math.max(1L, startPrice);
            int normalizedListingLimit = Math.max(1, maxListings);
            int normalizedFeePercent = Math.max(0, Math.min(100, listingFeePercent));
            // On the higher of start and buyout (audit L11); AuctionNetworking shows the player the same number.
            long feeBase = buyoutPrice != null && buyoutPrice > normalizedStartPrice ? buyoutPrice : normalizedStartPrice;
            long listingFee = (Math.min(feeBase, Long.MAX_VALUE / 100L) * normalizedFeePercent) / 100L;

            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    upsertWallet(conn, sellerUuid, sellerName);

                    int activeCount = 0;
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT COUNT(*) AS cnt FROM auctions WHERE seller_uuid = ? AND status = 'ACTIVE'")) {
                        ps.setString(1, sellerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                activeCount = rs.getInt("cnt");
                            }
                        }
                    }
                    if (activeCount >= normalizedListingLimit) {
                        conn.rollback();
                        return false;
                    }

                    long balance = 0L;
                    try (PreparedStatement ps = conn.prepareStatement("SELECT balance FROM wallets WHERE uuid = ?")) {
                        ps.setString(1, sellerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                balance = rs.getLong("balance");
                            }
                        }
                    }
                    if (balance < listingFee) {
                        conn.rollback();
                        return false;
                    }
                    if (listingFee > 0) {
                        try (PreparedStatement debit = conn.prepareStatement("UPDATE wallets SET balance = balance - ? WHERE uuid = ?")) {
                            debit.setLong(1, listingFee);
                            debit.setString(2, sellerUuid.toString());
                            debit.executeUpdate();
                        }
                        insertTransaction(conn, "AUCTION_FEE", sellerUuid, null, listingFee, null);
                    }

                    try (PreparedStatement insert = conn.prepareStatement("""
                            INSERT INTO auctions (id, seller_uuid, item_nbt, quantity, start_price, buyout_price, current_bid, bidder_uuid, expires_at, status)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)) {
                        insert.setString(1, UUID.randomUUID().toString());
                        insert.setString(2, sellerUuid.toString());
                        insert.setString(3, ItemStackSerializationUtil.toBase64(item, registryAccess));
                        insert.setInt(4, normalizedQuantity);
                        insert.setLong(5, normalizedStartPrice);
                        if (buyoutPrice == null) {
                            insert.setNull(6, java.sql.Types.BIGINT);
                        } else {
                            insert.setLong(6, Math.max(1L, buyoutPrice));
                        }
                        insert.setLong(7, normalizedStartPrice);
                        insert.setNull(8, java.sql.Types.VARCHAR);
                        insert.setLong(9, expiresAt);
                        insert.setString(10, "ACTIVE");
                        insert.executeUpdate();
                    }

                    conn.commit();
                    return true;
                } catch (Exception e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (Exception e) {
                throw new RuntimeException("Failed to place auction", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<AuctionBidResult> placeBid(
            UUID auctionId, UUID bidderUuid, String bidderName, long bidAmount,
            long antiSnipeWindowSeconds, long antiSnipeExtensionSeconds, boolean settleAtBuyout) {
        return CompletableFuture.supplyAsync(() -> {
            long normalizedBid = Math.max(1L, bidAmount);
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    upsertWallet(conn, bidderUuid, bidderName);

                    UUID sellerUuid;
                    long currentBid;
                    String previousBidderRaw;
                    String status;
                    long expiresAt;
                    Long buyoutPrice;
                    try (PreparedStatement ps = conn.prepareStatement("""
                            SELECT seller_uuid, current_bid, bidder_uuid, status, expires_at, buyout_price
                            FROM auctions WHERE id = ?
                            """)) {
                        ps.setString(1, auctionId.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                conn.rollback();
                                return AuctionBidResult.rejected();
                            }
                            sellerUuid = UUID.fromString(rs.getString("seller_uuid"));
                            currentBid = rs.getLong("current_bid");
                            previousBidderRaw = rs.getString("bidder_uuid");
                            status = rs.getString("status");
                            expiresAt = rs.getLong("expires_at");
                            buyoutPrice = rs.getObject("buyout_price") == null ? null : rs.getLong("buyout_price");
                        }
                    }
                    if (!"ACTIVE".equalsIgnoreCase(status) || expiresAt <= (System.currentTimeMillis() / 1000L)) {
                        conn.rollback();
                        return AuctionBidResult.rejected();
                    }
                    if (bidderUuid.equals(sellerUuid)) {
                        conn.rollback();
                        return AuctionBidResult.rejected();
                    }
                    boolean hasBidder = previousBidderRaw != null && !previousBidderRaw.isBlank();
                    // Audit L11: a bid at or above a still-available buy-now price would hide BUY NOW and still
                    // wait for the timer; it is settled as a buyout at the buyout price instead.
                    if (settleAtBuyout && buyoutPrice != null && normalizedBid >= buyoutPrice
                            && (!hasBidder || currentBid < buyoutPrice)) {
                        conn.rollback();
                        return new AuctionBidResult(
                                AuctionBidResult.Outcome.REACHES_BUYOUT,
                                hasBidder ? UUID.fromString(previousBidderRaw) : null, 0L, buyoutPrice);
                    }
                    if (normalizedBid <= currentBid) {
                        conn.rollback();
                        return AuctionBidResult.rejected();
                    }

                    long bidderBalance = 0L;
                    try (PreparedStatement ps = conn.prepareStatement("SELECT balance FROM wallets WHERE uuid = ?")) {
                        ps.setString(1, bidderUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                bidderBalance = rs.getLong("balance");
                            }
                        }
                    }
                    if (hasBidder && bidderUuid.toString().equals(previousBidderRaw)) {
                        bidderBalance += currentBid; // their held bid is refunded below, in this transaction
                    }
                    if (bidderBalance < normalizedBid) {
                        conn.rollback();
                        return AuctionBidResult.rejected();
                    }

                    try (PreparedStatement debit = conn.prepareStatement("UPDATE wallets SET balance = balance - ? WHERE uuid = ?")) {
                        debit.setLong(1, normalizedBid);
                        debit.setString(2, bidderUuid.toString());
                        debit.executeUpdate();
                    }

                    UUID previousBidder = null;
                    if (hasBidder) {
                        previousBidder = UUID.fromString(previousBidderRaw);
                        ensureWalletExists(conn, previousBidder);
                        try (PreparedStatement refund = conn.prepareStatement("UPDATE wallets SET balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                            refund.setLong(1, currentBid);
                            refund.setString(2, previousBidder.toString());
                            refund.executeUpdate();
                        }
                    }

                    try (PreparedStatement update = conn.prepareStatement(
                            "UPDATE auctions SET current_bid = ?, bidder_uuid = ? WHERE id = ?")) {
                        update.setLong(1, normalizedBid);
                        update.setString(2, bidderUuid.toString());
                        update.setString(3, auctionId.toString());
                        update.executeUpdate();
                    }

                    // Anti-snipe: a bid landing in the last moments extends the auction so
                    // others get a chance to answer.
                    long now = System.currentTimeMillis() / 1000L;
                    if (antiSnipeWindowSeconds > 0 && expiresAt - now < antiSnipeWindowSeconds) {
                        try (PreparedStatement extend = conn.prepareStatement("UPDATE auctions SET expires_at = ? WHERE id = ?")) {
                            extend.setLong(1, now + Math.max(antiSnipeWindowSeconds, antiSnipeExtensionSeconds));
                            extend.setString(2, auctionId.toString());
                            extend.executeUpdate();
                        }
                    }

                    conn.commit();
                    return new AuctionBidResult(
                            AuctionBidResult.Outcome.PLACED,
                            previousBidder, previousBidder == null ? 0L : currentBid, 0L);
                } catch (Exception e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (Exception e) {
                throw new RuntimeException("Failed to place bid", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<AuctionBuyoutResult> buyout(
            UUID auctionId, UUID buyerUuid, String buyerName, int serverTaxPercent) {
        return CompletableFuture.supplyAsync(() -> {
            int normalizedTax = Math.max(0, Math.min(100, serverTaxPercent));
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    upsertWallet(conn, buyerUuid, buyerName);

                    UUID sellerUuid;
                    String itemNbt;
                    int quantity;
                    Long buyoutPrice;
                    String status;
                    long currentBid;
                    String previousBidderRaw;
                    long expiresAt;
                    try (PreparedStatement ps = conn.prepareStatement("""
                            SELECT seller_uuid, item_nbt, quantity, buyout_price, status, current_bid, bidder_uuid, expires_at
                            FROM auctions WHERE id = ?
                            """)) {
                        ps.setString(1, auctionId.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                conn.rollback();
                                return AuctionBuyoutResult.of(AuctionBuyoutResult.Outcome.REJECTED);
                            }
                            sellerUuid = UUID.fromString(rs.getString("seller_uuid"));
                            itemNbt = rs.getString("item_nbt");
                            quantity = Math.max(1, rs.getInt("quantity"));
                            buyoutPrice = rs.getObject("buyout_price") == null ? null : rs.getLong("buyout_price");
                            status = rs.getString("status");
                            currentBid = rs.getLong("current_bid");
                            previousBidderRaw = rs.getString("bidder_uuid");
                            expiresAt = rs.getLong("expires_at");
                        }
                    }
                    // The client hides BUY NOW on your own auction; the database refuses it too.
                    if (buyerUuid.equals(sellerUuid)) {
                        conn.rollback();
                        return AuctionBuyoutResult.of(AuctionBuyoutResult.Outcome.OWN_AUCTION);
                    }
                    // An expired auction belongs to its high bidder until settlement runs, and a bid that
                    // has reached the buyout price can't be undercut by buying out for less.
                    if (buyoutPrice == null || !"ACTIVE".equalsIgnoreCase(status)
                            || expiresAt <= System.currentTimeMillis() / 1000L
                            || (previousBidderRaw != null && !previousBidderRaw.isBlank() && currentBid >= buyoutPrice)) {
                        conn.rollback();
                        return AuctionBuyoutResult.of(AuctionBuyoutResult.Outcome.REJECTED);
                    }

                    long buyerBalance = 0L;
                    try (PreparedStatement ps = conn.prepareStatement("SELECT balance FROM wallets WHERE uuid = ?")) {
                        ps.setString(1, buyerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                buyerBalance = rs.getLong("balance");
                            }
                        }
                    }
                    if (buyerUuid.toString().equals(previousBidderRaw)) {
                        buyerBalance += currentBid; // their held bid is refunded below, in this transaction
                    }
                    if (buyerBalance < buyoutPrice) {
                        conn.rollback();
                        return AuctionBuyoutResult.of(AuctionBuyoutResult.Outcome.REJECTED);
                    }

                    try (PreparedStatement debit = conn.prepareStatement("UPDATE wallets SET balance = balance - ? WHERE uuid = ?")) {
                        debit.setLong(1, buyoutPrice);
                        debit.setString(2, buyerUuid.toString());
                        debit.executeUpdate();
                    }

                    // Return the escrowed bid to the current highest bidder — their money
                    // was taken when they bid and the buyout supersedes them.
                    UUID previousBidder = null;
                    if (previousBidderRaw != null && !previousBidderRaw.isBlank()) {
                        previousBidder = UUID.fromString(previousBidderRaw);
                        ensureWalletExists(conn, previousBidder);
                        try (PreparedStatement refund = conn.prepareStatement("UPDATE wallets SET balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                            refund.setLong(1, currentBid);
                            refund.setString(2, previousBidder.toString());
                            refund.executeUpdate();
                        }
                    }

                    long tax = (buyoutPrice * normalizedTax) / 100L;
                    long sellerPayout = Math.max(0L, buyoutPrice - tax);
                    ensureWalletExists(conn, sellerUuid);
                    if (sellerPayout > 0) {
                        try (PreparedStatement credit = conn.prepareStatement("UPDATE wallets SET balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                            credit.setLong(1, sellerPayout);
                            credit.setString(2, sellerUuid.toString());
                            credit.executeUpdate();
                        }
                    }

                    try (PreparedStatement update = conn.prepareStatement("""
                            UPDATE auctions
                            SET current_bid = ?, bidder_uuid = ?, status = ?
                            WHERE id = ?
                            """)) {
                        update.setLong(1, buyoutPrice);
                        update.setString(2, buyerUuid.toString());
                        update.setString(3, "SOLD");
                        update.setString(4, auctionId.toString());
                        update.executeUpdate();
                    }

                    MailSql.insertSystem(conn, buyerUuid, "AUCTION_BUYOUT_ITEM", itemNbt, quantity, 0L);
                    insertTransaction(conn, "AUCTION_BUYOUT", buyerUuid, sellerUuid, buyoutPrice, "tax " + tax);

                    conn.commit();
                    return new AuctionBuyoutResult(AuctionBuyoutResult.Outcome.BOUGHT, sellerUuid, buyoutPrice, sellerPayout,
                            previousBidder, previousBidder == null ? 0L : currentBid);
                } catch (Exception e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (Exception e) {
                throw new RuntimeException("Failed to buyout auction", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Boolean> cancelAuction(UUID auctionId, UUID requesterUuid) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    String sellerUuidRaw;
                    String bidderUuidRaw;
                    String itemNbt;
                    int quantity;
                    String status;
                    try (PreparedStatement ps = conn.prepareStatement("""
                            SELECT seller_uuid, bidder_uuid, item_nbt, quantity, status
                            FROM auctions WHERE id = ?
                            """)) {
                        ps.setString(1, auctionId.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                conn.rollback();
                                return false;
                            }
                            sellerUuidRaw = rs.getString("seller_uuid");
                            bidderUuidRaw = rs.getString("bidder_uuid");
                            itemNbt = rs.getString("item_nbt");
                            quantity = Math.max(1, rs.getInt("quantity"));
                            status = rs.getString("status");
                        }
                    }
                    if (!"ACTIVE".equalsIgnoreCase(status)) {
                        conn.rollback();
                        return false;
                    }
                    if (sellerUuidRaw == null) {
                        conn.rollback();
                        return false;
                    }
                    if (bidderUuidRaw != null && !bidderUuidRaw.isBlank()) {
                        conn.rollback();
                        return false;
                    }

                    MailSql.insertSystem(conn, UUID.fromString(sellerUuidRaw), "AUCTION_CANCELLED_RETURN", itemNbt, quantity, 0L);

                    try (PreparedStatement update = conn.prepareStatement("UPDATE auctions SET status = ? WHERE id = ?")) {
                        update.setString(1, "CANCELLED");
                        update.setString(2, auctionId.toString());
                        update.executeUpdate();
                    }

                    conn.commit();
                    return true;
                } catch (Exception e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (Exception e) {
                throw new RuntimeException("Failed to cancel auction", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<List<AuctionRecord>> getActiveAuctions(RegistryAccess registryAccess) {
        return loadAuctionsByWhere("a.status = 'ACTIVE'", null, registryAccess);
    }

    @Override
    public CompletableFuture<List<AuctionRecord>> getPlayerAuctions(UUID sellerUuid, RegistryAccess registryAccess) {
        return loadAuctionsByWhere("a.status = 'ACTIVE' AND a.seller_uuid = ?", sellerUuid, registryAccess);
    }

    @Override
    public CompletableFuture<List<AuctionRecord>> getPlayerBids(UUID bidderUuid, RegistryAccess registryAccess) {
        return loadAuctionsByWhere("a.status = 'ACTIVE' AND a.bidder_uuid = ?", bidderUuid, registryAccess);
    }

    @Override
    public CompletableFuture<List<UUID>> processExpiredAuctions(int serverTaxPercent, RegistryAccess registryAccess) {
        return CompletableFuture.supplyAsync(() -> {
            int normalizedTax = Math.max(0, Math.min(100, serverTaxPercent));
            long now = System.currentTimeMillis() / 1000L;
            Set<UUID> allAffected = new LinkedHashSet<>();
            // Pages by id, so rows left in place (below) are passed over instead of being fetched again forever.
            String after = "";
            int fetched;
            do {
                List<ExpiredAuctionRow> rows = new ArrayList<>();
                try (Connection conn = connection()) {
                    conn.setAutoCommit(false);
                    try {
                        try (PreparedStatement ps = conn.prepareStatement("""
                                SELECT id, seller_uuid, item_nbt, quantity, current_bid, bidder_uuid
                                FROM auctions
                                WHERE status = 'ACTIVE' AND expires_at <= ? AND id > ?
                                ORDER BY id
                                LIMIT 50
                                """)) {
                            ps.setLong(1, now);
                            ps.setString(2, after);
                            try (ResultSet rs = ps.executeQuery()) {
                                while (rs.next()) {
                                    rows.add(new ExpiredAuctionRow(rs.getString("id"), rs.getString("seller_uuid"),
                                            rs.getString("item_nbt"), Math.max(1, rs.getInt("quantity")),
                                            rs.getLong("current_bid"), rs.getString("bidder_uuid")));
                                }
                            }
                        }
                        for (ExpiredAuctionRow row : rows) {
                            // One row that can't be settled (its item can't be read, a corrupt value) is left as it
                            // is and logged; the rest of the batch still settles (audit L5).
                            java.sql.Savepoint savepoint = conn.setSavepoint();
                            try {
                                List<UUID> affected = settleExpiredAuction(conn, row, normalizedTax, registryAccess);
                                conn.releaseSavepoint(savepoint);
                                allAffected.addAll(affected);
                            } catch (RuntimeException | SQLException e) {
                                conn.rollback(savepoint);
                                if (!(e instanceof MailSql.UnreadableItemException)) {
                                    MailSql.warnOnce("auction " + row.id(), "Economy_LD: expired auction " + row.id()
                                            + " can't be settled", e);
                                }
                            }
                        }
                        conn.commit();
                    } catch (Exception e) {
                        conn.rollback();
                        throw e;
                    } finally {
                        conn.setAutoCommit(true);
                    }
                } catch (Exception e) {
                    throw new RuntimeException("Failed to process expired auctions", e);
                }
                fetched = rows.size();
                if (fetched > 0) {
                    after = rows.get(fetched - 1).id();
                }
            } while (fetched == 50);
            return new ArrayList<>(allAffected);
        }, executor);
    }

    /** One expired auction as stored. */
    private record ExpiredAuctionRow(String id, String sellerUuid, String itemNbt, int quantity, long currentBid,
                                     String bidderUuid) {
    }

    /**
     * Settles one expired auction in the caller's transaction: the item back to the seller (no bid), or the item to
     * the winner and the payout to the seller. Throws {@link MailSql.UnreadableItemException} — nothing written —
     * when the item can't be read: then neither the item nor the coins move.
     */
    private List<UUID> settleExpiredAuction(Connection conn, ExpiredAuctionRow row, int taxPercent,
                                            RegistryAccess registryAccess) throws SQLException {
        UUID auctionId = UUID.fromString(row.id());
        UUID sellerUuid = UUID.fromString(row.sellerUuid());
        UUID bidderUuid = row.bidderUuid() == null || row.bidderUuid().isBlank() ? null : UUID.fromString(row.bidderUuid());
        ItemStack stack = MailSql.decodeStored(row.itemNbt(),
                registryAccess != null ? registryAccess : net.ledok.economy_ld.util.ServerRegistryAccess.require(),
                "auction " + row.id());
        if (stack == null) {
            throw new MailSql.UnreadableItemException("Auction " + row.id() + " holds an item that can't be read");
        }
        if (bidderUuid == null) {
            MailSql.insertSystemDecoded(conn, sellerUuid, "AUCTION_EXPIRED_RETURN", stack, row.quantity(), 0L);
            setAuctionStatus(conn, auctionId, "EXPIRED");
            return List.of(sellerUuid);
        }
        long currentBid = row.currentBid();
        long tax = (currentBid * taxPercent) / 100L;
        long payout = Math.max(0L, currentBid - tax);
        if (payout > 0) {
            MailSql.insertSystemDecoded(conn, sellerUuid, "AUCTION_SOLD_PAYOUT", null, 0, payout);
            insertTransaction(conn, "AUCTION_SOLD", bidderUuid, sellerUuid, currentBid, "tax " + tax);
        }
        MailSql.insertSystemDecoded(conn, bidderUuid, "AUCTION_WON_ITEM", stack, row.quantity(), 0L);
        setAuctionStatus(conn, auctionId, "SOLD");
        return List.of(sellerUuid, bidderUuid);
    }

    private static void setAuctionStatus(Connection conn, UUID auctionId, String status) throws SQLException {
        try (PreparedStatement update = conn.prepareStatement("UPDATE auctions SET status = ? WHERE id = ?")) {
            update.setString(1, status);
            update.setString(2, auctionId.toString());
            update.executeUpdate();
        }
    }

    // ---------------------------------------------------------------- mail (queries in MailSql)

    @Override
    public CompletableFuture<Long> sendMail(net.ledok.economy_ld.mail.MailDraft draft) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    long id = MailSql.insert(conn, draft);
                    conn.commit();
                    return id;
                } catch (SQLException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to send mail", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<List<net.ledok.economy_ld.mail.Mail>> listMail(UUID player) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                return MailSql.list(conn, player);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to list mail for " + player, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Integer> countUnreadMail(UUID player) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                return MailSql.countUnread(conn, player);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to count mail for " + player, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> markMailRead(UUID player, long mailId) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection()) {
                MailSql.markRead(conn, player, mailId);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to mark mail " + mailId + " read", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Optional<net.ledok.economy_ld.mail.Mail>> claimMail(UUID player, long mailId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    Optional<net.ledok.economy_ld.mail.Mail> mail = MailSql.claim(conn, player, mailId,
                            (c, uuid, coins, id) -> {
                                ensureWalletExists(c, uuid);
                                try (PreparedStatement credit = c.prepareStatement(
                                        "UPDATE wallets SET balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                                    credit.setLong(1, coins);
                                    credit.setString(2, uuid.toString());
                                    credit.executeUpdate();
                                }
                                insertTransaction(c, "MAIL_CLAIM", null, uuid, coins, "mail:" + id);
                            });
                    conn.commit();
                    return mail;
                } catch (SQLException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to claim mail " + mailId + " for " + player, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Boolean> deleteMail(UUID player, long mailId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                return MailSql.delete(conn, player, mailId);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to delete mail " + mailId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Integer> deleteReadMail(UUID player) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                return MailSql.deleteRead(conn, player);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to delete read mail for " + player, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Boolean> recallMail(long mailId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    boolean recalled = MailSql.recall(conn, mailId);
                    conn.commit();
                    return recalled;
                } catch (SQLException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to recall mail " + mailId, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<List<net.ledok.economy_ld.mail.SentMail>> listSentMail(UUID sender, int limit) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                return MailSql.sent(conn, sender, limit);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to list sent mail", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> cleanExpiredMail() {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    // Unclaimed coins go to the recipients' wallets (logged) before their mail is deleted (audit M1).
                    for (MailSql.ExpiredCoins expired : MailSql.unclaimedExpiredCoins(conn)) {
                        UUID player = UUID.fromString(expired.playerUuid());
                        ensureWalletExists(conn, player);
                        try (PreparedStatement credit = conn.prepareStatement(
                                "UPDATE wallets SET balance = MIN(balance + ?, 1000000000000000) WHERE uuid = ?")) {
                            credit.setLong(1, expired.coins());
                            credit.setString(2, player.toString());
                            credit.executeUpdate();
                        }
                        insertTransaction(conn, "MAIL_EXPIRED", null, player, expired.coins(), "mail:" + expired.mailId());
                    }
                    // Unclaimed items are deleted too, but a copy is kept so staff can mail them back (audit M1).
                    MailSql.keepExpiredItems(conn);
                    MailSql.cleanExpired(conn);
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to clean expired mail", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<List<MailSql.ExpiredItem>> listExpiredMailItems(UUID player, boolean includeRestored, int limit) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                return MailSql.listExpiredItems(conn, player, includeRestored, limit);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to list expired mail items", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Integer> restoreExpiredMailItems(UUID player) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                conn.setAutoCommit(false);
                try {
                    int sent = MailSql.restoreExpiredItems(conn, player);
                    conn.commit();
                    return sent;
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to restore expired mail items", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Integer> getEffectiveListingLimit(UUID playerUuid, int defaultLimit) {
        return CompletableFuture.supplyAsync(() -> {
            int bonus = 0;
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("SELECT bonus FROM player_auction_limits WHERE uuid = ?")) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        bonus = rs.getInt("bonus");
                    }
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to read auction listing limit bonus", e);
            }
            return Math.max(1, defaultLimit + bonus);
        }, executor);
    }

    @Override
    public CompletableFuture<Integer> getAuctionBonusLimit(UUID playerUuid) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("SELECT bonus FROM player_auction_limits WHERE uuid = ?")) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return Math.max(0, rs.getInt("bonus"));
                    }
                }
                return 0;
            } catch (SQLException e) {
                throw new RuntimeException("Failed to read auction bonus limit", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Void> setAuctionBonusLimit(UUID playerUuid, int bonus) {
        return CompletableFuture.runAsync(() -> {
            try (Connection conn = connection()) {
                int normalizedBonus = Math.max(0, bonus);
                boolean exists;
                try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM player_auction_limits WHERE uuid = ?")) {
                    ps.setString(1, playerUuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        exists = rs.next();
                    }
                }
                if (exists) {
                    try (PreparedStatement update = conn.prepareStatement(
                            "UPDATE player_auction_limits SET bonus = ? WHERE uuid = ?")) {
                        update.setInt(1, normalizedBonus);
                        update.setString(2, playerUuid.toString());
                        update.executeUpdate();
                    }
                } else {
                    try (PreparedStatement insert = conn.prepareStatement(
                            "INSERT INTO player_auction_limits (uuid, bonus) VALUES (?, ?)")) {
                        insert.setString(1, playerUuid.toString());
                        insert.setInt(2, normalizedBonus);
                        insert.executeUpdate();
                    }
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to set auction bonus limit", e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Integer> adjustAuctionBonusLimit(UUID playerUuid, int delta) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                int current = 0;
                try (PreparedStatement ps = conn.prepareStatement("SELECT bonus FROM player_auction_limits WHERE uuid = ?")) {
                    ps.setString(1, playerUuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            current = rs.getInt("bonus");
                        }
                    }
                }
                int updated = Math.max(0, current + delta);
                boolean exists = current != 0;
                if (!exists) {
                    try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM player_auction_limits WHERE uuid = ?")) {
                        ps.setString(1, playerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            exists = rs.next();
                        }
                    }
                }
                if (exists) {
                    try (PreparedStatement update = conn.prepareStatement(
                            "UPDATE player_auction_limits SET bonus = ? WHERE uuid = ?")) {
                        update.setInt(1, updated);
                        update.setString(2, playerUuid.toString());
                        update.executeUpdate();
                    }
                } else {
                    try (PreparedStatement insert = conn.prepareStatement(
                            "INSERT INTO player_auction_limits (uuid, bonus) VALUES (?, ?)")) {
                        insert.setString(1, playerUuid.toString());
                        insert.setInt(2, updated);
                        insert.executeUpdate();
                    }
                }
                return updated;
            } catch (SQLException e) {
                throw new RuntimeException("Failed to adjust auction bonus limit", e);
            }
        }, executor);
    }

    private CompletableFuture<List<AuctionRecord>> loadAuctionsByWhere(String whereClause, UUID whereUuid, RegistryAccess registryAccess) {
        return CompletableFuture.supplyAsync(() -> {
            String sql = """
                    SELECT a.id, a.seller_uuid, COALESCE(sw.username, a.seller_uuid) AS seller_name,
                           a.item_nbt, a.quantity, a.start_price, a.buyout_price, a.current_bid,
                           a.bidder_uuid, bw.username AS bidder_name, a.expires_at, a.status
                    FROM auctions a
                    LEFT JOIN wallets sw ON sw.uuid = a.seller_uuid
                    LEFT JOIN wallets bw ON bw.uuid = a.bidder_uuid
                    WHERE """ + " " + whereClause + " ORDER BY a.expires_at ASC";
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                if (whereUuid != null) {
                    ps.setString(1, whereUuid.toString());
                }
                try (ResultSet rs = ps.executeQuery()) {
                    List<AuctionRecord> auctions = new ArrayList<>();
                    while (rs.next()) {
                        // One row that can't be read is left out (logged once) instead of failing the whole list
                        // (audit L5); its item may come back if its mod does.
                        String rowId = rs.getString("id");
                        try {
                            ItemStack stack = MailSql.decodeStored(rs.getString("item_nbt"), registryAccess,
                                    "auction " + rowId);
                            if (stack != null) {
                                auctions.add(mapAuctionRecord(rs, stack));
                            }
                        } catch (RuntimeException e) {
                            MailSql.warnOnce("auction " + rowId, "Economy_LD: auction " + rowId + " can't be read", e);
                        }
                    }
                    return auctions;
                }
            } catch (SQLException e) {
                throw new RuntimeException("Failed to load auctions", e);
            }
        }, executor);
    }

    private AuctionRecord mapAuctionRecord(ResultSet rs, ItemStack stack) throws SQLException {
        UUID id = UUID.fromString(rs.getString("id"));
        UUID sellerUuid = UUID.fromString(rs.getString("seller_uuid"));
        String sellerName = rs.getString("seller_name");
        int quantity = Math.max(1, rs.getInt("quantity"));
        long startPrice = rs.getLong("start_price");
        Long buyoutPrice = rs.getObject("buyout_price") == null ? null : rs.getLong("buyout_price");
        long currentBid = rs.getLong("current_bid");
        String bidderRaw = rs.getString("bidder_uuid");
        UUID bidderUuid = bidderRaw == null || bidderRaw.isBlank() ? null : UUID.fromString(bidderRaw);
        String bidderName = rs.getString("bidder_name");
        long expiresAt = rs.getLong("expires_at");
        String status = rs.getString("status");
        return new AuctionRecord(
                id,
                sellerUuid,
                sellerName,
                stack,
                quantity,
                startPrice,
                buyoutPrice,
                currentBid,
                bidderUuid,
                bidderName,
                expiresAt,
                status
        );
    }

    protected void upsertWallet(Connection conn, UUID uuid, String username) throws SQLException {
        try (PreparedStatement insert = conn.prepareStatement(
                "INSERT INTO wallets (uuid, username, balance) VALUES (?, ?, 0) ON CONFLICT(uuid) DO NOTHING")) {
            insert.setString(1, uuid.toString());
            insert.setString(2, username);
            insert.executeUpdate();
        }
        // Only when the name changed: getBalance calls this on every read (audit M2).
        try (PreparedStatement updateName = conn.prepareStatement(
                "UPDATE wallets SET username = ? WHERE uuid = ? AND username <> ?")) {
            updateName.setString(1, username);
            updateName.setString(2, uuid.toString());
            updateName.setString(3, username);
            updateName.executeUpdate();
        }
        releaseNameFromOthers(conn, uuid, username);
    }

    /**
     * A name belongs to one wallet (audit L6): after a rename, another wallet still holding this name (any case) gets
     * the placeholder {@link #ensureWalletExists} uses (the first 16 characters of its UUID — a dash, so never a
     * player name) until its owner logs in again. Checked with an indexed read first, so a balance read writes
     * nothing when there is no clash.
     */
    private static void releaseNameFromOthers(Connection conn, UUID uuid, String username) throws SQLException {
        if (username == null || username.isBlank()) {
            return;
        }
        try (PreparedStatement check = conn.prepareStatement(
                "SELECT 1 FROM wallets WHERE username = ? COLLATE NOCASE AND uuid <> ? LIMIT 1")) {
            check.setString(1, username);
            check.setString(2, uuid.toString());
            try (ResultSet rs = check.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
            }
        }
        try (PreparedStatement clear = conn.prepareStatement(
                "UPDATE wallets SET username = SUBSTR(uuid, 1, 16) WHERE username = ? COLLATE NOCASE AND uuid <> ?")) {
            clear.setString(1, username);
            clear.setString(2, uuid.toString());
            int cleared = clear.executeUpdate();
            if (cleared > 0) {
                net.ledok.economy_ld.EconomyLdMod.LOGGER.info("Name {} now belongs to wallet {}; cleared it from {} older wallet(s)",
                        username, uuid, cleared);
            }
        }
    }

    private void ensureWalletExists(Connection conn, UUID uuid) throws SQLException {
        String fallbackUsername = uuid.toString().substring(0, 16);
        try (PreparedStatement insert = conn.prepareStatement(
                "INSERT INTO wallets (uuid, username, balance) VALUES (?, ?, 0) ON CONFLICT(uuid) DO NOTHING")) {
            insert.setString(1, uuid.toString());
            insert.setString(2, fallbackUsername);
            insert.executeUpdate();
        }
    }

    private UUID findShopOwnerUuidForListing(Connection conn, UUID listingId) throws SQLException {
        try (PreparedStatement q = conn.prepareStatement("""
                SELECT owner_uuid FROM shops
                WHERE id = (SELECT shop_id FROM shop_listings WHERE id = ?)
                """)) {
            q.setString(1, listingId.toString());
            try (ResultSet rs = q.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String ownerRaw = rs.getString("owner_uuid");
                return ownerRaw == null || ownerRaw.isBlank() ? null : UUID.fromString(ownerRaw);
            }
        }
    }

    private boolean isAdminShopForListing(Connection conn, UUID listingId) throws SQLException {
        try (PreparedStatement q = conn.prepareStatement("""
                SELECT s.is_admin FROM shop_listings sl
                JOIN shops s ON sl.shop_id = s.id
                WHERE sl.id = ?
                """)) {
            q.setString(1, listingId.toString());
            try (ResultSet rs = q.executeQuery()) {
                return rs.next() && rs.getBoolean("is_admin");
            }
        }
    }

    private static boolean shopExists(Connection conn, UUID shopId) throws SQLException {
        try (PreparedStatement q = conn.prepareStatement("SELECT 1 FROM shops WHERE id = ?")) {
            q.setString(1, shopId.toString());
            try (ResultSet rs = q.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean shopExistsForListing(Connection conn, UUID listingId) throws SQLException {
        try (PreparedStatement q = conn.prepareStatement("""
                SELECT 1 FROM shop_listings sl JOIN shops s ON sl.shop_id = s.id WHERE sl.id = ?
                """)) {
            q.setString(1, listingId.toString());
            try (ResultSet rs = q.executeQuery()) {
                return rs.next();
            }
        }
    }

    private boolean isAdminShop(Connection conn, UUID shopId) throws SQLException {
        try (PreparedStatement q = conn.prepareStatement("SELECT is_admin FROM shops WHERE id = ?")) {
            q.setString(1, shopId.toString());
            try (ResultSet rs = q.executeQuery()) {
                return rs.next() && rs.getBoolean("is_admin");
            }
        }
    }

    // ---------------------------------------------------------------- daily sell limits

    private static long soldToday(Connection conn, UUID player, UUID listingId, String day) throws SQLException {
        try (PreparedStatement q = conn.prepareStatement(
                "SELECT items FROM shop_daily_sales WHERE player_uuid = ? AND listing_id = ? AND day = ?")) {
            q.setString(1, player.toString());
            q.setString(2, listingId.toString());
            q.setString(3, day);
            try (ResultSet rs = q.executeQuery()) {
                return rs.next() ? rs.getLong("items") : 0L;
            }
        }
    }

    private static long adminCoinsToday(Connection conn, UUID player, String day) throws SQLException {
        try (PreparedStatement q = conn.prepareStatement(
                "SELECT COALESCE(SUM(coins), 0) AS total FROM shop_daily_sales WHERE player_uuid = ? AND day = ? AND admin = 1")) {
            q.setString(1, player.toString());
            q.setString(2, day);
            try (ResultSet rs = q.executeQuery()) {
                return rs.next() ? rs.getLong("total") : 0L;
            }
        }
    }

    private static void recordDailySale(Connection conn, UUID player, UUID listingId, String day, boolean admin,
                                        long items, long coins) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO shop_daily_sales (player_uuid, listing_id, day, admin, items, coins)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(player_uuid, listing_id, day) DO UPDATE SET
                    items = items + excluded.items,
                    coins = coins + excluded.coins
                """)) {
            ps.setString(1, player.toString());
            ps.setString(2, listingId.toString());
            ps.setString(3, day);
            ps.setBoolean(4, admin);
            ps.setLong(5, items);
            ps.setLong(6, coins);
            ps.executeUpdate();
        }
    }

    @Override
    public CompletableFuture<DailySales> getDailySales(UUID player, String day) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                java.util.Map<UUID, Long> items = new java.util.HashMap<>();
                try (PreparedStatement q = conn.prepareStatement(
                        "SELECT listing_id, items FROM shop_daily_sales WHERE player_uuid = ? AND day = ?")) {
                    q.setString(1, player.toString());
                    q.setString(2, day);
                    try (ResultSet rs = q.executeQuery()) {
                        while (rs.next()) {
                            items.put(UUID.fromString(rs.getString("listing_id")), rs.getLong("items"));
                        }
                    }
                }
                return new DailySales(items, adminCoinsToday(conn, player, day));
            } catch (SQLException e) {
                throw new RuntimeException("Failed to read the daily sales of " + player, e);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<Integer> pruneDailySales(String beforeDay) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection();
                 PreparedStatement ps = conn.prepareStatement("DELETE FROM shop_daily_sales WHERE day < ?")) {
                ps.setString(1, beforeDay);
                return ps.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException("Failed to prune daily shop sales", e);
            }
        }, executor);
    }

    /** Longest item data a sale row keeps (characters); a bigger item is stored as its type and name only. */
    private static final int MAX_SALE_ITEM_CHARS = 2048;

    /** Writes one trade at a player shop, inside the trade's own transaction. */
    private void insertShopSale(Connection conn, UUID listingId, boolean bought, UUID player, long items, long coins)
            throws SQLException {
        String shopId;
        String itemNbt;
        try (PreparedStatement ps = conn.prepareStatement("SELECT shop_id, item_nbt FROM shop_listings WHERE id = ?")) {
            ps.setString(1, listingId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                shopId = rs.getString("shop_id");
                itemNbt = rs.getString("item_nbt");
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO shop_sales (shop_id, bought, player_uuid, item_nbt, items, coins, timestamp)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            ps.setString(1, shopId);
            ps.setInt(2, bought ? 1 : 0);
            ps.setString(3, player.toString());
            ps.setString(4, saleItem(itemNbt));
            ps.setLong(5, items);
            ps.setLong(6, coins);
            ps.setLong(7, System.currentTimeMillis() / 1000L);
            ps.executeUpdate();
        }
    }

    /** The item data kept with a sale: a listing's item can be 32 KB, which would add up over thousands of rows. */
    private static String saleItem(String itemNbt) {
        if (itemNbt == null) {
            return "";
        }
        if (itemNbt.length() <= MAX_SALE_ITEM_CHARS) {
            return itemNbt;
        }
        try {
            ItemStack full = ItemStackSerializationUtil.fromBase64(itemNbt);
            ItemStack small = new ItemStack(full.getItem());
            var name = full.get(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
            if (name != null) {
                small.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, name);
            }
            String encoded = ItemStackSerializationUtil.toBase64(small);
            return encoded.length() <= MAX_SALE_ITEM_CHARS ? encoded
                    : ItemStackSerializationUtil.toBase64(new ItemStack(full.getItem()));
        } catch (RuntimeException e) {
            return ""; // the history must never stop a sale
        }
    }

    @Override
    public CompletableFuture<ShopSales> getShopSales(UUID shopId, int limit, long totalsSince) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                List<net.ledok.economy_ld.shop.ShopSale> sales = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT s.bought, s.item_nbt, s.items, s.coins, s.timestamp, w.username
                        FROM shop_sales s
                        LEFT JOIN wallets w ON w.uuid = s.player_uuid
                        WHERE s.shop_id = ?
                        ORDER BY s.id DESC LIMIT ?
                        """)) {
                    ps.setString(1, shopId.toString());
                    ps.setInt(2, Math.max(1, Math.min(200, limit)));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String name = rs.getString("username");
                            sales.add(new net.ledok.economy_ld.shop.ShopSale(rs.getInt("bought") != 0, name == null ? "" : name,
                                    readSaleItem(rs.getString("item_nbt")), rs.getLong("items"), rs.getLong("coins"),
                                    rs.getLong("timestamp")));
                        }
                    }
                }
                long earned = 0L;
                long paid = 0L;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT bought, SUM(coins) AS total FROM shop_sales WHERE shop_id = ? AND timestamp >= ? GROUP BY bought")) {
                    ps.setString(1, shopId.toString());
                    ps.setLong(2, totalsSince);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (rs.getInt("bought") != 0) {
                                earned = rs.getLong("total");
                            } else {
                                paid = rs.getLong("total");
                            }
                        }
                    }
                }
                return new ShopSales(sales, earned, paid);
            } catch (SQLException e) {
                throw new RuntimeException("Failed to load the sales of shop " + shopId, e);
            }
        }, executor);
    }

    /** One item of a sale row; empty when its mod is gone or the data is damaged (the row is still shown). */
    private static ItemStack readSaleItem(String itemNbt) {
        try {
            ItemStack stack = ItemStackSerializationUtil.fromBase64(itemNbt);
            return stack.isEmpty() ? ItemStack.EMPTY : stack.copyWithCount(1);
        } catch (RuntimeException e) {
            return ItemStack.EMPTY;
        }
    }

    @Override
    public CompletableFuture<PrunedHistory> pruneHistory(long beforeSeconds, int limit) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = connection()) {
                return new PrunedHistory(pruneTable(conn, "transactions", beforeSeconds, limit),
                        pruneTable(conn, "shop_sales", beforeSeconds, limit));
            } catch (SQLException e) {
                throw new RuntimeException("Failed to delete old transactions", e);
            }
        }, executor);
    }

    private static int pruneTable(Connection conn, String table, long beforeSeconds, int limit) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + table + " WHERE id IN (SELECT id FROM " + table
                + " WHERE timestamp < ? ORDER BY timestamp LIMIT ?)")) {
            ps.setLong(1, beforeSeconds);
            ps.setInt(2, Math.max(1, limit));
            return ps.executeUpdate();
        }
    }

    private void ensureColumnExists(Connection conn, String tableName, String columnName, String definition) throws SQLException {
        if (columnExists(conn, tableName, columnName)) {
            return;
        }
        try (Statement statement = conn.createStatement()) {
            statement.executeUpdate("ALTER TABLE " + tableName + " ADD COLUMN " + columnName + " " + definition);
        }
    }

    private boolean columnExists(Connection conn, String tableName, String columnName) throws SQLException {
        DatabaseMetaData metaData = conn.getMetaData();
        if (columnExists(metaData, tableName, columnName)) {
            return true;
        }
        if (columnExists(metaData, tableName.toLowerCase(), columnName)) {
            return true;
        }
        return columnExists(metaData, tableName.toUpperCase(), columnName);
    }

    private boolean columnExists(DatabaseMetaData metaData, String tableName, String columnName) throws SQLException {
        try (ResultSet rs = metaData.getColumns(null, null, tableName, null)) {
            while (rs.next()) {
                String col = rs.getString("COLUMN_NAME");
                if (col != null && col.equalsIgnoreCase(columnName)) {
                    return true;
                }
            }
        }
        return false;
    }
}
