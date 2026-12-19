package net.ledok.economy_ld.db;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A listing whose shop row is gone must never pay a seller (audit C1); a normal player shop still trades. */
class OrphanListingTest {
    private static final String DAY = "2026-12-19";

    @TempDir
    Path dir;
    private Path file;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID owner = UUID.randomUUID();
    private final UUID seller = UUID.randomUUID();

    @BeforeEach
    void open() {
        file = dir.resolve("economy_ld.db");
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(file, executor);
        db.initialize().join();
    }

    @AfterEach
    void close() {
        executor.shutdownNow();
    }

    /** Writes rows the way older versions could: without foreign-key enforcement. */
    private void raw(String sql, Object... args) throws SQLException {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private void shop(UUID shopId, UUID shopOwner) throws SQLException {
        raw("INSERT INTO shops (id, owner_uuid, is_admin, world, x, y, z, created_at) VALUES (?, ?, 0, 'minecraft:overworld', 0, 64, 0, 0)",
                shopId.toString(), shopOwner == null ? null : shopOwner.toString());
    }

    private UUID listing(UUID shopId, long priceSell) throws SQLException {
        UUID id = UUID.randomUUID();
        raw("INSERT INTO shop_listings (id, shop_id, item_nbt, price_buy, price_sell, per_op, buy_cap, stock) VALUES (?, ?, 'x', NULL, ?, 1, NULL, 0)",
                id.toString(), shopId.toString(), priceSell);
        return id;
    }

    @Test
    void sellingToAnOrphanListingPaysNothing() throws SQLException {
        UUID listing = listing(UUID.randomUUID(), 1_000_000L); // its shop row does not exist

        assertFalse(db.sellItem(listing, seller, "Seller", 64, 1, 1_000_000L, DAY, 0L).join());
        assertEquals(0L, db.getBalance(seller, "Seller").join());
        assertTrue(db.getTransactionHistory(seller, 10).join().isEmpty());
    }

    @Test
    void sellingToAnOwnerlessPlayerShopPaysNothing() throws SQLException {
        UUID shopId = UUID.randomUUID();
        shop(shopId, null);
        UUID listing = listing(shopId, 500L);

        assertFalse(db.sellItem(listing, seller, "Seller", 1, 1, 500L, DAY, 0L).join());
        assertEquals(0L, db.getBalance(seller, "Seller").join());
    }

    @Test
    void aNormalPlayerShopStillPaysFromTheOwner() throws SQLException {
        UUID shopId = UUID.randomUUID();
        shop(shopId, owner);
        db.addBalance(owner, "Owner", 1_000L).join();
        UUID listing = listing(shopId, 300L);

        assertTrue(db.sellItem(listing, seller, "Seller", 2, 1, 300L, DAY, 0L).join());
        assertEquals(600L, db.getBalance(seller, "Seller").join());
        assertEquals(400L, db.getBalance(owner, "Owner").join());
    }

    @Test
    void restockingAnOrphanListingChangesNothing() throws SQLException {
        UUID listing = listing(UUID.randomUUID(), 10L);
        assertFalse(db.restockListing(listing, 64).join());
    }

    @Test
    void theDatabaseRefusesNewOrphanListings() {
        // The mod's own connections enforce the foreign key: a listing for a missing shop can't be written.
        assertThrows(SQLException.class, () -> {
            try (Connection conn = db.connection();
                 PreparedStatement ps = conn.prepareStatement(
                         "INSERT INTO shop_listings (id, shop_id, item_nbt, per_op, stock) VALUES (?, ?, 'x', 1, 0)")) {
                ps.setString(1, UUID.randomUUID().toString());
                ps.setString(2, UUID.randomUUID().toString());
                ps.executeUpdate();
            }
        });
    }

    @Test
    void anExistingOrphanRowCanStillBeUpdatedAndDeleted() throws SQLException {
        // Rows orphaned by older versions must not break other writes once enforcement is on.
        UUID listing = listing(UUID.randomUUID(), 10L);
        try (Connection conn = db.connection();
             PreparedStatement ps = conn.prepareStatement("UPDATE shop_listings SET price_sell = 11 WHERE id = ?")) {
            ps.setString(1, listing.toString());
            assertEquals(1, ps.executeUpdate());
        }
        db.removeListing(listing).join();
    }
}
