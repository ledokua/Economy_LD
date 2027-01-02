package net.ledok.economy_ld.db;

import net.ledok.economy_ld.shop.ShopListing;
import net.ledok.economy_ld.util.ItemStackSerializationUtil;
import net.ledok.economy_ld.util.ServerRegistryAccess;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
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
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Shop listings whose item can't be read: the shop keeps working, and their stock is never deleted without a trace. */
class UnreadableStockTest {
    private static final String CORRUPT = "bm90IGFuIGl0ZW0=";
    private static String removedMod;
    @TempDir
    Path dir;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID shop = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID buyer = UUID.randomUUID();

    @BeforeAll
    static void bootstrap() throws IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ServerRegistryAccess.set(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "removedmod:gizmo");
        tag.putInt("count", 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, out);
        removedMod = Base64.getEncoder().encodeToString(out.toByteArray());
    }

    @BeforeEach
    void open() {
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(dir.resolve("t.db"), executor);
        db.initialize().join();
        db.upsertShop(shop, owner, false, ResourceLocation.withDefaultNamespace("overworld"), BlockPos.ZERO).join();
        db.addBalance(buyer, "Buyer", 1_000).join();
    }

    @AfterEach
    void close() {
        db.shutdown().join();
        executor.shutdownNow();
    }

    private UUID listing(String itemNbt, Long stock) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection conn = db.connection(); PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO shop_listings (id, shop_id, item_nbt, price_buy, per_op, stock) VALUES (?, ?, ?, 10, 1, ?)")) {
            ps.setString(1, id.toString());
            ps.setString(2, shop.toString());
            ps.setString(3, itemNbt);
            ps.setObject(4, stock);
            ps.executeUpdate();
        }
        return id;
    }

    private static String diamond() {
        return ItemStackSerializationUtil.toBase64(new ItemStack(Items.DIAMOND));
    }

    @Test
    void aCorruptListingDoesNotLockTheShop() throws SQLException {
        listing(diamond(), 5L);
        listing(CORRUPT, 5L);
        List<ShopListing> listings = db.getListings(shop).join();
        assertEquals(2, listings.size());
        assertEquals(1, listings.stream().filter(l -> l.itemStack().is(Items.DIAMOND)).count());
    }

    @Test
    void breakingTheShopKeepsUnreadableStockForARestore() throws SQLException {
        listing(removedMod, 7L);
        listing(CORRUPT, 3L);
        listing(diamond(), 5L);
        db.deleteShop(shop).join();
        List<MailSql.ExpiredItem> kept = db.listExpiredMailItems(owner, false, 20).join();
        assertEquals(List.of(3, 7), kept.stream().map(MailSql.ExpiredItem::count).sorted().toList());
        assertTrue(kept.stream().anyMatch(k -> k.itemNbt().equals(removedMod)));
    }

    @Test
    void removingTheListingKeepsUnreadableStockForARestore() throws SQLException {
        UUID id = listing(removedMod, 7L);
        db.removeListingReturningStock(shop, id).join();
        List<MailSql.ExpiredItem> kept = db.listExpiredMailItems(owner, false, 20).join();
        assertEquals(1, kept.size());
        assertEquals(7, kept.get(0).count());
    }

    @Test
    void keptStockStaysUntilItsModIsBackAndThenComesInClaimableMails() throws SQLException {
        UUID id = listing(removedMod, 7L);
        db.removeListingReturningStock(shop, id).join();
        assertEquals(0, db.restoreExpiredMailItems(owner).join(), "still unreadable: stays kept");
        assertEquals(1, db.listExpiredMailItems(owner, false, 20).join().size());
        // The mod is back: the same row now holds an item that reads. 40 stacks need two mails of at most 36 slots.
        try (Connection conn = db.connection(); PreparedStatement ps = conn.prepareStatement(
                "UPDATE expired_mail_items SET item_nbt = ?, count = ?")) {
            ps.setString(1, diamond());
            ps.setInt(2, 40 * 64);
            ps.executeUpdate();
        }
        db.restoreExpiredMailItems(owner).join();
        var mails = db.listMail(owner).join();
        assertEquals(2, mails.size());
        assertEquals(40 * 64, mails.stream().flatMap(m -> m.items().stream()).mapToInt(i -> i.count()).sum());
        assertTrue(mails.stream().allMatch(m -> m.items().stream().mapToInt(i -> i.count()).sum() <= 36 * 64));
        assertTrue(db.listExpiredMailItems(owner, false, 20).join().isEmpty());
    }

    @Test
    void anUnreadableItemCantBeBoughtOrTaken() throws SQLException {
        UUID id = listing(removedMod, 7L);
        assertFalse(db.buyItem(id, buyer, "Buyer", 1, 1, 10).join());
        assertEquals(1_000L, db.peekBalance(buyer).join());
        assertFalse(db.takeStock(shop, id, 7).join());
        assertEquals(7L, db.getListings(shop).join().get(0).stock());
    }

    @Test
    void aPlayerShopListingWithoutAStockNumberSellsNothing() throws SQLException {
        UUID id = listing(diamond(), null);
        assertFalse(db.buyItem(id, buyer, "Buyer", 1, 1, 10).join());
        assertEquals(1_000L, db.peekBalance(buyer).join());
    }
}
