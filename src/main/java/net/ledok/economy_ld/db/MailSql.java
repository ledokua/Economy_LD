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
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.util.ItemStackSerializationUtil;
import net.ledok.economy_ld.util.ServerRegistryAccess;
import net.minecraft.core.HolderLookup;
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

    /**
     * A player's visible mail: their own status rows plus mail to all players, unexpired and not deleted by them.
     * The candidate ids come from two indexed lookups (mail_status by player, mail by audience and expiry) instead of
     * a walk over every unexpired mail on the server with the player filter in the join (audit L13). Bind with
     * {@link #bindVisible}: player, now, player, now.
     */
    private static final String VISIBLE = """
            FROM (SELECT mail_id AS id FROM mail_status WHERE player_uuid = ?
                  UNION
                  SELECT id FROM mail WHERE audience = 'all' AND expires_at >= ?) v
            JOIN mail m ON m.id = v.id
            LEFT JOIN mail_status s ON s.mail_id = m.id AND s.player_uuid = ?
            WHERE m.expires_at >= ?
              AND s.deleted_at IS NULL
            """;

    /** Binds {@link #VISIBLE}'s parameters from index 1; returns the next free index. */
    private static int bindVisible(PreparedStatement ps, UUID player) throws SQLException {
        long now = now();
        ps.setString(1, player.toString());
        ps.setLong(2, now);
        ps.setString(3, player.toString());
        ps.setLong(4, now);
        return 5;
    }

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
        // Mail to all players, for the inbox queries (audit L13).
        statement.executeUpdate("CREATE INDEX IF NOT EXISTS mail_audience_expires ON mail (audience, expires_at)");
        // Items of mail that expired unclaimed, kept so staff can mail them back (/eco expired, audit M1). The item
        // is stored as it was (base64), so even an item whose mod is gone survives until that mod returns.
        statement.executeUpdate("""
                CREATE TABLE IF NOT EXISTS expired_mail_items (
                    id           INTEGER PRIMARY KEY AUTOINCREMENT,
                    mail_id      INTEGER NOT NULL,
                    player_uuid  VARCHAR(36) NOT NULL,
                    mail_kind    VARCHAR(16) NOT NULL,
                    mail_content TEXT NOT NULL,
                    slot         INT NOT NULL,
                    item_nbt     TEXT NOT NULL,
                    count        INT NOT NULL,
                    expired_at   BIGINT NOT NULL,
                    restored_at  BIGINT
                )
                """);
        statement.executeUpdate("CREATE INDEX IF NOT EXISTS expired_mail_items_player ON expired_mail_items (player_uuid, restored_at)");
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

    /**
     * An automatic mail for one delivery reason (auction results inside their transaction). Throws
     * {@link UnreadableItemException} when {@code itemNbt} can't be read, so the caller's transaction rolls back
     * instead of settling without the item (audit L5).
     */
    static void insertSystem(Connection conn, UUID player, String reason, @Nullable String itemNbt, int quantity,
                             long coins) throws SQLException {
        ItemStack stack = null;
        if (itemNbt != null && !itemNbt.isBlank()) {
            stack = decodeStored(itemNbt, ServerRegistryAccess.require(), "item for " + reason + " to " + player);
            if (stack == null) {
                throw new UnreadableItemException("Stored item can't be read (" + reason + " to " + player + ")");
            }
        }
        insertSystemDecoded(conn, player, reason, stack, quantity, coins);
    }

    /** As {@link #insertSystem(Connection, UUID, String, String, int, long)}, with the item already decoded (or null). */
    static void insertSystemDecoded(Connection conn, UUID player, String reason, @Nullable ItemStack stack, int quantity,
                                    long coins) throws SQLException {
        MailDraft.Builder builder = MailDraft.builder(MailReasons.kind(reason), MailReasons.content(reason))
                .sender(MailReasons.sender(reason), null)
                .coins(coins)
                .to(player);
        if (stack != null && !stack.isEmpty()) {
            builder.item(new MailAttachment(stack, Math.max(1, quantity)));
        }
        insert(conn, builder.build());
    }

    // ---------------------------------------------------------------- unreadable stored items (audit L5)

    /** A stored item that decodes to nothing (its mod was removed) or fails to decode. */
    static final class UnreadableItemException extends SQLException {
        UnreadableItemException(String message) {
            super(message);
        }
    }

    /** Rows already warned about, so a mailbox refresh or the expiry pass doesn't repeat the same line. */
    private static final java.util.Set<String> WARNED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Logs a warning about one stored row, once per row while the server runs. */
    static void warnOnce(String key, String message, @Nullable Throwable error) {
        if (WARNED.size() < 10_000 && WARNED.add(key)) {
            if (error != null) {
                EconomyLdMod.LOGGER.warn("{} — left in place", message, error);
            } else {
                EconomyLdMod.LOGGER.warn("{} — left in place", message);
            }
        }
    }

    /**
     * Decodes a stored, non-blank item; null when it can't be read: it decodes to nothing (an item whose mod was
     * removed) or throws (a corrupt row). Logged once per {@code row}.
     */
    static @Nullable ItemStack decodeStored(String encoded, HolderLookup.Provider registries, String row) {
        if (encoded != null && UNREADABLE.contains(encoded)) {
            return null;
        }
        try {
            ItemStack stack = ItemStackSerializationUtil.fromBase64(encoded, registries);
            if (stack != null && !stack.isEmpty()) {
                return stack;
            }
            warnOnce(row, "Economy_LD: " + row + " holds an item that no longer exists (removed mod?)", null);
        } catch (RuntimeException e) {
            warnOnce(row, "Economy_LD: " + row + " holds an item that can't be decoded", e);
        }
        if (encoded != null && UNREADABLE.size() < 10_000) {
            UNREADABLE.add(encoded);
        }
        return null;
    }

    /**
     * Stored items already found unreadable while this server runs: not decoded again, so rows left in place don't
     * make the game log "Tried to load invalid item" on every expiry pass or market refresh.
     */
    private static final java.util.Set<String> UNREADABLE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Forgets unreadable items and logged rows: a new server (another world, other data packs) reads afresh. */
    static void resetUnreadable() {
        UNREADABLE.clear();
        WARNED.clear();
    }

    // ---------------------------------------------------------------- reading

    static List<Mail> list(Connection conn, UUID player) throws SQLException {
        List<Mail> mails = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT m.*, s.read_at, s.claimed_at " + VISIBLE
                + " ORDER BY m.created_at DESC, m.id DESC")) {
            bindVisible(ps, player);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Mail mail = readMailOrSkip(rs);
                    if (mail != null) {
                        mails.add(mail);
                    }
                }
            }
        }
        return withItems(conn, mails);
    }

    static Optional<Mail> get(Connection conn, UUID player, long mailId) throws SQLException {
        return get(conn, player, mailId, new java.util.HashSet<>());
    }

    /** As {@link #get(Connection, UUID, long)}; adds the id to {@code unreadable} when one of its items can't be read. */
    private static Optional<Mail> get(Connection conn, UUID player, long mailId, java.util.Set<Long> unreadable)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT m.*, s.read_at, s.claimed_at " + VISIBLE
                + " AND m.id = ?")) {
            ps.setLong(bindVisible(ps, player), mailId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Mail mail = readMailOrSkip(rs);
                return mail == null ? Optional.empty() : Optional.of(withItems(conn, List.of(mail), unreadable).get(0));
            }
        }
    }

    static int countUnread(Connection conn, UUID player) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) " + VISIBLE + " AND s.read_at IS NULL")) {
            bindVisible(ps, player);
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
     * when the mail is gone, already claimed, carries nothing, or holds an item that can't be read (then nothing is
     * marked or paid). The caller hands out the items and extras.
     */
    static Optional<Mail> claim(Connection conn, UUID player, long mailId, CoinPayer payer) throws SQLException {
        java.util.Set<Long> unreadable = new java.util.HashSet<>();
        Optional<Mail> mail = get(conn, player, mailId, unreadable);
        if (mail.isEmpty() || !mail.get().hasUnclaimed()) {
            return Optional.empty();
        }
        if (unreadable.contains(mailId)) {
            // An item can't be handed out (its mod is gone, or the row is corrupt): the mail stays unclaimed, coins
            // included, so the items and coins move together if the item becomes readable again (audit L5).
            warnOnce("claim mail #" + mailId + " " + player, "Economy_LD: mail #" + mailId + " can't be claimed by "
                    + player + ": it holds an item that can't be read", null);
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

    /**
     * Copies the items of expired mail that named players never claimed into {@code expired_mail_items} and logs
     * each mail, before {@link #cleanExpired} deletes it (audit M1, LeDok 2026-12-24: delete, but keep a record to
     * restore from). Mail to all players is left out, as for the coins. Returns how many item stacks were kept.
     */
    static int keepExpiredItems(Connection conn) throws SQLException {
        long now = now();
        String where = """
                FROM mail m JOIN mail_status s ON s.mail_id = m.id JOIN mail_items i ON i.mail_id = m.id
                WHERE m.expires_at < ? AND m.audience = 'players' AND s.claimed_at IS NULL AND s.deleted_at IS NULL
                """;
        try (PreparedStatement ps = conn.prepareStatement("SELECT m.id, s.player_uuid, COUNT(*), SUM(i.count), "
                + "(SELECT username FROM wallets w WHERE w.uuid = s.player_uuid) " + where
                + " GROUP BY m.id, s.player_uuid")) {
            ps.setLong(1, now);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(5);
                    EconomyLdMod.LOGGER.info("Economy_LD: mail #{} to {} ({}) expired with {} unclaimed item stack(s), "
                                    + "{} item(s) in all; deleted, kept in expired_mail_items (/eco expired {} restore)",
                            rs.getLong(1), name == null ? "?" : name, rs.getString(2), rs.getInt(3), rs.getLong(4),
                            name == null ? rs.getString(2) : name);
                }
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO expired_mail_items (mail_id, player_uuid, mail_kind, mail_content, slot, item_nbt, count,
                                                expired_at)
                SELECT m.id, s.player_uuid, m.kind, m.content, i.slot, i.item_nbt, i.count, m.expires_at
                """ + where)) {
            ps.setLong(1, now);
            return ps.executeUpdate();
        }
    }

    /**
     * Keeps the stock of a deleted shop listing whose item can't be read, as one row with its full count and a negative
     * {@code mail_id} (it never was a mail). {@link #restoreExpiredItems} mails it once the item reads again.
     */
    static void keepShopStock(Connection conn, UUID owner, String itemNbt, long stock) throws SQLException {
        int count = (int) Math.min(Integer.MAX_VALUE, stock);
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO expired_mail_items (mail_id, player_uuid, mail_kind, mail_content, slot, item_nbt, count, expired_at)
                VALUES ((SELECT MIN(0, COALESCE(MIN(mail_id), 0)) - 1 FROM expired_mail_items), ?, 'SHOP_STOCK', '{}', 0, ?, ?, ?)
                """)) {
            ps.setString(1, owner.toString());
            ps.setString(2, itemNbt);
            ps.setInt(3, count);
            ps.setLong(4, now());
            ps.executeUpdate();
        }
        EconomyLdMod.LOGGER.warn("Economy_LD: a removed shop listing of {} held {} of an item that can't be read; kept in "
                + "expired_mail_items (/eco expired <player> restore, once its mod is back)", owner, count);
    }

    /** One kept item of expired mail (audit M1); {@code itemNbt} as stored (base64). */
    public record ExpiredItem(long id, long mailId, String mailKind, String mailContent, String itemNbt, int count,
                              long expiredAt, @Nullable Long restoredAt) {
    }

    /** A player's kept items, newest first; restored ones only when asked. */
    static List<ExpiredItem> listExpiredItems(Connection conn, UUID player, boolean includeRestored, int limit)
            throws SQLException {
        List<ExpiredItem> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT id, mail_id, mail_kind, mail_content, item_nbt, count, "
                + "expired_at, restored_at FROM expired_mail_items WHERE player_uuid = ?"
                + (includeRestored ? "" : " AND restored_at IS NULL") + " ORDER BY expired_at DESC, id DESC LIMIT ?")) {
            ps.setString(1, player.toString());
            ps.setInt(2, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long restored = rs.getLong(8);
                    out.add(new ExpiredItem(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getInt(6), rs.getLong(7), rs.wasNull() ? null : restored));
                }
            }
        }
        return out;
    }

    /**
     * Mails a player's kept items back, one new system mail per expired mail (so each fits the item limit it had), with
     * the items copied as stored, and marks them restored. Inside the caller's transaction. Returns the stacks sent.
     */
    static int restoreExpiredItems(Connection conn, UUID player) throws SQLException {
        record Kept(long rowId, String itemNbt, int count) {
        }
        Map<Long, List<Kept>> byMail = new java.util.LinkedHashMap<>(); // expired mail id -> its kept items
        try (PreparedStatement ps = conn.prepareStatement("SELECT id, mail_id, item_nbt, count FROM expired_mail_items "
                + "WHERE player_uuid = ? AND restored_at IS NULL ORDER BY mail_id, slot, id")) {
            ps.setString(1, player.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    byMail.computeIfAbsent(rs.getLong(2), k -> new ArrayList<>())
                            .add(new Kept(rs.getLong(1), rs.getString(3), rs.getInt(4)));
                }
            }
        }
        if (byMail.isEmpty()) {
            return 0;
        }
        long now = now();
        String reason = "MAIL_RESTORED";
        int sent = 0;
        List<Map.Entry<Long, List<Kept>>> mails = new ArrayList<>();
        for (Map.Entry<Long, List<Kept>> entry : byMail.entrySet()) {
            if (entry.getKey() >= 0) {
                mails.add(entry);
                continue;
            }
            // Shop stock: one row can hold more than an inventory, so it is cut into mails that can be claimed.
            for (Kept kept : entry.getValue()) {
                ItemStack stack = decodeStored(kept.itemNbt(), ServerRegistryAccess.require(), "kept shop stock " + kept.rowId());
                if (stack == null) {
                    continue; // its mod is still missing: stays kept
                }
                int perMail = 36 * Math.max(1, stack.getMaxStackSize());
                for (int left = kept.count(); left > 0; left -= perMail) {
                    mails.add(Map.entry(entry.getKey(), List.of(new Kept(kept.rowId(), kept.itemNbt(), Math.min(left, perMail)))));
                }
            }
        }
        for (Map.Entry<Long, List<Kept>> entry : mails) {
            long id;
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO mail (kind, sender_name, sender_uuid, content, lc_amount, audience, audience_note,
                                      created_at, expires_at, extras)
                    VALUES (?, ?, NULL, ?, 0, 'players', '', ?, ?, ?)
                    """)) {
                ps.setString(1, MailReasons.kind(reason).name());
                ps.setString(2, MailReasons.sender(reason));
                ps.setString(3, MailReasons.content(reason).toJson());
                ps.setLong(4, now);
                ps.setLong(5, now + systemExpirySeconds);
                ps.setString(6, MailExtras.toJson(List.of()));
                ps.executeUpdate();
            }
            try (Statement st = conn.createStatement(); ResultSet keys = st.executeQuery("SELECT last_insert_rowid()")) {
                if (!keys.next() || keys.getLong(1) <= 0) {
                    throw new SQLException("No id for the restored mail");
                }
                id = keys.getLong(1);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO mail_items (mail_id, slot, item_nbt, count) VALUES (?, ?, ?, ?)")) {
                int slot = 0;
                for (Kept item : entry.getValue()) {
                    ps.setLong(1, id);
                    ps.setInt(2, slot++);
                    ps.setString(3, item.itemNbt());
                    ps.setInt(4, item.count());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR IGNORE INTO mail_status (mail_id, player_uuid) VALUES (?, ?)")) {
                ps.setLong(1, id);
                ps.setString(2, player.toString());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE expired_mail_items SET restored_at = ? WHERE id = ?")) {
                for (Kept item : entry.getValue()) {
                    ps.setLong(1, now);
                    ps.setLong(2, item.rowId());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            sent += entry.getValue().size();
            EconomyLdMod.LOGGER.info("Economy_LD: restored {} item stack(s) of expired mail #{} to {} as mail #{}",
                    entry.getValue().size(), entry.getKey(), player, id);
        }
        if (sent > 0) {
            MailNotifier.markChanged(player);
        }
        return sent;
    }

    /** Deletes expired mail with its items and status; run {@link #keepExpiredItems} first. */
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

    /** {@link #readMail} for one row of a player's mailbox; null (logged once) when the row can't be read. */
    private static @Nullable Mail readMailOrSkip(ResultSet rs) throws SQLException {
        try {
            return readMail(rs, List.of());
        } catch (RuntimeException e) {
            warnOnce("mail row " + rs.getLong("id"), "Economy_LD: mail #" + rs.getLong("id") + " can't be read", e);
            return null;
        }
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
        return withItems(conn, mails, new java.util.HashSet<>());
    }

    /**
     * As {@link #withItems(Connection, List)}; the ids of mails holding an item that can't be read are added to
     * {@code unreadable} (audit L5). Such an item is left out of the mail as shown, logged once, and blocks the claim;
     * one bad row never breaks the rest of the mailbox.
     */
    private static List<Mail> withItems(Connection conn, List<Mail> mails, java.util.Set<Long> unreadable)
            throws SQLException {
        if (mails.isEmpty()) {
            return mails;
        }
        HolderLookup.Provider registries = null;
        Map<Long, List<MailAttachment>> items = new HashMap<>();
        String marks = String.join(",", java.util.Collections.nCopies(mails.size(), "?"));
        try (PreparedStatement ps = conn.prepareStatement("SELECT mail_id, slot, item_nbt, count FROM mail_items WHERE mail_id IN ("
                + marks + ") ORDER BY mail_id, slot")) {
            for (int i = 0; i < mails.size(); i++) {
                ps.setLong(i + 1, mails.get(i).id());
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long mailId = rs.getLong("mail_id");
                    String encoded = rs.getString("item_nbt");
                    if (encoded == null || encoded.isBlank()) {
                        continue;
                    }
                    if (registries == null) {
                        registries = ServerRegistryAccess.require();
                    }
                    ItemStack stack = decodeStored(encoded, registries, "mail #" + mailId + " slot " + rs.getInt("slot"));
                    if (stack == null) {
                        unreadable.add(mailId);
                        continue;
                    }
                    items.computeIfAbsent(mailId, k -> new ArrayList<>()).add(new MailAttachment(stack, rs.getInt("count")));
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
