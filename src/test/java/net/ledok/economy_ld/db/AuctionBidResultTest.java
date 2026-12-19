package net.ledok.economy_ld.db;

import net.ledok.economy_ld.auction.AuctionBidResult;
import net.ledok.economy_ld.auction.AuctionBuyoutResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit L11: bid and buyout results come from their own transaction, and a bid at or above the buy-now price is
 * settled as a buyout instead of hiding BUY NOW.
 */
class AuctionBidResultTest {
    private static final long NO_SNIPE = 0L;

    @TempDir
    Path dir;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID seller = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void open() {
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(dir.resolve("economy_ld.db"), executor);
        db.initialize().join();
        db.addBalance(alice, "Alice", 1_000L).join();
        db.addBalance(bob, "Bob", 1_000L).join();
    }

    @AfterEach
    void close() {
        executor.shutdownNow();
    }

    /** No stored item ({@code item_nbt} blank): decoding one needs the game's registries, which tests don't load. */
    private UUID auction(long startPrice, Long buyoutPrice, long currentBid, UUID bidder) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection conn = db.connection();
             PreparedStatement ps = conn.prepareStatement("""
                     INSERT INTO auctions (id, seller_uuid, item_nbt, quantity, start_price, buyout_price, current_bid,
                                           bidder_uuid, expires_at, status)
                     VALUES (?, ?, '', 1, ?, ?, ?, ?, ?, 'ACTIVE')
                     """)) {
            ps.setString(1, id.toString());
            ps.setString(2, seller.toString());
            ps.setLong(3, startPrice);
            ps.setObject(4, buyoutPrice);
            ps.setLong(5, currentBid);
            ps.setString(6, bidder == null ? null : bidder.toString());
            ps.setLong(7, System.currentTimeMillis() / 1000L + 3600L);
            ps.executeUpdate();
        }
        return id;
    }

    private long currentBid(UUID auction) throws SQLException {
        try (Connection conn = db.connection();
             PreparedStatement ps = conn.prepareStatement("SELECT current_bid FROM auctions WHERE id = ?")) {
            ps.setString(1, auction.toString());
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getLong(1);
            }
        }
    }

    private AuctionBidResult bid(UUID auction, UUID bidder, long amount, boolean settleAtBuyout) {
        return db.placeBid(auction, bidder, bidder.equals(alice) ? "Alice" : "Bob", amount,
                NO_SNIPE, NO_SNIPE, settleAtBuyout).join();
    }

    @Test
    void theFirstBidRefundsNobody() throws SQLException {
        UUID auction = auction(10L, null, 10L, null);

        AuctionBidResult result = bid(auction, alice, 50L, true);

        assertEquals(AuctionBidResult.Outcome.PLACED, result.outcome());
        assertNull(result.previousBidder());
        assertEquals(0L, result.refunded());
        assertEquals(950L, db.getBalance(alice, "Alice").join());
    }

    @Test
    void anOutbidReportsWhoWasRefundedAndHowMuch() throws SQLException {
        UUID auction = auction(10L, null, 10L, null);
        bid(auction, alice, 50L, true);

        AuctionBidResult result = bid(auction, bob, 80L, true);

        assertEquals(AuctionBidResult.Outcome.PLACED, result.outcome());
        assertEquals(alice, result.previousBidder());
        assertEquals(50L, result.refunded());
        assertEquals(1_000L, db.getBalance(alice, "Alice").join());
        assertEquals(920L, db.getBalance(bob, "Bob").join());
        assertEquals(80L, currentBid(auction));
    }

    @Test
    void aRejectedBidReportsNoRefund() throws SQLException {
        UUID auction = auction(10L, null, 10L, null);
        bid(auction, alice, 50L, true);

        AuctionBidResult result = bid(auction, bob, 40L, true);

        assertEquals(AuctionBidResult.Outcome.REJECTED, result.outcome());
        assertNull(result.previousBidder());
        assertEquals(1_000L, db.getBalance(bob, "Bob").join());
    }

    @Test
    void aBidAtOrAboveTheBuyoutChangesNothingAndAsksForABuyout() throws SQLException {
        UUID auction = auction(10L, 200L, 10L, null);
        bid(auction, alice, 50L, true);

        for (long amount : new long[] { 200L, 500L }) {
            AuctionBidResult result = bid(auction, bob, amount, true);
            assertEquals(AuctionBidResult.Outcome.REACHES_BUYOUT, result.outcome());
            assertEquals(200L, result.buyoutPrice());
        }
        assertEquals(50L, currentBid(auction));
        assertEquals(1_000L, db.getBalance(bob, "Bob").join());
        assertEquals(950L, db.getBalance(alice, "Alice").join());
    }

    @Test
    void withBuyoutDisabledABidAboveTheBuyoutIsAnOrdinaryBid() throws SQLException {
        UUID auction = auction(10L, 200L, 10L, null);

        assertEquals(AuctionBidResult.Outcome.PLACED, bid(auction, bob, 300L, false).outcome());
        assertEquals(300L, currentBid(auction));
    }

    @Test
    void aBidBelowTheBuyoutIsStillABid() throws SQLException {
        UUID auction = auction(10L, 200L, 10L, null);

        assertEquals(AuctionBidResult.Outcome.PLACED, bid(auction, bob, 199L, true).outcome());
    }

    @Test
    void anOlderBidThatAlreadyReachedTheBuyoutCanStillBeRaised() throws SQLException {
        // Left by an older version: the buy-now price is gone, so a higher bid is an ordinary bid again.
        UUID auction = auction(10L, 200L, 250L, alice);

        AuctionBidResult result = bid(auction, bob, 300L, true);

        assertEquals(AuctionBidResult.Outcome.PLACED, result.outcome());
        assertEquals(alice, result.previousBidder());
        assertEquals(250L, result.refunded());
    }

    @Test
    void theBuyoutChargesTheBuyoutPriceAndReportsTheRefundedBidder() throws SQLException {
        UUID auction = auction(10L, 200L, 10L, null);
        bid(auction, alice, 50L, true);
        assertEquals(AuctionBidResult.Outcome.REACHES_BUYOUT, bid(auction, bob, 999L, true).outcome());

        AuctionBuyoutResult result = db.buyout(auction, bob, "Bob", 10).join();

        assertEquals(AuctionBuyoutResult.Outcome.BOUGHT, result.outcome());
        assertEquals(seller, result.sellerUuid());
        assertEquals(200L, result.price());
        assertEquals(180L, result.sellerPayout());
        assertEquals(alice, result.previousBidder());
        assertEquals(50L, result.refunded());
        assertEquals(800L, db.getBalance(bob, "Bob").join());
        assertEquals(1_000L, db.getBalance(alice, "Alice").join());
        assertEquals(180L, db.getBalance(seller, "Seller").join());
    }

    @Test
    void theSellerCannotBuyOutTheirOwnAuction() throws SQLException {
        db.addBalance(seller, "Seller", 1_000L).join();
        UUID auction = auction(10L, 200L, 10L, null);

        assertEquals(AuctionBuyoutResult.Outcome.OWN_AUCTION, db.buyout(auction, seller, "Seller", 0).join().outcome());
        assertEquals(1_000L, db.getBalance(seller, "Seller").join());
    }
}
