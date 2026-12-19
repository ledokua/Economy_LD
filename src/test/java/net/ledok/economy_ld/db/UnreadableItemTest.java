package net.ledok.economy_ld.db;

import net.ledok.economy_ld.mail.Mail;
import net.ledok.economy_ld.mail.MailAttachment;
import net.ledok.economy_ld.mail.MailContent;
import net.ledok.economy_ld.mail.MailDraft;
import net.ledok.economy_ld.mail.MailKind;
import net.ledok.economy_ld.util.ItemStackSerializationUtil;
import net.ledok.economy_ld.util.ServerRegistryAccess;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Items that can't be read — their mod was removed, or the row is corrupt — block that one mail or auction, never
 * the rest, and never let its coins move without the item (audit L5).
 */
class UnreadableItemTest {
    private static RegistryAccess registries;
    private static String diamond;
    private static String removedMod;
    private static final String CORRUPT = "bm90IGFuIGl0ZW0=";

    @TempDir
    Path dir;
    private Path file;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID player = UUID.randomUUID();
    private final UUID seller = UUID.randomUUID();
    private final UUID bidder = UUID.randomUUID();

    @BeforeAll
    static void bootstrap() throws IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        ServerRegistryAccess.set(registries);
        diamond = ItemStackSerializationUtil.toBase64(new ItemStack(Items.DIAMOND), registries);
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "removedmod:gizmo");
        tag.putInt("count", 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, out);
        removedMod = Base64.getEncoder().encodeToString(out.toByteArray());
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

    private long count(String sql, Object... args) throws SQLException {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    /** A mail to the player with {@code coins} and one diamond, whose stored item is then replaced by {@code stored}. */
    private long mail(long coins, String stored) throws SQLException {
        long id = db.sendMail(MailDraft.builder(MailKind.ADMIN, MailContent.translated("t", null, List.of()))
                .sender("Staff", null)
                .coins(coins)
                .item(new MailAttachment(new ItemStack(Items.DIAMOND), 3))
                .to(player)
                .build()).join();
        raw("UPDATE mail_items SET item_nbt = ? WHERE mail_id = ?", stored, id);
        return id;
    }

    private Mail find(long id) {
        return db.listMail(player).join().stream().filter(m -> m.id() == id).findFirst().orElseThrow();
    }

    @Test
    void unreadableMailItemsBlockOnlyTheirOwnMail() throws SQLException {
        long good = mail(100, diamond);
        long removed = mail(200, removedMod);
        long corrupt = mail(50, CORRUPT);

        // The whole mailbox still lists; the bad items are left out of their mails.
        List<Mail> mails = db.listMail(player).join();
        assertEquals(3, mails.size());
        assertEquals(1, find(good).items().size());
        assertTrue(find(removed).items().isEmpty());
        assertTrue(find(corrupt).items().isEmpty());

        assertTrue(db.claimMail(player, good).join().isPresent());
        assertEquals(100L, db.peekBalance(player).join());

        // Coins stay with the item that can't be handed out; nothing is marked claimed.
        assertTrue(db.claimMail(player, removed).join().isEmpty());
        assertTrue(db.claimMail(player, corrupt).join().isEmpty());
        assertEquals(100L, db.peekBalance(player).join());
        assertFalse(find(removed).claimed());
        assertFalse(find(corrupt).claimed());
        assertEquals(1L, count("SELECT COUNT(*) FROM transactions WHERE type = 'MAIL_CLAIM'"));
    }

    @Test
    void aMailBecomesClaimableWhenItsItemIsReadableAgain() throws SQLException {
        long id = mail(200, removedMod);
        assertTrue(db.claimMail(player, id).join().isEmpty());

        raw("UPDATE mail_items SET item_nbt = ? WHERE mail_id = ?", diamond, id);
        assertTrue(db.claimMail(player, id).join().isPresent());
        assertEquals(200L, db.peekBalance(player).join());
    }

    private UUID auction(String itemNbt, UUID bidderUuid, long bid) throws SQLException {
        UUID id = UUID.randomUUID();
        long past = System.currentTimeMillis() / 1000L - 60;
        raw("""
                INSERT INTO auctions (id, seller_uuid, item_nbt, quantity, start_price, buyout_price, current_bid,
                                      bidder_uuid, expires_at, status)
                VALUES (?, ?, ?, 2, 10, NULL, ?, ?, ?, 'ACTIVE')
                """, id.toString(), seller.toString(), itemNbt, bid, bidderUuid == null ? null : bidderUuid.toString(), past);
        return id;
    }

    private String status(UUID auction) throws SQLException {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement("SELECT status FROM auctions WHERE id = ?")) {
            ps.setString(1, auction.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    @Test
    void unreadableAuctionsAreLeftWhileTheRestSettle() throws SQLException {
        UUID returned = auction(diamond, null, 0);
        UUID sold = auction(diamond, bidder, 500);
        UUID removedSold = auction(removedMod, bidder, 700);
        UUID corrupt = auction(CORRUPT, null, 0);

        List<UUID> affected = db.processExpiredAuctions(10, registries).join();

        assertEquals("EXPIRED", status(returned));
        assertEquals("SOLD", status(sold));
        assertEquals("ACTIVE", status(removedSold), "not settled: its item can't be delivered");
        assertEquals("ACTIVE", status(corrupt));
        assertTrue(affected.contains(seller) && affected.contains(bidder));
        // The item back, the item won, and one payout of 450 (500 less 10%) — nothing for the 700 sale.
        assertEquals(1L, count("SELECT COUNT(*) FROM transactions WHERE type = 'AUCTION_SOLD'"));
        assertEquals(450L, count("SELECT COALESCE(SUM(lc_amount), 0) FROM mail"));
        assertEquals(3L, count("SELECT COUNT(*) FROM mail"));
        assertEquals(2L, count("SELECT COUNT(*) FROM mail_items"));

        // The next pass leaves them as they are, too.
        db.processExpiredAuctions(10, registries).join();
        assertEquals("ACTIVE", status(removedSold));
        assertEquals(3L, count("SELECT COUNT(*) FROM mail"));
    }

    @Test
    void manyUnreadableAuctionsDontStopThePass() throws SQLException {
        for (int i = 0; i < 120; i++) {
            auction(i % 2 == 0 ? CORRUPT : removedMod, null, 0);
        }
        UUID good = auction(diamond, null, 0);

        db.processExpiredAuctions(0, registries).join();

        assertEquals("EXPIRED", status(good));
        assertEquals(120L, count("SELECT COUNT(*) FROM auctions WHERE status = 'ACTIVE'"));
        assertEquals(1L, count("SELECT COUNT(*) FROM mail"));
    }

    @Test
    void theMarketListSkipsUnreadableAuctions() throws SQLException {
        long future = System.currentTimeMillis() / 1000L + 3600;
        for (String item : new String[]{diamond, removedMod, CORRUPT}) {
            raw("""
                    INSERT INTO auctions (id, seller_uuid, item_nbt, quantity, start_price, current_bid, expires_at, status)
                    VALUES (?, ?, ?, 1, 10, 10, ?, 'ACTIVE')
                    """, UUID.randomUUID().toString(), seller.toString(), item, future);
        }
        assertEquals(1, db.getActiveAuctions(registries).join().size());
    }
}
