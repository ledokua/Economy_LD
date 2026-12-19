package net.ledok.economy_ld.db;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Expired mail pays its unclaimed coins to the recipient (audit M1); a balance peek writes nothing (audit M2). */
class MailExpiryTest {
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
        executor.shutdownNow();
    }

    private long count(String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0;
        }
    }

    /** A mail with {@code coins}, expired an hour ago, to {@code audience}; with a status row for the player. */
    private long expiredMail(String audience, long coins, Long claimedAt) throws SQLException {
        long now = System.currentTimeMillis() / 1000L;
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath())) {
            long id;
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO mail (kind, sender_name, content, lc_amount, audience, created_at, expires_at)
                    VALUES ('SYSTEM', 'economy_ld.mail.sender.system', '{}', ?, ?, ?, ?)
                    """, java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, coins);
                ps.setString(2, audience);
                ps.setLong(3, now - 8 * 86_400L);
                ps.setLong(4, now - 3_600L);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    id = keys.getLong(1);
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
    void unclaimedCoinsGoToTheWalletWhenMailExpires() throws SQLException {
        long id = expiredMail("players", 750L, null);

        db.cleanExpiredMail().join();

        assertEquals(750L, db.peekBalance(player).join());
        var history = db.getTransactionHistory(player, 10).join();
        assertEquals(1, history.size());
        assertEquals("MAIL_EXPIRED", history.get(0).type());
        assertEquals("mail:" + id, history.get(0).note());
        assertEquals(0L, count("SELECT COUNT(*) FROM mail"));
    }

    @Test
    void claimedOrToAllMailPaysNothingMore() throws SQLException {
        expiredMail("players", 750L, 1L);
        expiredMail("all", 900L, null);

        db.cleanExpiredMail().join();

        assertEquals(0L, db.peekBalance(player).join());
        assertTrue(db.getTransactionHistory(player, 10).join().isEmpty());
        assertEquals(0L, count("SELECT COUNT(*) FROM mail"));
    }

    @Test
    void peekingABalanceCreatesNoWallet() throws SQLException {
        assertEquals(0L, db.peekBalance(player).join());
        assertEquals(0L, count("SELECT COUNT(*) FROM wallets"));
    }
}
