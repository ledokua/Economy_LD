package net.ledok.economy_ld.db;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The clean-up of old transactions on a whole database (1.0.18): what it must leave, a big backlog, both histories. */
class HistoryPruneTest {
    private static final long DAY = 86_400L;

    @TempDir
    Path dir;
    private Path file;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID owner = UUID.randomUUID();
    private final UUID player = UUID.randomUUID();
    private final long now = System.currentTimeMillis() / 1000L;
    private final long before = now - 40 * DAY;

    /** Reading a sale's item touches the item registry. */
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        net.ledok.economy_ld.util.ServerRegistryAccess.set(net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                net.minecraft.core.registries.BuiltInRegistries.REGISTRY));
    }

    @BeforeEach
    void open() {
        file = dir.resolve("economy_ld.db");
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(file, executor);
        db.initialize().join();
    }

    @AfterEach
    void close() {
        db.shutdown().join();
        executor.shutdownNow();
    }

    private Connection raw() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
    }

    private void raw(String sql, Object... args) throws SQLException {
        try (Connection conn = raw(); PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    /** Every row of every table except the two that are pruned, as text. */
    private Map<String, List<String>> everythingElse() throws SQLException {
        Map<String, List<String>> tables = new LinkedHashMap<>();
        try (Connection conn = raw()) {
            List<String> names = new ArrayList<>();
            try (ResultSet rs = conn.createStatement().executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
            names.removeAll(List.of("transactions", "shop_sales"));
            for (String name : names) {
                List<String> rows = new ArrayList<>();
                try (ResultSet rs = conn.createStatement().executeQuery("SELECT * FROM " + name)) {
                    while (rs.next()) {
                        StringBuilder row = new StringBuilder();
                        for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                            row.append(rs.getString(i)).append('|');
                        }
                        rows.add(row.toString());
                    }
                }
                tables.put(name, rows);
            }
        }
        return tables;
    }

    /** One row in every table, all dated 1970, so anything that went by age would go. */
    private void ancientRowEverywhere() throws SQLException {
        String o = owner.toString();
        String p = player.toString();
        raw("INSERT INTO wallets (uuid, username, balance) VALUES (?, 'Owner', 500)", o);
        raw("INSERT INTO wallets (uuid, username, balance) VALUES (?, 'Player', 500)", p);
        raw("INSERT INTO shops (id, owner_uuid, is_admin, world, x, y, z, created_at) VALUES ('shop', ?, 0, 'w', 0, 0, 0, 1)", o);
        raw("INSERT INTO shop_listings (id, shop_id, item_nbt, price_buy, per_op, stock) VALUES ('listing', 'shop', 'x', 5, 1, 9)");
        raw("INSERT INTO shop_daily_sales (player_uuid, listing_id, day, admin, items, coins) VALUES (?, 'listing', '1970-01-01', 0, 3, 4)", p);
        for (String status : List.of("ACTIVE", "SOLD", "EXPIRED", "CANCELED")) {
            raw("INSERT INTO auctions (id, seller_uuid, item_nbt, quantity, start_price, current_bid, expires_at, status) VALUES (?, ?, 'x', 1, 1, 1, 1, ?)",
                    status, o, status);
        }
        raw("INSERT INTO player_auction_limits (uuid, bonus) VALUES (?, 2)", p);
        raw("INSERT INTO payment_ids (payment_id, kind, player_uuid, amount, applied, type, applied_at) VALUES ('duels_ld:wager:1:take', 'TAKE', ?, 5, 5, 'DUELS_LD', 1)", p);
        raw("INSERT INTO mail (id, kind, sender_name, content, lc_amount, audience, created_at, expires_at) VALUES (1, 'SYSTEM', 's', '{}', 7, 'players', 1, 1)");
        raw("INSERT INTO mail_items (mail_id, slot, item_nbt, count) VALUES (1, 0, 'x', 1)");
        raw("INSERT INTO mail_status (mail_id, player_uuid) VALUES (1, ?)", p);
        raw("INSERT INTO expired_mail_items (mail_id, player_uuid, mail_kind, mail_content, slot, item_nbt, count, expired_at) VALUES (9, ?, 'SYSTEM', '{}', 0, 'x', 1, 1)", p);
    }

    @Test
    void nothingButTheTwoLogsIsTouched() throws SQLException {
        ancientRowEverywhere();
        raw("INSERT INTO transactions (type, from_uuid, amount, timestamp) VALUES ('DUELS_LD', ?, 5, 1)", player.toString());
        raw("INSERT INTO shop_sales (shop_id, bought, player_uuid, item_nbt, items, coins, timestamp) VALUES ('shop', 1, ?, 'x', 1, 5, 1)", player.toString());
        Map<String, List<String>> expected = everythingElse();
        expected.forEach((table, rows) -> assertFalse(rows.isEmpty(), "this test has no row in " + table));

        assertEquals(new EconomyDatabase.PrunedHistory(1, 1), HistoryPruner.run(db, before, () -> false).join());

        assertEquals(expected, everythingElse());
        assertTrue(db.findPayment("duels_ld:wager:1:take").join().isPresent());
        assertEquals(1, db.listExpiredMailItems(player, false, 20).join().size());
    }

    @Test
    void aBigBacklogGoesInBatchesAndPaymentsRunInBetween() throws SQLException {
        int old = 300_000;
        int recent = 20_000;
        db.setBalance(player, "Player", 1_000L).join();
        try (Connection conn = raw()) {
            conn.createStatement().execute("DROP INDEX transactions_time"); // as an older version left the table
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO transactions (type, from_uuid, to_uuid, amount, note, timestamp) VALUES ('SHOP_BUY', ?, ?, 5, '4 items', ?)")) {
                for (int i = 0; i < old + recent; i++) {
                    ps.setString(1, player.toString());
                    ps.setString(2, owner.toString());
                    ps.setLong(3, i < old ? before - old + i : now - recent + i);
                    ps.addBatch();
                    if (i % 10_000 == 0) {
                        ps.executeBatch();
                    }
                }
                ps.executeBatch();
            }
            conn.commit();
        }
        long t0 = System.nanoTime();
        db.initialize().join(); // the first start of 1.0.18: adds the index
        long t1 = System.nanoTime();
        CompletableFuture<EconomyDatabase.PrunedHistory> run = HistoryPruner.run(db, before, () -> false);
        long returned = System.nanoTime();
        long slowest = 0L;
        int payments = 0;
        while (!run.isDone()) {
            long start = System.nanoTime();
            assertTrue(db.takeBalanceLogged(player, "Player", 1L, "TEST", null).join());
            slowest = Math.max(slowest, System.nanoTime() - start);
            if (++payments == 500) {
                break;
            }
        }
        assertEquals(new EconomyDatabase.PrunedHistory(old, 0), run.join());
        long t2 = System.nanoTime();
        System.out.printf("[prune] index %d ms, call returned in %d us, %d rows in %d ms, %d payments meanwhile, slowest %d ms%n",
                (t1 - t0) / 1_000_000, (returned - t1) / 1_000, old, (t2 - t1) / 1_000_000, payments, slowest / 1_000_000);

        assertTrue(payments >= 5, "payments must get their turn between the batches, got " + payments);
        assertTrue(slowest < 2_000_000_000L, "a payment waited " + slowest / 1_000_000 + " ms");
        assertEquals(1_000L - payments, db.getBalance(player, "Player").join());
        try (Connection conn = raw(); ResultSet rs = conn.createStatement().executeQuery("SELECT COUNT(*) FROM transactions")) {
            rs.next();
            assertEquals(recent + payments, rs.getInt(1));
        }
    }

    @Test
    void aStopEndsTheRunAfterOneBatch() throws SQLException {
        try (Connection conn = raw()) {
            conn.createStatement().executeUpdate("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 5000) "
                    + "INSERT INTO transactions (type, amount, timestamp) SELECT 'PAY', 1, 1 FROM n");
        }
        assertEquals(new EconomyDatabase.PrunedHistory(HistoryPruner.BATCH, 0), HistoryPruner.run(db, before, () -> true).join());
        assertEquals(new EconomyDatabase.PrunedHistory(5000 - HistoryPruner.BATCH, 0), HistoryPruner.run(db, before, () -> false).join());
    }

    /** /eco history and the owner's sales window must tell the same story after a clean-up. */
    @Test
    void bothHistoriesAgreeAfterACleanUp() throws SQLException {
        db.setBalance(player, "Player", 100_000L).join();
        db.setBalance(owner, "Owner", 100_000L).join();
        UUID shop = UUID.randomUUID();
        UUID listing = UUID.randomUUID();
        raw("INSERT INTO shops (id, owner_uuid, is_admin, world, x, y, z, created_at) VALUES (?, ?, 0, 'w', 0, 0, 0, 1)", shop.toString(), owner.toString());
        raw("INSERT INTO shop_listings (id, shop_id, item_nbt, price_buy, price_sell, per_op, stock) VALUES (?, ?, ?, 10, 6, 2, 1000)",
                listing.toString(), shop.toString(), net.ledok.economy_ld.util.ItemStackSerializationUtil.toBase64(
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND)));
        for (int i = 1; i <= 12; i++) {
            if (i % 3 == 0) {
                assertTrue(db.sellItem(listing, player, "Player", i, 2, 6L, "2026-12-27", 0L).join());
            } else {
                assertTrue(db.buyItem(listing, player, "Player", i, 2, 10L).join());
            }
        }
        // Trades 1–5 become 41 days old, in both logs.
        raw("UPDATE transactions SET timestamp = ? WHERE id <= 5", now - 41 * DAY);
        raw("UPDATE shop_sales SET timestamp = ? WHERE id <= 5", now - 41 * DAY);

        assertEquals(new EconomyDatabase.PrunedHistory(5, 5), HistoryPruner.run(db, before, () -> false).join());

        List<String> log = db.getTransactionHistory(owner, 100).join().stream()
                .map(e -> e.type() + " " + e.amount() + " " + e.note() + " " + e.timestamp()).toList();
        List<String> sales = db.getShopSales(shop, 100, 0L).join().sales().stream()
                .map(s -> (s.bought() ? "SHOP_BUY " : "SHOP_SELL ") + s.coins() + " " + s.items() + " items " + s.timestamp()).toList();
        assertEquals(7, log.size());
        assertEquals(log, sales);
    }
}
