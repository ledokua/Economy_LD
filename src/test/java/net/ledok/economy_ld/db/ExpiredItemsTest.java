package net.ledok.economy_ld.db;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Items of expired mail are deleted but kept for staff to mail back (audit M1, 1.0.14); the database runs in WAL mode
 * on one connection (audit M2).
 */
class ExpiredItemsTest {
    @TempDir
    Path dir;
    private Path file;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID player = UUID.randomUUID();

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

    private String single(String sql) throws SQLException {
        try (Connection conn = raw(); PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    /** A mail expired an hour ago to the player, holding two stored items (stored text; nothing decodes it). */
    private long expiredMailWithItems(Long claimedAt) throws SQLException {
        long now = System.currentTimeMillis() / 1000L;
        try (Connection conn = raw()) {
            long id;
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO mail (kind, sender_name, content, lc_amount, audience, created_at, expires_at)
                    VALUES ('SYSTEM', 'economy_ld.mail.sender.system', '{}', 0, 'players', ?, ?)
                    """, java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, now - 8 * 86_400L);
                ps.setLong(2, now - 3_600L);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO mail_items (mail_id, slot, item_nbt, count) VALUES (?, ?, ?, ?)")) {
                for (int slot = 0; slot < 2; slot++) {
                    ps.setLong(1, id);
                    ps.setInt(2, slot);
                    ps.setString(3, "stored-item-" + slot);
                    ps.setInt(4, 10 + slot);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO mail_status (mail_id, player_uuid, claimed_at) VALUES (?, ?, ?)")) {
                ps.setLong(1, id);
                ps.setString(2, player.toString());
                ps.setObject(3, claimedAt);
                ps.executeUpdate();
            }
            return id;
        }
    }

    @Test
    void unclaimedItemsAreKeptAndCanBeMailedBack() throws SQLException {
        long expired = expiredMailWithItems(null);

        db.cleanExpiredMail().join();

        assertEquals("0", single("SELECT COUNT(*) FROM mail"));
        var kept = db.listExpiredMailItems(player, false, 20).join();
        assertEquals(2, kept.size());
        assertEquals(expired, kept.get(0).mailId());

        assertEquals(2, db.restoreExpiredMailItems(player).join());

        assertEquals("1", single("SELECT COUNT(*) FROM mail"));
        assertEquals("stored-item-0|10,stored-item-1|11",
                single("SELECT GROUP_CONCAT(item_nbt || '|' || count) FROM (SELECT * FROM mail_items ORDER BY slot)"));
        assertEquals(player.toString(), single("SELECT player_uuid FROM mail_status"));
        assertTrue(db.listExpiredMailItems(player, false, 20).join().isEmpty());
        var restored = db.listExpiredMailItems(player, true, 20).join();
        assertEquals(2, restored.size());
        assertNotNull(restored.get(0).restoredAt());
        // A second restore sends nothing more.
        assertEquals(0, db.restoreExpiredMailItems(player).join());
        assertEquals("1", single("SELECT COUNT(*) FROM mail"));
    }

    @Test
    void claimedItemsAreNotKept() throws SQLException {
        expiredMailWithItems(1L);

        db.cleanExpiredMail().join();

        assertEquals("0", single("SELECT COUNT(*) FROM mail"));
        assertTrue(db.listExpiredMailItems(player, true, 20).join().isEmpty());
    }

    @Test
    void databaseRunsInWalModeAndCheckpointsOnShutdown() throws SQLException {
        assertEquals("wal", single("PRAGMA journal_mode"));
        db.peekBalance(player).join();

        db.shutdown().join();

        assertFalse(Files.exists(dir.resolve("economy_ld.db-wal")), "the WAL is folded back when the database closes");
        // Still usable after a shutdown: the next call reopens the connection.
        assertEquals(0L, db.peekBalance(player).join());
    }
}
