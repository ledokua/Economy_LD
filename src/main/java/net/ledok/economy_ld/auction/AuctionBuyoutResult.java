package net.ledok.economy_ld.auction;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * What {@code buyout} did, read inside its own transaction (audit L11), so the notices name the seller and the
 * displaced bidder who were really paid and refunded.
 *
 * @param sellerUuid     the seller (set when {@link Outcome#BOUGHT})
 * @param price          what the buyer paid: the buyout price
 * @param sellerPayout   what the seller got after the server tax
 * @param previousBidder the high bidder whose escrowed bid was refunded, or null
 * @param refunded       what {@code previousBidder} got back (0 when there was none)
 */
public record AuctionBuyoutResult(Outcome outcome, @Nullable UUID sellerUuid, long price, long sellerPayout,
                                  @Nullable UUID previousBidder, long refunded) {
    public enum Outcome {
        BOUGHT,
        /** The buyer is the seller; nothing changed. */
        OWN_AUCTION,
        /** Nothing changed (no buyout price, not active, a bid already reached it, or not enough money). */
        REJECTED
    }

    public static AuctionBuyoutResult of(Outcome outcome) {
        return new AuctionBuyoutResult(outcome, null, 0L, 0L, null, 0L);
    }

    public boolean bought() {
        return outcome == Outcome.BOUGHT;
    }
}
