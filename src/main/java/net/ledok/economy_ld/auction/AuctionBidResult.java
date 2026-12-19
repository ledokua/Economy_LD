package net.ledok.economy_ld.auction;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * What {@code placeBid} did, read inside its own transaction (audit L11), so the "outbid" notice names the bidder
 * who was really refunded and the amount they really got back.
 *
 * @param previousBidder who was the high bidder before this bid (refunded when {@link Outcome#PLACED}); may be the
 *                       bidder themselves when they raise their own bid
 * @param refunded       what {@code previousBidder} got back (0 when there was none)
 * @param buyoutPrice    the auction's buy-now price for {@link Outcome#REACHES_BUYOUT}, else 0
 */
public record AuctionBidResult(Outcome outcome, @Nullable UUID previousBidder, long refunded, long buyoutPrice) {
    public enum Outcome {
        /** The bid was escrowed and is now the high bid. */
        PLACED,
        /**
         * The bid is at or above the buy-now price: nothing changed, and the caller runs the buyout instead
         * (the player pays the buyout price, not their bid).
         */
        REACHES_BUYOUT,
        /** Nothing changed (not active, own auction, too low, or not enough money). */
        REJECTED
    }

    public static AuctionBidResult rejected() {
        return new AuctionBidResult(Outcome.REJECTED, null, 0L, 0L);
    }

    public boolean placed() {
        return outcome == Outcome.PLACED;
    }
}
