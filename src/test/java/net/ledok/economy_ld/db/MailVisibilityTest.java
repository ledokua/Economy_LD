package net.ledok.economy_ld.db;

import net.ledok.economy_ld.mail.Mail;
import net.ledok.economy_ld.mail.MailContent;
import net.ledok.economy_ld.mail.MailDraft;
import net.ledok.economy_ld.mail.MailKind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which mail a player sees — their own and mail to all players, minus expired and deleted — found through indexes
 * rather than a walk over all mail (audit L13), with the same results as the query it replaced.
 */
class MailVisibilityTest {
    /** The 1.0.11 query, kept here to compare against. */
    private static final String OLD_VISIBLE = """
            SELECT m.id, s.read_at, s.claimed_at
            FROM mail m
            LEFT JOIN mail_status s ON s.mail_id = m.id AND s.player_uuid = ?
            WHERE m.expires_at >= ?
              AND s.deleted_at IS NULL
              AND (m.audience = 'all' OR s.player_uuid IS NOT NULL)
            ORDER BY m.created_at DESC, m.id DESC
            """;

    @TempDir
    Path dir;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();

    @BeforeEach
    void open() {
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(dir.resolve("economy_ld.db"), executor);
        db.initialize().join();
    }

    @AfterEach
    void close() {
        executor.shutdownNow();
    }

    private MailDraft.Builder draft(long coins) {
        return MailDraft.builder(MailKind.ADMIN, MailContent.translated("t", null, List.of())).sender("Staff", null).coins(coins);
    }

    private long send(MailDraft draft) {
        return db.sendMail(draft).join();
    }

    private List<Long> ids(UUID player) {
        return db.listMail(player).join().stream().map(Mail::id).toList();
    }

    /** What the old query returned: id, read, claimed per row. */
    private List<String> oldRows(UUID player) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection conn = db.connection(); PreparedStatement ps = conn.prepareStatement(OLD_VISIBLE)) {
            ps.setString(1, player.toString());
            ps.setLong(2, System.currentTimeMillis() / 1000L);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(rs.getLong(1) + ":" + (rs.getObject(2) != null) + ":" + (rs.getObject(3) != null));
                }
            }
        }
        return rows;
    }

    private List<String> newRows(UUID player) {
        return db.listMail(player).join().stream().map(m -> m.id() + ":" + m.read() + ":" + m.claimed()).toList();
    }

    /** MailSql.get: one mail by id, as the player sees it. */
    private java.util.Optional<Mail> get(UUID player, long mailId) throws SQLException {
        try (Connection conn = db.connection()) {
            return MailSql.get(conn, player, mailId);
        }
    }

    private void expire(long mailId) throws SQLException {
        try (Connection conn = db.connection();
             PreparedStatement ps = conn.prepareStatement("UPDATE mail SET expires_at = ? WHERE id = ?")) {
            ps.setLong(1, System.currentTimeMillis() / 1000L - 10);
            ps.setLong(2, mailId);
            ps.executeUpdate();
        }
    }

    @Test
    void playersAndAllAudiencesWithDeletedAndClaimedStates() throws SQLException {
        long toAlice = send(draft(0).to(alice).build());
        long toBoth = send(draft(0).to(List.of(alice, bob)).build());
        long everyone = send(draft(0).toAll().build());
        long everyoneCoins = send(draft(10).toAll().build());
        long aliceCoins = send(draft(25).to(alice).build());
        long expiredAll = send(draft(0).toAll().build());
        long expiredAlice = send(draft(0).to(alice).build());
        expire(expiredAll);
        expire(expiredAlice);

        assertTrue(db.deleteMail(alice, toBoth).join());
        assertTrue(db.deleteMail(alice, everyone).join());
        assertTrue(db.claimMail(bob, everyoneCoins).join().isPresent());
        assertTrue(db.claimMail(alice, aliceCoins).join().isPresent());
        db.markMailRead(bob, toBoth).join();

        assertEquals(List.of(aliceCoins, everyoneCoins, toAlice), ids(alice));
        assertEquals(List.of(everyoneCoins, everyone, toBoth), ids(bob));
        // Carol never opened anything: she sees only the mail to all players.
        assertEquals(List.of(everyoneCoins, everyone), ids(carol));

        Mail bobsClaimed = db.listMail(bob).join().get(0);
        assertTrue(bobsClaimed.claimed() && bobsClaimed.read());
        assertFalse(db.listMail(alice).join().stream().filter(m -> m.id() == everyoneCoins).findFirst().orElseThrow().claimed());

        assertEquals(2, db.countUnreadMail(alice).join(), "toAlice and everyoneCoins; the claim marked aliceCoins read");
        assertEquals(1, db.countUnreadMail(bob).join());
        assertEquals(2, db.countUnreadMail(carol).join());
        assertTrue(get(alice, expiredAlice).isEmpty());
        assertTrue(get(alice, toBoth).isEmpty());
        assertTrue(get(bob, toBoth).isPresent());
        assertTrue(get(carol, toAlice).isEmpty());

        for (UUID player : List.of(alice, bob, carol)) {
            assertEquals(oldRows(player), newRows(player), "same rows as the old query for " + player);
        }
    }

    @Test
    void theInboxIsFoundThroughIndexes() throws SQLException {
        List<String> plan = new ArrayList<>();
        try (Connection conn = db.connection();
             PreparedStatement ps = conn.prepareStatement("EXPLAIN QUERY PLAN SELECT m.id " + """
                     FROM (SELECT mail_id AS id FROM mail_status WHERE player_uuid = ?
                           UNION
                           SELECT id FROM mail WHERE audience = 'all' AND expires_at >= ?) v
                     JOIN mail m ON m.id = v.id
                     LEFT JOIN mail_status s ON s.mail_id = m.id AND s.player_uuid = ?
                     WHERE m.expires_at >= ?
                       AND s.deleted_at IS NULL
                     """)) {
            ps.setString(1, alice.toString());
            ps.setLong(2, 0);
            ps.setString(3, alice.toString());
            ps.setLong(4, 0);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    plan.add(rs.getString("detail"));
                }
            }
        }
        assertTrue(plan.stream().anyMatch(l -> l.contains("INDEX mail_status_player")), plan.toString());
        assertTrue(plan.stream().anyMatch(l -> l.contains("INDEX mail_audience_expires")), plan.toString());
        assertTrue(plan.stream().noneMatch(l -> l.contains("INDEX mail_expires")), plan.toString());
    }
}
