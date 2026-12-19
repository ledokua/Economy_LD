package net.ledok.economy_ld.db;

import net.ledok.economy_ld.mail.EconomyMail;
import net.ledok.economy_ld.mail.Mail;
import net.ledok.economy_ld.mail.MailAttachment;
import net.ledok.economy_ld.mail.MailContent;
import net.ledok.economy_ld.mail.MailDraft;
import net.ledok.economy_ld.mail.MailExtras;
import net.ledok.economy_ld.mail.MailKind;
import net.ledok.economy_ld.mail.MailNotifier;
import net.ledok.economy_ld.mail.MailReasons;
import net.ledok.economy_ld.mail.SentMail;
import net.ledok.economy_ld.util.ItemStackSerializationUtil;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The mail tables and every query on them, on a connection the caller owns (so auction results
 * are mailed inside the auction's own transaction). Times are epoch seconds.
 * <ul>
 *   <li>{@code mail}: one row per mail — kind, sender, content JSON, coins, audience
 *   ({@code players} or {@code all}), the staff log's audience note, created, expires, and {@code extras}
 *   (other mods' attachments as JSON, {@link MailExtras}; "" for none — added to older databases in 1.0.8);</li>
 *   <li>{@code mail_items}: its items (one-count NBT + count), in slot order;</li>
 *   <li>{@code mail_status}: per player — read, claimed, deleted. Written at send time for
 *   {@code players} mail; for {@code all} mail when the player first opens, claims or deletes it,
 *   so players who join later still see it.</li>
 * </ul>
 */
public final class MailSql {

    /** How long automatic mail stays (seconds); set from the config at startup. */
    private static volatile long systemExpirySeconds = 7 * 86_400L;

    /** Config {@code mail.systemExpiryDays}, applied at startup and on reload. */
    public static void setSystemExpiryDays(int days) {
        systemExpirySeconds = Math.max(1, days) * 86_400L;
    }

    private static final String VISIBLE = """
            FROM mail m
            LEFT JOIN mail_status s ON s.mail_id = m.id AND s.player_uuid = ?
            WHERE m.expires_at >= ?
              AND s.deleted_at IS NULL
              AND (m.audience = 'all' OR s.player_uuid IS NOT NULL)
            """;

    private MailSql() {
    }

    static void createTables(Statement statement) throws SQLException {
        statement.executeUpdate("""
                CREATE TABLE IF NOT EXISTS mail (
                    id            INTEGER PRIMARY KEY AUTOINCREMENT,
                    kind          VARCHAR(16) NOT NULL,
                    sender_name   VARCHAR(64) NOT NULL,
                    sender_uuid   VARCHAR(36),
                    content       TEXT NOT NULL,
                    lc_amount     BIGINT NOT NULL DEFAULT 0,
                    audience      VARCHAR(16) NOT NULL,
                    audience_note TEXT NOT NULL DEFAULT '',
                    created_at    BIGINT NOT NULL,
                    expires_at    BIGINT NOT NULL,
                    extras        TEXT NOT NULL DEFAULT ''
                )
                """);
        statement.executeUpdate("""
                CREATE TABLE IF NOT EXISTS mail_items (
                    mail_id   INTEGER NOT NULL,
                    slot      INT NOT NULL,
                    item_nbt  TEXT NOT NULL,
                    count     INT NOT NULL,
                    PRIMARY KEY (mail_id, slot)
                )
                """);
        statement.executeUpdate("""
                CREATE TABLE IF NOT EXISTS mail_status (
                    mail_id      INTEGER NOT NULL,
                    player_uuid  VARCHAR(36) NOT NULL,
                    read_at      BIGINT,
                    claimed_at   BIGINT,
                    deleted_at   BIGINT,
                    PRIMARY KEY (mail_id, player_uuid)
                )
                """);
        statement.executeUpdate("CREATE INDEX IF NOT EXISTS mail_status_player ON mail_status (player_uuid)");
        statement.executeUpdate("CREATE INDEX IF NOT EXISTS mail_expires ON mail (expires_at)");
        // The inbox this replaces (no migration: nothing was published).
        statement.executeUpdate("DROP TABLE IF EXISTS pending_deliveries");
    }

    // ---------------------------------------------------------------- sending

    /** Inserts a mail and its recipients; -1 when it reaches nobody. */
    static long insert(Connection conn, MailDraft draft) throws SQLException {
        if (!draft.toAll() && draft.recipients().isEmpty()) {
            return -1;
        }
        long now = now();
        long expires = draft.expiresAt() > now ? draft.expiresAt() : now + systemExpirySeconds;
        long id;
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO mail (kind, sender_name, sender_uuid, content, lc_amount, audience, audience_note,
                                  created_at, expires_at, extras)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            ps.setString(1, draft.kind().name());
            ps.setString(2, draft.senderName());
            if (draft.senderUuid() == null) {
                ps.setNull(3, Types.VARCHAR);
            } else {
                ps.setString(3, draft.senderUuid().toString());
            }
            ps.setString(4, draft.content().toJson());
            ps.setLong(5, draft.coins());
            ps.setString(6, draft.toAll() ? "all" : "players");
            ps.setString(7, draft.audienceNote());
            ps.setLong(8, now);
            ps.setLong(9, expires);
            ps.setString(10, MailExtras.toJson(draft.extras()));
            ps.executeUpdate();
        }
        // Not getGeneratedKeys: newer SQLite JDBC drivers (other mods may bring theirs, e.g. Ledger)
        // no longer implement it. The same connection sees its own last insert.
        try (Statement st = conn.createStatement(); ResultSet keys = st.executeQuery("SELECT last_insert_rowid()")) {
            if (!keys.next() || keys.getLong(1) <= 0) {
                throw new SQLException("No id for the new mail");
            }
            id = keys.getLong(1);
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO mail_items (mail_id, slot, item_nbt, count) VALUES (?, ?, ?, ?)")) {
            int slot = 0;
            for (MailAttachment item : draft.items()) {
                ps.setLong(1, id);
                ps.setInt(2, slot++);
                ps.setString(3, ItemStackSerializationUtil.toBase64(item.stack()));
                ps.setInt(4, item.count());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        if (draft.toAll()) {
            MailNotifier.markAll();
        } else {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR IGNORE INTO mail_status (mail_id, player_uuid) VALUES (?, ?)")) {
                for (UUID recipient : draft.recipients()) {
                    ps.setLong(1, id);
                    ps.setString(2, recipient.toString());
                    ps.addBatch();
                    MailNotifier.markChanged(recipient);
                }
                ps.executeBatch();
            }
        }
        return id;
    }

    /** An automatic mail for one delivery reason (auction results inside their transaction). */
    static void insertSystem(Connection conn, UUID player, String reason, @Nullable String itemNbt, int quantity,
                             long coins) throws SQLException {
        MailDraft.Builder builder = MailDraft.builder(MailReasons.kind(reason), MailReasons.content(reason))
                .sender(MailReasons.sender(reason), null)
                .coins(coins)
                .to(player);
        if (itemNbt != null) {
            ItemStack stack = ItemStackSerializationUtil.fromBase64(itemNbt);
            if (stack != null && !stack.isEmpty()) {
                builder.item(new MailAttachment(stack, Math.max(1, quantity)));
            }
        }
        insert(conn, builder.build());
    }

    // ---------------------------------------------------------------- reading

    static List<Mail> list(Connection conn, UUID player) throws SQLException {
        List<Mail> mails = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT m.*, s.read_at, s.claimed_at " + VISIBLE
                + " ORDER BY m.created_at DESC, m.id DESC")) {
            ps.setString(1, player.toString());
            ps.setLong(2, now());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    mails.add(readMail(rs, List.of()));
                }
            }
        }
        return withItems(conn, mails);
    }

    static Optional<Mail> get(Connection conn, UUID player, long mailId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT m.*, s.read_at, s.claimed_at " + VISIBLE
                + " AND m.id = ?")) {
            ps.setString(1, player.toString());
            ps.setLong(2, now());
            ps.setLong(3, mailId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Mail mail = readMail(rs, List.of());
                return Optional.of(withItems(conn, List.of(mail)).get(0));
            }
        }
    }

    static int countUnread(Connection conn, UUID player) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) " + VISIBLE + " AND s.read_at IS NULL")) {
            ps.setString(1, player.toString());
            ps.setLong(2, now());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    // ---------------------------------------------------------------- the player's actions

    static void markRead(Connection conn, UUID player, long mailId) throws SQLException {
        if (get(conn, player, mailId).isPresent()) {
            upsertStatus(conn, player, mailId, "read_at");
        }
    }

    /**
     * Marks a mail's items, coins and extras taken and pays the coins, in the caller's transaction. Empty
     * when the mail is gone, already claimed, or carries nothing. The caller hands out the items and extras.
     */
    static Optional<Mail> claim(Connection conn, UUID player, long mailId, CoinPayer payer) throws SQLException {
        Optional<Mail> mail = get(conn, player, mailId);
        if (mail.isEmpty() || !mail.get().hasUnclaimed()) {
            return Optional.empty();
        }
        upsertStatus(conn, player, mailId, "read_at");
        upsertStatus(conn, player, mailId, "claimed_at");
        if (mail.get().coins() > 0L) {
            payer.pay(conn, player, mail.get().coins(), mailId);
        }
        return mail;
    }

    /**
     * Hides a mail for this player; refused while it still holds items, coins or extras that can be claimed (an extra
     * that never can — its mod is gone, it names something deleted — doesn't keep the mail).
     */
    static boolean delete(Connection conn, UUID player, long mailId) throws SQLException {
        Optional<Mail> mail = get(conn, player, mailId);
        if (mail.isEmpty() || mail.get().hasClaimable(EconomyMail::permanentlyRefused)) {
            return false;
        }
        upsertStatus(conn, player, mailId, "deleted_at");
        return true;
    }

    /** Hides every read mail that holds nothing claimable any more; returns how many. */
    static int deleteRead(Connection conn, UUID player) throws SQLException {
        int deleted = 0;
        for (Mail mail : list(conn, player)) {
            if (mail.read() && !mail.hasClaimable(EconomyMail::permanentlyRefused)) {
                upsertStatus(conn, player, mail.id(), "deleted_at");
                deleted++;
            }
        }
        return deleted;
    }

    // ---------------------------------------------------------------- staff

    /** Removes a mail from everyone (what was claimed stays claimed). */
    static boolean recall(Connection conn, long mailId) throws SQLException {
        boolean everyone = false;
        List<UUID> players = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT audience FROM mail WHERE id = ?")) {
            ps.setLong(1, mailId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                everyone = "all".equals(rs.getString(1));
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT player_uuid FROM mail_status WHERE mail_id = ?")) {
            ps.setLong(1, mailId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    players.add(UUID.fromString(rs.getString(1)));
                }
            }
        }
        for (String table : new String[]{"mail_status", "mail_items"}) {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + table + " WHERE mail_id = ?")) {
                ps.setLong(1, mailId);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM mail WHERE id = ?")) {
            ps.setLong(1, mailId);
            ps.executeUpdate();
        }
        if (everyone) {
            MailNotifier.markAll();
        }
        players.forEach(MailNotifier::markChanged);
        return true;
    }

    /** Staff mail, newest first: one sender's, or everyone's ({@code sender} null). */
    static List<SentMail> sent(Connection conn, @Nullable UUID sender, int limit) throws SQLException {
        String sql = """
                SELECT m.*,
                       (SELECT COUNT(*) FROM mail_status s WHERE s.mail_id = m.id) AS recipients,
                       (SELECT COUNT(*) FROM mail_status s WHERE s.mail_id = m.id AND s.read_at IS NOT NULL) AS readers,
                       (SELECT COUNT(*) FROM mail_status s WHERE s.mail_id = m.id AND s.claimed_at IS NOT NULL) AS claimers
                FROM mail m
                WHERE m.kind = 'ADMIN'
                """ + (sender != null ? " AND m.sender_uuid = ?" : "") + " ORDER BY m.created_at DESC, m.id DESC LIMIT ?";
        List<SentMail> result = new ArrayList<>();
        List<Mail> forItems = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int i = 1;
            if (sender != null) {
                ps.setString(i++, sender.toString());
            }
            ps.setInt(i, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Mail mail = readMail(rs, List.of());
                    forItems.add(mail);
                    result.add(new SentMail(mail.id(), mail.kind(), mail.senderName(), mail.senderUuid(),
                            mail.content(), List.of(), mail.coins(), mail.createdAt(), mail.expiresAt(),
                            "all".equals(rs.getString("audience")), rs.getString("audience_note"),
                            rs.getInt("recipients"), rs.getInt("readers"), rs.getInt("claimers"), mail.extras()));
                }
            }
        }
        List<Mail> withItems = withItems(conn, forItems);
        for (int i = 0; i < result.size(); i++) {
            SentMail s = result.get(i);
            result.set(i, new SentMail(s.id(), s.kind(), s.senderName(), s.senderUuid(), s.content(),
                    withItems.get(i).items(), s.coins(), s.createdAt(), s.expiresAt(), s.toAll(), s.audienceNote(),
                    s.recipients(), s.read(), s.claimed(), s.extras()));
        }
        return result;
    }

    /** Deletes expired mail with its items and status; items nobody claimed are lost. */
    /** One recipient's coins in a mail that expired unclaimed (audit M1). */
    record ExpiredCoins(long mailId, String playerUuid, long coins) {
    }

    /**
     * The coins in expired mail addressed to named players that they never claimed (and didn't delete) — paid to
     * their wallets before the mail is deleted, instead of vanishing with it. Mail to all players is left out: its
     * coins were never anyone's in particular.
     */
    static java.util.List<ExpiredCoins> unclaimedExpiredCoins(Connection conn) throws SQLException {
        java.util.List<ExpiredCoins> out = new java.util.ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT m.id, s.player_uuid, m.lc_amount
                FROM mail m JOIN mail_status s ON s.mail_id = m.id
                WHERE m.expires_at < ? AND m.audience = 'players' AND m.lc_amount > 0
                  AND s.claimed_at IS NULL AND s.deleted_at IS NULL
                """)) {
            ps.setLong(1, now());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new ExpiredCoins(rs.getLong(1), rs.getString(2), rs.getLong(3)));
                }
            }
        }
        return out;
    }

    static void cleanExpired(Connection conn) throws SQLException {
        long now = now();
        for (String table : new String[]{"mail_status", "mail_items"}) {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + table
                    + " WHERE mail_id IN (SELECT id FROM mail WHERE expires_at < ?)")) {
                ps.setLong(1, now);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM mail WHERE expires_at < ?")) {
            ps.setLong(1, now);
            ps.executeUpdate();
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Pays a claimed mail's coins inside the claim's transaction. */
    @FunctionalInterface
    interface CoinPayer {
        void pay(Connection conn, UUID player, long coins, long mailId) throws SQLException;
    }

    private static void upsertStatus(Connection conn, UUID player, long mailId, String column) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO mail_status (mail_id, player_uuid, " + column
                + ") VALUES (?, ?, ?) ON CONFLICT(mail_id, player_uuid) DO UPDATE SET " + column
                + " = COALESCE(" + column + ", excluded." + column + ")")) {
            ps.setLong(1, mailId);
            ps.setString(2, player.toString());
            ps.setLong(3, now());
            ps.executeUpdate();
        }
        MailNotifier.markChanged(player);
    }

    private static Mail readMail(ResultSet rs, List<MailAttachment> items) throws SQLException {
        String senderUuid = rs.getString("sender_uuid");
        boolean read = hasColumn(rs, "read_at") && rs.getObject("read_at") != null;
        boolean claimed = hasColumn(rs, "claimed_at") && rs.getObject("claimed_at") != null;
        return new Mail(rs.getLong("id"), MailKind.of(rs.getString("kind")), rs.getString("sender_name"),
                senderUuid == null ? null : UUID.fromString(senderUuid), MailContent.fromJson(rs.getString("content")),
                items, rs.getLong("lc_amount"), rs.getLong("created_at"), rs.getLong("expires_at"), read, claimed,
                hasColumn(rs, "extras") ? MailExtras.fromJson(rs.getString("extras")) : List.of());
    }

    private static boolean hasColumn(ResultSet rs, String column) {
        try {
            rs.findColumn(column);
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    /** The same mails with their items filled in (one query for all of them). */
    private static List<Mail> withItems(Connection conn, List<Mail> mails) throws SQLException {
        if (mails.isEmpty()) {
            return mails;
        }
        Map<Long, List<MailAttachment>> items = new HashMap<>();
        String marks = String.join(",", java.util.Collections.nCopies(mails.size(), "?"));
        try (PreparedStatement ps = conn.prepareStatement("SELECT mail_id, item_nbt, count FROM mail_items WHERE mail_id IN ("
                + marks + ") ORDER BY mail_id, slot")) {
            for (int i = 0; i < mails.size(); i++) {
                ps.setLong(i + 1, mails.get(i).id());
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ItemStack stack = ItemStackSerializationUtil.fromBase64(rs.getString("item_nbt"));
                    if (stack != null && !stack.isEmpty()) {
                        items.computeIfAbsent(rs.getLong("mail_id"), k -> new ArrayList<>())
                                .add(new MailAttachment(stack, rs.getInt("count")));
                    }
                }
            }
        }
        List<Mail> result = new ArrayList<>(mails.size());
        for (Mail m : mails) {
            result.add(new Mail(m.id(), m.kind(), m.senderName(), m.senderUuid(), m.content(),
                    List.copyOf(items.getOrDefault(m.id(), List.of())), m.coins(), m.createdAt(), m.expiresAt(),
                    m.read(), m.claimed(), m.extras()));
        }
        return result;
    }

    private static long now() {
        return System.currentTimeMillis() / 1000L;
    }
}
