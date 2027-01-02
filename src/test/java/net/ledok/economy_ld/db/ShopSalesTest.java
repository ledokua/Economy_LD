package net.ledok.economy_ld.db;

import net.ledok.economy_ld.config.EconomyConfig;
import net.ledok.economy_ld.shop.ShopSale;
import net.ledok.economy_ld.util.ItemStackSerializationUtil;
import net.ledok.economy_ld.util.ServerRegistryAccess;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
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
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shop owner's sales history and the deletion of old transactions (1.0.18), on a real SQLite file. */
class ShopSalesTest {
    private static final String DAY = "2026-12-27";
    private static final long DAY_SECONDS = 86_400L;
    private static String diamond;

    @TempDir
    Path dir;
    private Path file;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID owner = UUID.randomUUID();
    private final UUID player = UUID.randomUUID();
    private final UUID shop = UUID.randomUUID();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        ServerRegistryAccess.set(registries);
        diamond = ItemStackSerializationUtil.toBase64(new ItemStack(Items.DIAMOND), registries);
    }

    @BeforeEach
    void open() throws SQLException {
        file = dir.resolve("economy_ld.db");
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(file, executor);
        db.initialize().join();
        db.setBalance(owner, "Owner", 1_000L).join();
        db.setBalance(player, "Player", 1_000L).join();
        shop(shop, owner, false);
    }

    @AfterEach
    void close() {
        db.shutdown().join();
        executor.shutdownNow();
    }

    private void raw(String sql, Object... args) throws SQLException {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private long count(String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private void shop(UUID id, UUID shopOwner, boolean admin) throws SQLException {
        raw("INSERT INTO shops (id, owner_uuid, is_admin, world, x, y, z, created_at) VALUES (?, ?, ?, 'minecraft:overworld', 0, 64, 0, 0)",
                id.toString(), shopOwner == null ? null : shopOwner.toString(), admin ? 1 : 0);
    }

    private UUID listing(UUID shopId, String item, Long buy, Long sell, Long stock) throws SQLException {
        UUID id = UUID.randomUUID();
        raw("INSERT INTO shop_listings (id, shop_id, item_nbt, price_buy, price_sell, per_op, buy_cap, stock, daily_limit) "
                + "VALUES (?, ?, ?, ?, ?, 4, NULL, ?, 1000)", id.toString(), shopId.toString(), item, buy, sell, stock);
        return id;
    }

    private EconomyDatabase.ShopSales sales(UUID shopId) {
        return db.getShopSales(shopId, 100, 0L).join();
    }

    @Test
    void bothDirectionsAreRecordedNewestFirst() throws SQLException {
        UUID listing = listing(shop, diamond, 10L, 6L, 64L);
        assertTrue(db.buyItem(listing, player, "Player", 2, 4, 10L).join());
        assertTrue(db.sellItem(listing, player, "Player", 1, 4, 6L, DAY, 0L).join());

        EconomyDatabase.ShopSales page = sales(shop);
        assertEquals(2, page.sales().size());
        ShopSale sold = page.sales().get(0);
        assertFalse(sold.bought());
        assertEquals(4L, sold.items());
        assertEquals(6L, sold.coins());
        ShopSale bought = page.sales().get(1);
        assertTrue(bought.bought());
        assertEquals("Player", bought.player());
        assertEquals(8L, bought.items());
        assertEquals(20L, bought.coins());
        assertTrue(bought.item().is(Items.DIAMOND));
        assertEquals(1, bought.item().getCount());
        assertEquals(20L, page.earned());
        assertEquals(6L, page.paid());
        assertEquals(1_014L, db.getBalance(owner, "Owner").join());
    }

    @Test
    void aRefusedTradeAndAnotherShopLeaveNoRow() throws SQLException {
        UUID listing = listing(shop, diamond, 10L, null, 3L); // 4 per buy, 3 in stock
        assertFalse(db.buyItem(listing, player, "Player", 1, 4, 10L).join());
        UUID other = UUID.randomUUID();
        shop(other, owner, false);
        assertTrue(db.buyItem(listing(other, diamond, 10L, null, 64L), player, "Player", 1, 4, 10L).join());

        assertTrue(sales(shop).sales().isEmpty());
        assertEquals(1, sales(other).sales().size());
    }

    @Test
    void adminShopTradesAreNotKept() throws SQLException {
        UUID admin = UUID.randomUUID();
        shop(admin, null, true);
        UUID listing = listing(admin, diamond, 10L, 6L, null);
        assertTrue(db.buyItem(listing, player, "Player", 1, 4, 10L).join());
        assertTrue(db.sellItem(listing, player, "Player", 1, 4, 6L, DAY, 0L).join());

        assertEquals(0L, count("SELECT COUNT(*) FROM shop_sales"));
        assertEquals(2L, count("SELECT COUNT(*) FROM transactions"));
    }

    @Test
    void theHistorySurvivesARemovedListingAndAnUnreadableItem() throws SQLException {
        UUID listing = listing(shop, diamond, 10L, null, 64L);
        assertTrue(db.buyItem(listing, player, "Player", 1, 4, 10L).join());
        try (var conn = db.connection(); var st = conn.createStatement()) {
            st.executeUpdate("UPDATE shop_sales SET item_nbt = 'bm90IGFuIGl0ZW0='"); // its mod was removed since
        }
        db.removeListing(listing).join();

        ShopSale sale = sales(shop).sales().get(0);
        assertTrue(sale.item().isEmpty());
        assertEquals(4L, sale.items());
    }

    @Test
    void aHugeItemIsKeptAsTypeAndName() throws SQLException {
        ItemStack big = new ItemStack(Items.DIAMOND_SWORD);
        big.set(DataComponents.CUSTOM_NAME, Component.literal("Oathkeeper"));
        Random random = new Random(1);
        List<Component> lore = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            lore.add(Component.literal(Long.toHexString(random.nextLong()) + Long.toHexString(random.nextLong())));
        }
        big.set(DataComponents.LORE, new ItemLore(lore));
        String encoded = ItemStackSerializationUtil.toBase64(big);
        assertTrue(encoded.length() > 2048);
        assertTrue(db.buyItem(listing(shop, encoded, 10L, null, 64L), player, "Player", 1, 4, 10L).join());

        assertTrue(count("SELECT MAX(LENGTH(item_nbt)) FROM shop_sales") <= 2048);
        ItemStack kept = sales(shop).sales().get(0).item();
        assertTrue(kept.is(Items.DIAMOND_SWORD));
        assertEquals("Oathkeeper", kept.getHoverName().getString());
    }

    @Test
    void totalsCoverOnlyTheAskedDays() throws SQLException {
        long now = System.currentTimeMillis() / 1000L;
        sale(now - 8 * DAY_SECONDS, 1, 500);
        sale(now - DAY_SECONDS, 1, 30);
        sale(now - DAY_SECONDS, 0, 12);

        EconomyDatabase.ShopSales page = db.getShopSales(shop, 100, now - 7 * DAY_SECONDS).join();
        assertEquals(3, page.sales().size());
        assertEquals(30L, page.earned());
        assertEquals(12L, page.paid());
    }

    private void sale(long timestamp, int bought, long coins) throws SQLException {
        raw("INSERT INTO shop_sales (shop_id, bought, player_uuid, item_nbt, items, coins, timestamp) VALUES (?, ?, ?, ?, 1, ?, ?)",
                shop.toString(), bought, player.toString(), diamond, coins, timestamp);
    }

    private void transaction(long timestamp) throws SQLException {
        raw("INSERT INTO transactions (type, from_uuid, to_uuid, amount, note, timestamp) VALUES ('PAY', ?, ?, 5, NULL, ?)",
                player.toString(), owner.toString(), timestamp);
    }

    @Test
    void pruningDeletesOnlyOldRowsInBatches() throws SQLException {
        long now = System.currentTimeMillis() / 1000L;
        long before = now - 40 * DAY_SECONDS;
        for (int i = 0; i < 5; i++) {
            transaction(before - 1 - i);
        }
        transaction(before); // exactly 40 days old: stays
        transaction(now);
        sale(before - 1, 1, 10);
        sale(now, 1, 10);
        assertEquals(net.ledok.economy_ld.api.PaymentResult.APPLIED,
                db.addBalanceOnce(player, "Player", 7L, "TEST", null, "test:old").join());
        raw("UPDATE payment_ids SET applied_at = 0");
        raw("UPDATE transactions SET timestamp = 1 WHERE type = 'TEST'");
        raw("INSERT INTO auctions (id, seller_uuid, item_nbt, quantity, start_price, buyout_price, current_bid, bidder_uuid, expires_at, status) "
                + "VALUES ('a', 's', 'x', 1, 1, NULL, 1, NULL, 1, 'SOLD')");
        long ownerBefore = db.getBalance(owner, "Owner").join();

        assertEquals(new EconomyDatabase.PrunedHistory(4, 1), db.pruneHistory(before, 4).join());
        assertEquals(new EconomyDatabase.PrunedHistory(2, 0), db.pruneHistory(before, 4).join());
        assertEquals(new EconomyDatabase.PrunedHistory(0, 0), db.pruneHistory(before, 4).join());

        assertEquals(2L, count("SELECT COUNT(*) FROM transactions"));
        assertEquals(1L, count("SELECT COUNT(*) FROM shop_sales"));
        // What must outlive its transaction row: the payment id (no double payment), finished auctions, balances.
        assertEquals(net.ledok.economy_ld.api.PaymentResult.ALREADY_APPLIED,
                db.addBalanceOnce(player, "Player", 7L, "TEST", null, "test:old").join());
        assertEquals(1L, count("SELECT COUNT(*) FROM auctions"));
        assertEquals(ownerBefore, db.getBalance(owner, "Owner").join());
    }

    @Test
    void keepDaysIsBounded() {
        assertEquals(40, keepDays(40));
        assertEquals(0, keepDays(0));
        assertEquals(0, keepDays(-5));
        assertEquals(EconomyConfig.History.MIN_KEEP_DAYS, keepDays(1));
        assertEquals(3650, keepDays(1_000_000));
        EconomyConfig missing = new EconomyConfig();
        missing.history = null; // a config written before 1.0.18 with an explicit null
        missing.sanitize();
        assertEquals(40, missing.history.keepDays);
    }

    private static int keepDays(int raw) {
        EconomyConfig config = new EconomyConfig();
        config.history.keepDays = raw;
        config.sanitize();
        return config.history.keepDays;
    }
}
