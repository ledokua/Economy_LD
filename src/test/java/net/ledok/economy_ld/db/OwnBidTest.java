package net.ledok.economy_ld.db;

import net.ledok.economy_ld.auction.AuctionBuyoutResult;
import net.ledok.economy_ld.util.ServerRegistryAccess;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The high bidder's own held bid counts toward their next bid or buyout: it comes back in the same step. */
class OwnBidTest {
    private static RegistryAccess registries;
    @TempDir
    Path dir;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID seller = UUID.randomUUID();
    private final UUID bidder = UUID.randomUUID();
    private UUID auction;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        ServerRegistryAccess.set(registries);
    }

    @BeforeEach
    void open() {
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(dir.resolve("t.db"), executor);
        db.initialize().join();
        db.addBalance(bidder, "Bidder", 150).join();
        db.placeAuction(seller, "Seller", new ItemStack(Items.DIAMOND), 1, 10, 140L,
                System.currentTimeMillis() / 1000L + 3_600, 0, 10, registries).join();
        auction = db.getActiveAuctions(registries).join().get(0).id();
        assertTrue(db.placeBid(auction, bidder, "Bidder", 100, 0, 0, true).join().placed());
        assertEquals(50L, db.peekBalance(bidder).join());
    }

    @AfterEach
    void close() {
        db.shutdown().join();
        executor.shutdownNow();
    }

    @Test
    void raisingYourOwnBidNeedsOnlyTheDifference() {
        assertTrue(db.placeBid(auction, bidder, "Bidder", 120, 0, 0, true).join().placed());
        assertEquals(30L, db.peekBalance(bidder).join());
    }

    @Test
    void raisingBeyondWalletAndHeldBidIsRefused() {
        assertFalse(db.placeBid(auction, bidder, "Bidder", 151, 0, 0, false).join().placed());
        assertEquals(50L, db.peekBalance(bidder).join());
    }

    @Test
    void buyingOutYourOwnBidNeedsOnlyTheDifference() {
        assertEquals(AuctionBuyoutResult.Outcome.BOUGHT, db.buyout(auction, bidder, "Bidder", 0).join().outcome());
        assertEquals(10L, db.peekBalance(bidder).join());
    }
}
